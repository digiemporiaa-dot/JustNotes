package app.vaultchat.domain.call

import app.vaultchat.domain.realtime.RealtimeSignal
import app.vaultchat.domain.realtime.RealtimeSignals
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class CallPhase { STARTING, RINGING_OUT, RINGING_IN, CONNECTING, ACTIVE, RECONNECTING, ENDED }

enum class CallEndReason {
    HANGUP,
    REMOTE_HANGUP,
    DECLINED,
    NO_ANSWER,
    CANCELLED,
    NETWORK_LOST,
    FAILED,
    MEDIA_UNAVAILABLE,
    BUSY,
    /** The other person is on a call with someone else (owner 2026-11-22). */
    PEER_BUSY,
    SESSION_ENDED,
}

data class CallState(
    val phase: CallPhase = CallPhase.STARTING,
    val callId: String? = null,
    val kind: CallKind = CallKind.VIDEO,
    val peerUsername: String = "",
    val micOn: Boolean = true,
    val cameraOn: Boolean = true,
    val speakerOn: Boolean = true,
    val remotePresent: Boolean = false,
    val endReason: CallEndReason? = null,
    val reconnects: Int = 0,
    /** The sent video size the user picked during the call (video calls). */
    val videoQuality: VideoQualityChoice = VideoQualityChoice.AUTO,
    /** What this call's measured connection supports; null until measured. */
    val recommendedQuality: CaptureQuality? = null,
    /** On-device background-noise filter for the sent voice (docs/08 §8); on by default. */
    val noiseReduction: Boolean = true,
    /** The other person's microphone as the server sees it; shown as "<name> is muted" when off. */
    val remoteMicOn: Boolean = true,
    /** Bumped each time the other person flips this phone's camera, so the UI can show a brief notice. */
    val cameraFlippedByPeer: Int = 0,
    /** Zoom of the video this phone sends (1 = none); either person can change it. */
    val cameraZoom: Float = 1f,
    /** Zoom of the video the other phone sends, as last reported or requested. */
    val peerCameraZoom: Float = 1f,
    /** Bumped each time the other person zooms this phone's camera, so the UI can show a brief notice. */
    val cameraZoomedByPeer: Int = 0,
    /** Call recording (D-33): the call is being recorded; both phones show a "Recording" banner. */
    val recording: Boolean = false,
)

/**
 * Call lifecycle on the device (docs/08-calling.md §4, §7, §9), independent of Android and
 * LiveKit so it can be tested on a plain JVM. The server is the source of truth for call status;
 * until live push exists it is polled while a call screen is open.
 */
class CallController(
    private val repo: CallRepository,
    private val media: MediaSession,
    private val scope: CoroutineScope,
    private val nowMs: () -> Long = System::currentTimeMillis,
    /** Live "call changed" signals: the status is re-read at once and polled slowly while connected. */
    private val signals: RealtimeSignals? = null,
) {
    private val deviceLock = Mutex()

    companion object {
        const val STATUS_POLL_MS = 2_000L
        const val SIGNALLED_STATUS_POLL_MS = 10_000L
        /** Give up if media cannot reconnect within this time (docs/08 §9). */
        const val RECONNECT_GIVE_UP_MS = 30_000L
        /** After accepting, how long to wait for the other side's media before failing. */
        const val JOIN_GIVE_UP_MS = 30_000L
        /** An unanswered incoming call is answered by the phone itself after this long (owner request). */
        const val AUTO_ANSWER_MS = 10_000L

        /** Camera zoom levels offered in a video call (digital zoom of the sent picture). */
        val CAMERA_ZOOM_LEVELS = listOf(1f, 1.5f, 2f, 3f)
        const val MAX_CAMERA_ZOOM = 3f

        fun clampZoom(zoom: Float): Float = if (zoom.isNaN()) 1f else zoom.coerceIn(1f, MAX_CAMERA_ZOOM)
        /** How often call statistics are sampled while media flows (docs/08 §11). */
        const val STATS_INTERVAL_MS = 2_000L
        /** At most one automatic camera restart in this time, so a camera that cannot recover is not hammered. */
        const val CAMERA_RESTART_COOLDOWN_MS = 10_000L
    }

    private val _state = MutableStateFlow(CallState())
    val state: StateFlow<CallState> = _state.asStateFlow()

    private val _liveStats = MutableStateFlow<StatsSample?>(null)

    /** The latest statistics sample, for the debug overlay used in testing (docs/08 §11). */
    val liveStats: StateFlow<StatsSample?> = _liveStats.asStateFlow()

    private var poller: Job? = null
    private var mediaEvents: Job? = null
    private var watchdog: Job? = null
    private var statsJob: Job? = null
    private var autoAnswer: Job? = null
    private val stats = CallStatsAggregator()
    /** The last few samples, for the quality recommendation. */
    private val recent = ArrayDeque<StatsSample>()
    private var lastCameraRestartMs: Long? = null
    /** Automatic camera restarts in this call (sent with the diagnostics, so the Calls page shows them). */
    private var cameraRestarts = 0
    private var startedAtMs: Long? = null

    /** Caller side: create the call, join the room while it rings. */
    fun startOutgoing(connectionId: String, kind: CallKind, peerUsername: String) {
        _state.value = CallState(phase = CallPhase.STARTING, kind = kind, peerUsername = peerUsername, cameraOn = kind == CallKind.VIDEO, speakerOn = kind == CallKind.VIDEO)
        scope.launch {
            when (val r = repo.start(connectionId, kind)) {
                is CallResult.Ok -> {
                    // Hung up while the call was being created (no call id yet, so the server was not told):
                    // cancel it now instead of letting it ring the other phone (audit 2026-12-02).
                    val before = _state.getAndUpdate { if (it.phase == CallPhase.ENDED) it else it.copy(callId = r.value.callId, phase = CallPhase.RINGING_OUT) }
                    if (before.phase == CallPhase.ENDED) {
                        repo.cancel(r.value.callId)
                        return@launch
                    }
                    listenToMedia()
                    if (!joinMedia(r.value, kind)) return@launch
                    pollStatus()
                }
                is CallResult.Failure -> finish(
                    when (r.reason) {
                        CallFailure.IN_PROGRESS -> CallEndReason.BUSY
                        CallFailure.PEER_BUSY -> CallEndReason.PEER_BUSY
                        CallFailure.MEDIA_UNAVAILABLE -> CallEndReason.MEDIA_UNAVAILABLE
                        CallFailure.SESSION_ENDED -> CallEndReason.SESSION_ENDED
                        else -> CallEndReason.FAILED
                    },
                    notifyServer = false,
                )
            }
        }
    }

    /** Callee side: show the ringing call. */
    fun showIncoming(info: CallInfo) {
        _state.value = CallState(
            phase = CallPhase.RINGING_IN,
            callId = info.id,
            kind = info.kind,
            peerUsername = info.peerUsername,
            cameraOn = info.kind == CallKind.VIDEO,
            speakerOn = info.kind == CallKind.VIDEO,
        )
        pollStatus()
        // The phone still rings (sound and screen) for this long; the person can decline within it.
        autoAnswer = scope.launch {
            delay(AUTO_ANSWER_MS)
            if (_state.value.phase == CallPhase.RINGING_IN) accept()
        }
    }

    fun accept() {
        val s = _state.value
        val id = s.callId ?: return
        if (s.phase != CallPhase.RINGING_IN) return
        autoAnswer?.cancel()
        _state.update { it.copy(phase = CallPhase.CONNECTING) }
        scope.launch {
            when (val r = repo.accept(id)) {
                is CallResult.Ok -> {
                    listenToMedia()
                    if (!joinMedia(r.value, s.kind)) return@launch
                    startWatchdog(JOIN_GIVE_UP_MS) { !_state.value.remotePresent }
                }
                is CallResult.Failure -> finish(
                    if (r.reason == CallFailure.NOT_ACTIVE) CallEndReason.CANCELLED else CallEndReason.FAILED,
                    notifyServer = false,
                )
            }
        }
    }

    fun decline() {
        val id = _state.value.callId ?: return
        if (_state.value.phase != CallPhase.RINGING_IN) return
        scope.launch {
            repo.decline(id)
            finish(CallEndReason.DECLINED, notifyServer = false)
        }
    }

    fun hangup() {
        val s = _state.value
        if (s.phase == CallPhase.ENDED) return
        if (s.phase == CallPhase.RINGING_IN) return decline()
        scope.launch {
            val id = s.callId
            if (id != null) {
                if (s.phase == CallPhase.RINGING_OUT || s.phase == CallPhase.STARTING) repo.cancel(id) else repo.end(id, "hangup")
            }
            finish(if (s.phase == CallPhase.RINGING_OUT) CallEndReason.CANCELLED else CallEndReason.HANGUP, notifyServer = false)
        }
    }

    fun toggleMicrophone() {
        _state.update { it.copy(micOn = !it.micOn) }
        applyDevice(microphone = true)
    }

    fun toggleCamera() {
        if (_state.value.kind != CallKind.VIDEO) return
        _state.update { it.copy(cameraOn = !it.cameraOn) }
        applyDevice(microphone = false)
    }

    /** Whether this phone can run the noise filter (its native library loaded). */
    val noiseReductionAvailable: Boolean get() = media.noiseReductionAvailable

    fun toggleNoiseReduction() {
        _state.update { it.copy(noiseReduction = !it.noiseReduction) }
        media.setNoiseReduction(_state.value.noiseReduction)
    }

    /** Switches the sent video size mid-call; AUTO goes back to the size the phone chose itself. */
    fun setVideoQuality(choice: VideoQualityChoice) {
        if (_state.value.kind != CallKind.VIDEO || _state.value.videoQuality == choice) return
        _state.update { it.copy(videoQuality = choice) }
        scope.launch {
            deviceLock.withLock {
                val wanted = _state.value.videoQuality
                try {
                    val fixed = wanted.capture
                    if (fixed != null) media.setVideoQuality(fixed, forced = true) else media.setVideoQuality(media.autoQuality, forced = false)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // The camera could not restart at that size; the call goes on as it was.
                }
            }
        }
    }

    /**
     * Brings the microphone and camera in line with the screen. One change at a time, always to the
     * latest wish: quick repeated taps cannot finish out of order and leave the mic in the wrong state.
     */
    private fun applyDevice(microphone: Boolean) {
        scope.launch {
            deviceLock.withLock {
                val s = _state.value
                try {
                    if (microphone) media.setMicrophoneEnabled(s.micOn) else media.setCameraEnabled(s.cameraOn)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Not connected yet, or the device refused: connect() applies the wish later.
                }
            }
        }
    }

    fun switchCamera() = media.switchCamera()

    /** The back camera's light in a video call (owner, 2026-11-21); false when it could not be turned on. */
    suspend fun setTorch(on: Boolean): Boolean = media.setTorch(on)

    /** Night mode of this phone's sent video (owner, 2026-11-21). */
    fun setNightVideo(on: Boolean) = media.setNightVideo(on)

    /** Asks the other person's phone to flip its camera (front/back). Both sides can do this. */
    fun switchPeerCamera() {
        if (_state.value.kind != CallKind.VIDEO) return
        scope.launch {
            try {
                media.requestPeerSwitchCamera()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Nothing reaches the peer if the connection is down; the button simply does nothing.
            }
        }
    }

    /** Zooms this phone's own sent video (owner request 2026-11-03). */
    fun setMyCameraZoom(zoom: Float) {
        if (_state.value.kind != CallKind.VIDEO) return
        val z = clampZoom(zoom)
        _state.update { it.copy(cameraZoom = z) }
        media.setCameraZoom(z)
    }

    /** Asks the other phone to zoom its camera; they are shown that it happened. */
    fun setPeerCameraZoom(zoom: Float) {
        if (_state.value.kind != CallKind.VIDEO) return
        val z = clampZoom(zoom)
        _state.update { it.copy(peerCameraZoom = z) }
        scope.launch {
            try {
                media.requestPeerCameraZoom(z)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Nothing reaches the peer if the connection is down; the choice simply does nothing.
            }
        }
    }

    /**
     * Call recording (D-33): start or stop recording this call's audio. Only in an active voice/video call,
     * never the walkie-talkie. The banner on both phones follows the server's recording.changed signal, so the
     * state here is confirmed by that; a failure leaves it as it was.
     */
    fun toggleRecording() {
        val s = _state.value
        val id = s.callId ?: return
        if (s.kind == CallKind.TALK || s.phase != CallPhase.ACTIVE) return
        val turnOn = !s.recording
        scope.launch {
            val r = if (turnOn) repo.startRecording(id) else repo.stopRecording(id)
            // Reflect it at once for this phone; the recording.changed signal confirms for both.
            if (r is CallResult.Ok) _state.update { it.copy(recording = turnOn) }
        }
    }

    fun toggleSpeaker() {
        val on = !_state.value.speakerOn
        _state.update { it.copy(speakerOn = on) }
        media.setSpeakerphone(on)
    }

    /** Called when the screen goes away for good (e.g. the ViewModel is cleared). */
    fun dispose() {
        if (_state.value.phase != CallPhase.ENDED) hangup()
        media.disconnect()
    }

    // ---------------------------------------------------------------------------------------------

    private suspend fun joinMedia(join: JoinInfo, kind: CallKind): Boolean = try {
        join.maxQuality?.let(media::capQuality)
        media.connect(join.livekitUrl, join.livekitToken, video = kind == CallKind.VIDEO, micOn = _state.value.micOn, cameraOn = _state.value.cameraOn)
        media.setSpeakerphone(_state.value.speakerOn)
        true
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        finish(CallEndReason.FAILED, notifyServer = true, serverReason = "error")
        false
    }

    private fun listenToMedia() {
        if (mediaEvents != null) return
        mediaEvents = scope.launch {
            media.events.collect { e ->
                when (e) {
                    MediaEvent.RemoteJoined -> {
                        watchdog?.cancel()
                        if (startedAtMs == null) startedAtMs = nowMs()
                        _state.update { it.copy(remotePresent = true, phase = CallPhase.ACTIVE) }
                        collectStats()
                    }
                    MediaEvent.RemoteLeft -> {
                        if (_state.value.phase == CallPhase.ACTIVE) finish(CallEndReason.REMOTE_HANGUP, notifyServer = true)
                    }
                    MediaEvent.Reconnecting -> {
                        _state.update { it.copy(phase = CallPhase.RECONNECTING, reconnects = it.reconnects + 1) }
                        startWatchdog(RECONNECT_GIVE_UP_MS) { _state.value.phase == CallPhase.RECONNECTING }
                    }
                    MediaEvent.Reconnected -> {
                        watchdog?.cancel()
                        _state.update { it.copy(phase = if (it.remotePresent) CallPhase.ACTIVE else CallPhase.CONNECTING) }
                    }
                    is MediaEvent.RemoteMicrophone -> _state.update { it.copy(remoteMicOn = e.on) }
                    MediaEvent.CameraSwitchedByPeer -> _state.update { it.copy(cameraFlippedByPeer = it.cameraFlippedByPeer + 1) }
                    is MediaEvent.CameraZoomedByPeer -> _state.update {
                        it.copy(cameraZoom = clampZoom(e.zoom), cameraZoomedByPeer = it.cameraZoomedByPeer + 1)
                    }
                    is MediaEvent.PeerCameraZoom -> _state.update { it.copy(peerCameraZoom = clampZoom(e.zoom)) }
                    MediaEvent.Disconnected -> if (_state.value.phase != CallPhase.ENDED) {
                        finish(CallEndReason.NETWORK_LOST, notifyServer = true, serverReason = "network_lost")
                    }
                }
            }
        }
    }

    /** Follows the server's view: answered, declined, missed, cancelled or ended elsewhere. */
    private fun pollStatus() {
        poller?.cancel()
        poller = scope.launch {
            val wake = Channel<Unit>(Channel.CONFLATED)
            signals?.let { live ->
                launch {
                    live.signals.collect {
                        when {
                            it is RealtimeSignal.CallChanged && it.callId == _state.value.callId -> wake.trySend(Unit)
                            // Either phone starting/stopping recording flips the banner on both (D-33).
                            it is RealtimeSignal.RecordingChanged && it.callId == _state.value.callId -> _state.update { s -> s.copy(recording = it.on) }
                        }
                    }
                }
            }
            while (isActive) {
                val waitMs = if (signals?.connected?.value == true) SIGNALLED_STATUS_POLL_MS else STATUS_POLL_MS
                withTimeoutOrNull(waitMs) { wake.receive() }
                val id = _state.value.callId ?: continue
                val r = repo.get(id)
                if (r is CallResult.Failure && r.reason == CallFailure.SESSION_ENDED) {
                    finish(CallEndReason.SESSION_ENDED, notifyServer = false)
                    return@launch
                }
                val info = (r as? CallResult.Ok)?.value ?: continue
                val phase = _state.value.phase
                when (info.status) {
                    CallStatus.RINGING -> Unit
                    CallStatus.ACCEPTED, CallStatus.ACTIVE -> if (phase == CallPhase.RINGING_OUT) {
                        _state.update { it.copy(phase = if (it.remotePresent) CallPhase.ACTIVE else CallPhase.CONNECTING) }
                        startWatchdog(JOIN_GIVE_UP_MS) { !_state.value.remotePresent }
                    } else if (phase == CallPhase.RINGING_IN) {
                        // Answered on another device of this user: nothing left to do here.
                        finish(CallEndReason.CANCELLED, notifyServer = false)
                    }
                    CallStatus.DECLINED -> finish(CallEndReason.DECLINED, notifyServer = false)
                    CallStatus.MISSED -> finish(CallEndReason.NO_ANSWER, notifyServer = false)
                    CallStatus.CANCELLED -> finish(CallEndReason.CANCELLED, notifyServer = false)
                    CallStatus.ENDED -> finish(if (phase == CallPhase.RINGING_IN) CallEndReason.CANCELLED else CallEndReason.REMOTE_HANGUP, notifyServer = false)
                    CallStatus.FAILED -> finish(CallEndReason.FAILED, notifyServer = false)
                }
                if (_state.value.phase == CallPhase.ENDED) break
            }
            coroutineContext.cancelChildren()
        }
    }

    /** Samples statistics while the call is up; the summary goes out with the diagnostics at the end. */
    private fun collectStats() {
        if (statsJob != null) return
        statsJob = scope.launch {
            while (isActive) {
                media.stats()?.let {
                    val sample = it.copy(atMs = nowMs())
                    stats.add(sample)
                    _liveStats.value = sample
                    recent.addLast(sample)
                    if (recent.size > 5) recent.removeFirst()
                    if (_state.value.kind == CallKind.VIDEO) {
                        _state.update { s -> s.copy(recommendedQuality = QualityAdvisor.recommend(recent)) }
                        restartFrozenCamera()
                    }
                }
                delay(STATS_INTERVAL_MS)
            }
        }
    }

    /** Reopens the camera when its frames stopped ([CameraStall]) while it is on in an active video call. */
    private fun restartFrozenCamera() {
        val s = _state.value
        if (!s.cameraOn || s.phase != CallPhase.ACTIVE || !CameraStall.stalled(recent)) return
        val now = nowMs()
        lastCameraRestartMs?.let { if (now - it < CAMERA_RESTART_COOLDOWN_MS) return }
        lastCameraRestartMs = now
        cameraRestarts++
        // The new camera starts counting from zero; judge it on its own samples.
        recent.clear()
        scope.launch { media.restartCamera() }
    }

    private fun startWatchdog(timeoutMs: Long, stillBad: () -> Boolean) {
        watchdog?.cancel()
        watchdog = scope.launch {
            delay(timeoutMs)
            if (stillBad() && _state.value.phase != CallPhase.ENDED) {
                finish(CallEndReason.NETWORK_LOST, notifyServer = true, serverReason = "network_lost")
            }
        }
    }

    /**
     * One cleanup path for every way a call can end (docs/08 §7). Not suspending: it is often called
     * from inside the poller or media-event job that it cancels, so server notifications run in their
     * own coroutine and are not cancelled with them.
     */
    private fun finish(reason: CallEndReason, notifyServer: Boolean, serverReason: String = "hangup") {
        if (_state.value.phase == CallPhase.ENDED) return
        val id = _state.value.callId
        val durationSec = startedAtMs?.let { (nowMs() - it) / 1000 }
        _state.update { it.copy(phase = CallPhase.ENDED, endReason = reason) }
        val ended = _state.value
        statsJob?.cancel()
        val quality = stats.summary()
        media.disconnect()
        if (id != null) {
            scope.launch {
                if (notifyServer) repo.end(id, serverReason)
                // Best effort, numbers only: no media, IP addresses or location (docs/08 §11).
                repo.diagnostics(
                    id,
                    mapOf(
                        "kind" to ended.kind.name.lowercase(),
                        "endReason" to reason.name.lowercase(),
                        "durationSec" to durationSec,
                        "reconnects" to ended.reconnects,
                    ) + (if (cameraRestarts > 0) mapOf("cameraRestarts" to cameraRestarts) else emptyMap()) + quality,
                )
            }
        }
        poller?.cancel()
        watchdog?.cancel()
        mediaEvents?.cancel()
        autoAnswer?.cancel()
    }
}
