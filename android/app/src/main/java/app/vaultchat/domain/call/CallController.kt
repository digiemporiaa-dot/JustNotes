package app.vaultchat.domain.call

import app.vaultchat.domain.realtime.RealtimeSignal
import app.vaultchat.domain.realtime.RealtimeSignals
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
        /** The waits before the server is told again that the call is over, when the network failed. */
        val TELL_AGAIN_MS = listOf(1_000L, 3_000L, 8_000L)
    }

    private val _state = MutableStateFlow(CallState())
    val state: StateFlow<CallState> = _state.asStateFlow()

    private val _liveStats = MutableStateFlow<StatsSample?>(null)

    /** The latest statistics sample, for the debug overlay used in testing (docs/08 §11). */
    val liveStats: StateFlow<StatsSample?> = _liveStats.asStateFlow()

    private val _link = MutableStateFlow<LinkReading?>(null)

    /** The connection over the last 2 s (owner 2026-12-04: shown in the call's network details). */
    val link: StateFlow<LinkReading?> = _link.asStateFlow()

    private val _linkAdvice = MutableStateFlow(LinkAdvice())

    /** What the call currently does about the connection (smaller received video, 360p sent, paused effects). */
    val linkAdvice: StateFlow<LinkAdvice> = _linkAdvice.asStateFlow()
    private val linkPolicy = LinkPolicy()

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
                    // Hung up while the call was being created (there was no id to tell the server): cancel it now instead of
                    // letting it ring the other phone and coming back to life here.
                    val before = _state.getAndUpdate { if (it.phase == CallPhase.ENDED) it else it.copy(callId = r.value.callId, phase = CallPhase.RINGING_OUT) }
                    if (before.phase == CallPhase.ENDED) {
                        tellServer { cancelOrEnd(r.value.callId) }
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
                    // Hung up while accepting: nothing is joined, and the server hears it once more, as the accept may have won.
                    if (_state.value.phase == CallPhase.ENDED) {
                        tellServer { repo.end(id, "hangup") }
                        return@launch
                    }
                    listenToMedia()
                    if (!joinMedia(r.value, s.kind)) return@launch
                    startWatchdog(JOIN_GIVE_UP_MS) { !_state.value.remotePresent }
                }
                is CallResult.Failure -> finish(
                    if (r.reason == CallFailure.NOT_ACTIVE) CallEndReason.CANCELLED else CallEndReason.FAILED,
                )
            }
        }
    }

    fun decline() {
        val id = _state.value.callId ?: return
        if (_state.value.phase != CallPhase.RINGING_IN) return
        finish(CallEndReason.DECLINED) { repo.decline(id) }
    }

    fun hangup() {
        val s = _state.value
        if (s.phase == CallPhase.ENDED) return
        if (s.phase == CallPhase.RINGING_IN) return decline()
        val id = s.callId
        // The microphone, the camera and the screen stop at once; the server is told afterwards. On a dead network the call
        // used to go on for up to 30 s after End, until the request gave up.
        if (id == null) {
            finish(CallEndReason.HANGUP)
        } else if (s.phase == CallPhase.RINGING_OUT) {
            finish(CallEndReason.CANCELLED) { cancelOrEnd(id) }
        } else {
            finish(CallEndReason.HANGUP) { repo.end(id, "hangup") }
        }
    }

    /** Cancels a call that rings; one that was answered in the meantime is ended. */
    private suspend fun cancelOrEnd(id: String): CallResult<Unit> {
        val r = repo.cancel(id)
        return if (r is CallResult.Failure && r.reason == CallFailure.NOT_ACTIVE) repo.end(id, "hangup") else r
    }

    /** Best effort, but not only once: until the server knows, the other phone rings on or both people count as busy. */
    private suspend fun tellServer(send: suspend () -> CallResult<Unit>) {
        for (wait in TELL_AGAIN_MS) {
            val r = send()
            if (r !is CallResult.Failure || r.reason != CallFailure.NETWORK) return
            delay(wait)
        }
        send()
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
        // Hung up while it connected: nothing may stay open.
        if (_state.value.phase == CallPhase.ENDED) {
            media.disconnect()
            false
        } else {
            media.setSpeakerphone(_state.value.speakerOn)
            true
        }
    } catch (_: Exception) {
        // This call's own work was stopped; a cancellation from inside the media library is a failure like any other.
        currentCoroutineContext().ensureActive()
        finishAndEnd(CallEndReason.FAILED, "error")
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
                        if (_state.value.phase == CallPhase.ACTIVE) finishAndEnd(CallEndReason.REMOTE_HANGUP)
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
                        finishAndEnd(CallEndReason.NETWORK_LOST, "network_lost")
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
                launch { live.signals.collect { if (it is RealtimeSignal.CallChanged && it.callId == _state.value.callId) wake.trySend(Unit) } }
            }
            while (isActive) {
                val waitMs = if (signals?.connected?.value == true) SIGNALLED_STATUS_POLL_MS else STATUS_POLL_MS
                withTimeoutOrNull(waitMs) { wake.receive() }
                val id = _state.value.callId ?: continue
                val r = repo.get(id)
                if (r is CallResult.Failure && r.reason == CallFailure.SESSION_ENDED) {
                    finish(CallEndReason.SESSION_ENDED)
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
                        finish(CallEndReason.CANCELLED)
                    }
                    CallStatus.DECLINED -> finish(CallEndReason.DECLINED)
                    CallStatus.MISSED -> finish(CallEndReason.NO_ANSWER)
                    CallStatus.CANCELLED -> finish(CallEndReason.CANCELLED)
                    CallStatus.ENDED -> finish(if (phase == CallPhase.RINGING_IN) CallEndReason.CANCELLED else CallEndReason.REMOTE_HANGUP)
                    CallStatus.FAILED -> finish(CallEndReason.FAILED)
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
                    val raw = it.copy(atMs = nowMs())
                    val prev = recent.lastOrNull()
                    val sample = raw.copy(videoLatencyMs = estimateVideoLatencyMs(prev, raw), videoKbps = videoKbps(prev, raw))
                    val reading = readLink(prev, sample)
                    _link.value = reading
                    // Video calls only: the policy lowers or pauses video; a voice call has nothing to lower.
                    if (_state.value.kind == CallKind.VIDEO && prev != null) {
                        val advice = linkPolicy.update(reading, sample.atMs)
                        _linkAdvice.value = advice
                        media.applyLink(advice)
                    }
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
        // With the video paused for a weak network the camera stands still on purpose.
        if (!s.cameraOn || s.phase != CallPhase.ACTIVE || _linkAdvice.value.audioOnly || !CameraStall.stalled(recent)) return
        val now = nowMs()
        lastCameraRestartMs?.let { if (now - it < CAMERA_RESTART_COOLDOWN_MS) return }
        lastCameraRestartMs = now
        // The new camera starts counting from zero; judge it on its own samples.
        recent.clear()
        scope.launch { if (media.restartCamera()) cameraRestarts++ }
    }

    private fun startWatchdog(timeoutMs: Long, stillBad: () -> Boolean) {
        watchdog?.cancel()
        watchdog = scope.launch {
            delay(timeoutMs)
            if (stillBad() && _state.value.phase != CallPhase.ENDED) {
                finishAndEnd(CallEndReason.NETWORK_LOST, "network_lost")
            }
        }
    }

    private fun finishAndEnd(reason: CallEndReason, serverReason: String = "hangup") {
        val id = _state.value.callId
        finish(reason, tell = if (id == null) null else ({ repo.end(id, serverReason) }))
    }

    /**
     * One cleanup path for every way a call can end (docs/08 §7). Not suspending: it is often called
     * from inside the poller or media-event job that it cancels, so server notifications run in their
     * own coroutine and are not cancelled with them. [tell] is what the server is told, if it does not know yet.
     */
    private fun finish(reason: CallEndReason, tell: (suspend () -> CallResult<Unit>)? = null) {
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
                if (tell != null) tellServer(tell)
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
