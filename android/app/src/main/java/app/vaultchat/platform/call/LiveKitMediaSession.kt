package app.vaultchat.platform.call

import io.livekit.android.room.track.LocalAudioTrack
import kotlin.concurrent.thread
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.NonCancellable
import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.PowerManager
import android.util.Size
import app.vaultchat.domain.call.CaptureQuality
import app.vaultchat.domain.call.LinkAdvice
import app.vaultchat.domain.call.VideoQualityPolicy
import io.livekit.android.room.track.CameraPosition
import io.livekit.android.room.track.DataPublishReliability
import io.livekit.android.room.participant.VideoTrackPublishDefaults
import io.livekit.android.room.participant.VideoTrackPublishOptions
import livekit.org.webrtc.RtpParameters
import io.livekit.android.room.track.LocalVideoTrackOptions
import io.livekit.android.room.track.VideoCaptureParameter
import io.livekit.android.room.track.VideoEncoding
import io.livekit.android.room.track.VideoPreset
import app.vaultchat.domain.call.MediaEvent
import app.vaultchat.domain.call.MediaSession
import app.vaultchat.domain.call.RawStat
import app.vaultchat.domain.call.StatsSample
import app.vaultchat.domain.call.WebRtcStats
import io.livekit.android.webrtc.RTCStatsGetter
import io.livekit.android.webrtc.getStats
import kotlinx.coroutines.withTimeoutOrNull
import io.livekit.android.renderer.TextureViewRenderer
import livekit.org.webrtc.EglBase
import livekit.org.webrtc.RTCStatsReport
import livekit.org.webrtc.RendererCommon
import livekit.org.webrtc.SharpDrawer
import com.twilio.audioswitch.AudioDevice
import io.livekit.android.AudioOptions
import io.livekit.android.LiveKit
import io.livekit.android.LiveKitOverrides
import io.livekit.android.RoomOptions
import io.livekit.android.audio.AudioHandler
import io.livekit.android.audio.AudioSwitchHandler
import io.livekit.android.events.DisconnectReason
import io.livekit.android.events.RoomEvent
import io.livekit.android.room.Room
import io.livekit.android.room.track.LocalVideoTrack
import io.livekit.android.room.track.RemoteAudioTrack
import io.livekit.android.room.track.Track
import io.livekit.android.room.track.VideoTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.SurfaceOrientedMeteringPointFactory
import kotlin.math.roundToInt
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import io.livekit.android.room.track.video.CameraCapturerUtils
import livekit.org.webrtc.CameraXHelper
import livekit.org.webrtc.CameraXProvider
import livekit.org.webrtc.getCameraX
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * LiveKit-backed media for one call. The server issues a room-scoped token; this class never sees
 * any LiveKit secret. Camera and microphone are only captured between [connect] and [disconnect].
 */
private const val TOPIC_SWITCH_CAMERA = "vaultchat.switch_camera"
/** Camera zoom: "set:<zoom>" asks the receiver to zoom its camera, "is:<zoom>" reports the sender's zoom. */
private const val TOPIC_CAMERA_ZOOM = "vaultchat.camera_zoom"
/** "720", "540", "360", "180" or "0" (no limit): the tallest video the receiver of this message is asked to send, for a weak network. */
private const val TOPIC_VIDEO_MAX = "vaultchat.video_max"
private val VIDEO_MAX_VALUES = listOf(720, 540, 360, 180)
private val SWITCH_CAMERA_PAYLOAD = ByteArray(0)

// LiveKit's CameraX camera (for the back camera's light) is built on CameraX's Camera2 interop.
@OptIn(ExperimentalCamera2Interop::class)
class LiveKitMediaSession(appContext: Context) : MediaSession {
    private val cameraManager: CameraManager? = appContext.getSystemService(CameraManager::class.java)

    // Adaptive stream and dynacast: a video nobody sees (minimised, paused) is not sent at all. Both are off by default in
    // the SDK (docs/08-calling.md §8).
    /** What this phone can send; [capQuality] then limits it to the admin's setting. */
    private val capable: CaptureQuality = chooseQuality(appContext)

    /**
     * 60 fps when the camera can deliver it at 720p and the phone is not hot or saving power (owner 2026-11-23: a
     * higher frame rate in video calls), else 30. Used for sizes up to 720p, and since 2026-12-24 (owner: sharper video)
     * only while the network has plenty to spare ([smooth]). At 30 fps the camera also gets more light into each frame.
     */
    private val smoothFps: Int = chooseFrameRate(appContext)

    /** The network is fast enough for [smoothFps]; follows [LinkAdvice.smooth]. */
    @Volatile private var smooth = false

    /** The phone got warm during this call: 30 fps from then on, so it does not go back and forth. */
    @Volatile private var warm = false
    var quality: CaptureQuality = capable
        private set

    private val audio = HandoverAudioHandler(AudioSwitchHandler(appContext))

    private val _audioOutputs = MutableStateFlow(AudioOutputs())
    /** Where the call is heard (Bluetooth earbuds, wired headset, earpiece, loudspeaker) and which is in use. */
    val audioOutputs: StateFlow<AudioOutputs> = _audioOutputs.asStateFlow()

    init {
        // Earbuds that connect or go away mid-call show up here; Android's audio switch moves the call to them on its
        // own (Bluetooth first, then a wired headset, then the earpiece), unless the person picked another output.
        audio.own.audioDeviceChangeListener = { devices, selected ->
            _audioOutputs.value = AudioOutputs(
                available = devices.mapNotNull(::outputOf).distinct(),
                selected = selected?.let(::outputOf),
                bluetoothName = devices.firstOrNull { it is AudioDevice.BluetoothHeadset }?.name,
            )
        }
    }

    /** Sends the call's sound to [output] (owner 2026-11-26: Bluetooth earbuds in calls). */
    fun selectAudioOutput(output: AudioOutput) {
        if (audio.handedOver) return
        audio.own.selectDevice(audio.own.availableAudioDevices.firstOrNull { outputOf(it) == output })
    }

    /** After the Bluetooth permission was granted mid-call, looks for earbuds again. */
    fun bluetoothPermissionGranted() = audio.restart()

    /** The graphics context the video is decoded and drawn with; our own, so that [showOn] can draw with [SharpDrawer]. */
    private val egl: EglBase? = runCatching { EglBase.create() }.getOrNull()

    val room: Room = LiveKit.create(
        appContext,
        RoomOptions(
            adaptiveStream = true,
            dynacast = true,
            videoTrackCaptureDefaults = LocalVideoTrackOptions(captureParams = preset(quality).capture),
            videoTrackPublishDefaults = publishDefaults(quality),
        ),
        LiveKitOverrides(
            eglBase = egl,
            audioOptions = AudioOptions(audioHandler = audio),
        ),
    )

    /** Prepares [view] for this call's video, sharpened on the way to the screen ([SharpDrawer]). */
    fun showOn(view: TextureViewRenderer) {
        val shared = egl?.eglBaseContext ?: return room.initVideoRenderer(view)
        view.init(shared, null, EglBase.CONFIG_PLAIN, SharpDrawer.create(sharpen = !lowEndPhone(view.context)))
        view.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FIT)
        view.setEnableHardwareScaler(false)
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _events = MutableSharedFlow<MediaEvent>(extraBufferCapacity = 32)
    override val events: SharedFlow<MediaEvent> = _events.asSharedFlow()

    private val _remoteVideo = MutableStateFlow<VideoTrack?>(null)
    val remoteVideo: StateFlow<VideoTrack?> = _remoteVideo.asStateFlow()
    private val _localVideo = MutableStateFlow<VideoTrack?>(null)
    val localVideo: StateFlow<VideoTrack?> = _localVideo.asStateFlow()

    /** The camera in use faces the person (front). Mirrors the self-view only then, as camera apps do. */
    private val _localFront = MutableStateFlow(true)
    val localFront: StateFlow<Boolean> = _localFront.asStateFlow()

    private var released = false

    /** Clears [remoteVideo] if no new camera track of the other phone arrives in time (see TrackUnsubscribed). */
    private var remoteVideoGone: Job? = null

    /** Zoom of the sent camera video; read by [ZoomVideoProcessor] on every frame. */
    @Volatile private var zoom = 1f

    /** Every camera track gets the zoom processor, so the zoom survives flips and size changes. */
    private fun zoomProcessor() = ZoomVideoProcessor(
        level = { zoom },
        night = { nightVideo && !effectsHeld },
        autoLight = { !effectsHeld },
        blurOn = { blurOn },
        blur = { blurrer },
    )

    // ---- Smooth video on a weak network (owner 2026-12-04), driven by CallController's LinkPolicy ----------------

    private val power: PowerManager? = appContext.getSystemService(PowerManager::class.java)

    /** Night mode held back, and a smaller picture with blur on, because the phone cannot encode in time or is hot. */
    @Volatile private var effectsHeld = false
    private var hotUntilMs = 0L
    private val _effectsPaused = MutableStateFlow(false)
    val effectsPaused: StateFlow<Boolean> = _effectsPaused.asStateFlow()

    private val _receiveCap = MutableStateFlow<Int?>(null)

    /**
     * The tallest received video this phone wants, px ([ReceiveCap.px]), or null for no limit. The other phone sends one copy and is
     * asked to make it smaller ([syncVideoMax]). One with an older app still sends three; there the server picks the copy from
     * the height of the view showing it (livekit-server v1.13.7 MediaTrackReceiver.GetQualityForDimension), so the call screen
     * reports at most this height.
     */
    val receiveCap: StateFlow<Int?> = _receiveCap.asStateFlow()

    private val _peerMax = MutableStateFlow<Int?>(null)

    /** The tallest video the other phone asked for, px, as its network is weak; null for no limit. */
    val peerMax: StateFlow<Int?> = _peerMax.asStateFlow()

    /** The other person is shown in the small floating picture only: 360p is more than enough. */
    var remoteSmall: Boolean = false
        set(value) {
            field = value
            syncVideoMax()
        }

    /** What the other phone was last asked for (0: no limit), and when. */
    private var askedMax = 0
    private var askedAtMs = 0L

    /** Tells the other phone the tallest video wanted here, when that changed; a limit is repeated in case it got lost. */
    private fun syncVideoMax() {
        if (!joined || released || room.remoteParticipants.isEmpty()) return
        val want = listOfNotNull(_receiveCap.value, if (remoteSmall) 360 else null).minOrNull() ?: 0
        val nowMs = android.os.SystemClock.elapsedRealtime()
        if (want == askedMax && (want == 0 || nowMs - askedAtMs < ASK_AGAIN_MS)) return
        val before = askedMax
        askedMax = want
        askedAtMs = nowMs
        scope.launch {
            try {
                room.localParticipant.publishData("$want".encodeToByteArray(), DataPublishReliability.RELIABLE, topic = TOPIC_VIDEO_MAX)
                    .onFailure { if (askedMax == want) askedMax = before }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Not delivered: asked again with the next reading of the network.
                if (askedMax == want) askedMax = before
            }
        }
    }

    /** When the stats last advised; while recent, LiveKit's slower rating does not change the sent size. */
    @Volatile private var lastAdviceAtMs = 0L

    private fun statsDriving(): Boolean = android.os.SystemClock.elapsedRealtime() - lastAdviceAtMs < 10_000

    override fun applyLink(advice: LinkAdvice) {
        if (released) return
        val nowMs = android.os.SystemClock.elapsedRealtime()
        lastAdviceAtMs = nowMs
        _receiveCap.value = advice.receiveCap.px
        syncVideoMax()
        val heat = power?.currentThermalStatus ?: 0
        if (heat >= PowerManager.THERMAL_STATUS_MODERATE) warm = true
        if (heat >= PowerManager.THERMAL_STATUS_SEVERE) hotUntilMs = nowMs + HOT_HOLD_MS
        effectsHeld = advice.effectsPaused || nowMs < hotUntilMs
        _effectsPaused.value = effectsHeld && (blurOn || nightVideo)
        slowJob?.cancel()
        if (!userPicked) slowNetwork = advice.sendSmall
        smooth = advice.smooth
        // Nothing happens unless the size or the frame rate really changes.
        if (!userPicked && !adapting) scope.launch { adaptCamera() }
        if (isVideoCall && autoAudioOnly && advice.audioOnly != _audioOnly.value) {
            audioOnlyJob?.cancel()
            scope.launch { setAudioOnly(advice.audioOnly) }
        }
    }

    /**
     * Background blur of the sent video (owner 2026-12-04); read by [ZoomVideoProcessor] on every frame. Only the person turns
     * it off: a frame that cannot be blurred is not sent at all.
     */
    @Volatile var blurOn = false
        private set
    @Volatile private var blurrer: BackgroundBlur? = null

    /** Turns the background blur on or off; false when it could not start on this phone. */
    fun setBackgroundBlur(on: Boolean): Boolean {
        if (on && blurrer == null) {
            blurrer = try {
                BackgroundBlur()
            } catch (_: Throwable) {
                return false
            }
        }
        blurOn = on
        return true
    }

    // ---- Audio-only fallback (owner 2026-12-04) ------------------------------------------------------------------

    private val _audioOnly = MutableStateFlow(false)

    /**
     * Video paused because this phone's connection stayed poor: neither camera sends nor the other person's video is
     * received, so the voice keeps going. Comes back on its own once the connection is good again for a while, or at
     * once with [resumeVideo].
     */
    val audioOnly: StateFlow<Boolean> = _audioOnly.asStateFlow()

    private val _remoteCameraOff = MutableStateFlow(false)

    /** The other person's camera is published but muted (turned off, or paused by their audio-only fallback). */
    val remoteCameraOff: StateFlow<Boolean> = _remoteCameraOff.asStateFlow()

    private var isVideoCall = false

    /** What the person wants for their camera; the fallback restores this, never more. */
    private var wantCamera = false

    /** Off once the person asked for the video back during this call: then the fallback stays out of the way. */
    private var autoAudioOnly = true
    private var audioOnlyJob: Job? = null

    private fun followForAudioOnly(poor: Boolean, good: Boolean) {
        if (!isVideoCall || !autoAudioOnly) return
        when {
            poor && !_audioOnly.value -> if (audioOnlyJob?.isActive != true) {
                audioOnlyJob = scope.launch {
                    delay(AUDIO_ONLY_AFTER_MS)
                    setAudioOnly(true)
                }
            }
            good && _audioOnly.value -> if (audioOnlyJob?.isActive != true) {
                audioOnlyJob = scope.launch {
                    delay(VIDEO_BACK_AFTER_MS)
                    setAudioOnly(false)
                }
            }
            // A rating that does not confirm the pending change cancels it.
            else -> audioOnlyJob?.cancel()
        }
    }

    /** The person asked for the video back: now, and no automatic pause again in this call. */
    fun resumeVideo() {
        autoAudioOnly = false
        audioOnlyJob?.cancel()
        scope.launch { setAudioOnly(false) }
    }

    private suspend fun setAudioOnly(on: Boolean) {
        if (!joined || released || _audioOnly.value == on) return
        _audioOnly.value = on
        try {
            applyCamera()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // The camera did not come back; the call goes on by voice.
            if (!on) _events.emit(MediaEvent.CameraFailed)
        }
        // The other person's video stops coming too: the call screen hides it, and with adaptive stream a hidden view
        // tells the server to stop sending it (RemoteTrackPublication.setEnabled is ignored on such tracks).
    }

    private fun updateRemoteCamera() {
        val camera = room.remoteParticipants.values.firstOrNull()?.getTrackPublication(Track.Source.CAMERA)
        _remoteCameraOff.value = camera != null && camera.muted
    }

    /** Night mode of the sent camera video (owner, 2026-11-21); read by [ZoomVideoProcessor] on every frame. */
    @Volatile var nightVideo = false
        private set

    override fun setNightVideo(on: Boolean) {
        nightVideo = on
        // On LiveKit's CameraX camera the camera's own exposure is raised as well.
        val camera = (room.localParticipant.getTrackPublication(Track.Source.CAMERA)?.track as? LocalVideoTrack)?.capturer?.getCameraX()?.value
        if (camera != null) runCatching { applyExposure(camera) }
    }

    /**
     * Brighter faces (owner 2026-12-04: "video ki quality dull aarhi hai, dark video"). The call camera metered the
     * whole picture, so a bright ceiling or window behind the person left the face dark. On LiveKit's CameraX camera
     * the exposure and white balance are now measured on the middle of the picture, where the face usually is, and
     * the exposure is raised a little ([EXPOSURE_BOOST_EV]); night mode raises it fully. Applied to every new camera
     * track (start, flip, size change); a phone that refuses keeps the camera's own choice.
     */
    private fun tuneCamera(track: LocalVideoTrack) {
        scope.launch {
            val camera = withTimeoutOrNull(4_000) { track.capturer.getCameraX()?.first { it != null } } ?: return@launch
            runCatching { applyExposure(camera) }
            runCatching {
                val middle = SurfaceOrientedMeteringPointFactory(1f, 1f).createPoint(0.5f, 0.5f, 0.5f)
                val action = FocusMeteringAction.Builder(middle, FocusMeteringAction.FLAG_AE or FocusMeteringAction.FLAG_AWB)
                    .disableAutoCancel()
                    .build()
                camera.cameraControl.startFocusAndMetering(action)
            }
        }
    }

    private fun applyExposure(camera: Camera) {
        val exposure = camera.cameraInfo.exposureState
        if (!exposure.isExposureCompensationSupported) return
        val range = exposure.exposureCompensationRange
        val step = exposure.exposureCompensationStep.toFloat()
        val index = when {
            nightVideo -> range.upper
            step > 0f -> (EXPOSURE_BOOST_EV / step).roundToInt().coerceIn(range.lower, range.upper)
            else -> 0
        }
        camera.cameraControl.setExposureCompensationIndex(index)
    }

    init {
        scope.launch {
            room.events.events.collect { e ->
                when (e) {
                    is RoomEvent.ParticipantConnected -> {
                        // A phone that joins (again) knows nothing of what was asked before.
                        askedMax = 0
                        syncVideoMax()
                        _events.emit(MediaEvent.RemoteJoined)
                        // Their microphone is published a moment after they join; a peer who joined
                        // muted never publishes it, so look once that moment has passed.
                        launch {
                            delay(3_000)
                            emitRemoteMicrophone()
                        }
                    }
                    // The server relays the other phone's mute; "muted" here means it really sends nothing.
                    is RoomEvent.TrackMuted, is RoomEvent.TrackUnmuted, is RoomEvent.TrackPublished,
                    is RoomEvent.TrackUnpublished -> {
                        emitRemoteMicrophone()
                        updateRemoteCamera()
                    }
                    is RoomEvent.ParticipantDisconnected -> {
                        remoteVideoGone?.cancel()
                        _remoteVideo.value = null
                        _peerMax.value = null
                        launch { adaptCamera() }
                        _events.emit(MediaEvent.RemoteLeft)
                    }
                    is RoomEvent.TrackSubscribed -> {
                        if (remoteSilenced) (e.track as? RemoteAudioTrack)?.setVolume(0.0)
                        (e.track as? VideoTrack)?.let {
                            remoteVideoGone?.cancel()
                            _remoteVideo.value = it
                            updateRemoteCamera()
                        }
                    }
                    // A flip or a size change on the other phone replaces its camera track: the old one goes, the new
                    // one follows within a moment. Keep the last picture that long instead of flashing the avatar.
                    is RoomEvent.TrackUnsubscribed -> if (e.track == _remoteVideo.value) {
                        val gone = e.track
                        remoteVideoGone?.cancel()
                        remoteVideoGone = launch {
                            delay(REMOTE_VIDEO_GRACE_MS)
                            if (_remoteVideo.value == gone) _remoteVideo.value = null
                        }
                    }
                    is RoomEvent.DataReceived -> if (e.topic == TOPIC_CAMERA_ZOOM) {
                        onZoomMessage(e.data.decodeToString())
                    } else if (e.topic == TOPIC_VIDEO_MAX) {
                        _peerMax.value = e.data.decodeToString().toIntOrNull()?.takeIf { it in VIDEO_MAX_VALUES }
                        launch { adaptCamera() }
                    } else if (e.topic == TOPIC_SWITCH_CAMERA) {
                        // The other person asked to flip our camera. Only a camera that is on: a flip
                        // restarts capture, so on a turned-off camera it would switch it back on.
                        // Its own coroutine: the event stream keeps flowing while the camera reopens.
                        launch { if (flipFrontBack()) _events.emit(MediaEvent.CameraSwitchedByPeer) }
                    }
                    is RoomEvent.ConnectionQualityChanged ->
                        if (e.participant == room.localParticipant) {
                            val q = e.quality.name
                            // LiveKit's rating (a few seconds late) only while no call statistics come in.
                            if (!statsDriving()) {
                                followForAudioOnly(poor = q == "POOR" || q == "LOST", good = q == "GOOD" || q == "EXCELLENT")
                                onLocalConnectionQuality(q)
                            }
                        }
                    is RoomEvent.Reconnecting -> _events.emit(MediaEvent.Reconnecting)
                    is RoomEvent.Reconnected -> {
                        askedMax = 0
                        // LiveKit tells nothing about who came or went while this phone was away.
                        _events.emit(if (room.remoteParticipants.isEmpty()) MediaEvent.RemoteLeft else MediaEvent.RemoteJoined)
                        _events.emit(MediaEvent.Reconnected)
                        emitRemoteMicrophone()
                        updateRemoteCamera()
                    }
                    is RoomEvent.Disconnected -> if (!released) {
                        val closed = e.reason == DisconnectReason.ROOM_DELETED || e.reason == DisconnectReason.ROOM_CLOSED ||
                            e.reason == DisconnectReason.PARTICIPANT_REMOVED
                        _events.emit(if (closed) MediaEvent.RoomClosed else MediaEvent.Disconnected)
                    }
                    else -> Unit
                }
            }
        }
    }

    override suspend fun connect(url: String, token: String, video: Boolean, micOn: Boolean, cameraOn: Boolean) {
        // LiveKit would join again with a room that was already released: a call hung up meanwhile must stay over.
        check(!released) { "the call is over" }
        room.connect(url, token)
        if (released) {
            room.disconnect()
            throw IllegalStateException("the call ended while it connected")
        }
        joined = true
        // The caller joins while it rings, so for the callee the peer is often already there.
        if (room.remoteParticipants.isNotEmpty()) {
            _events.emit(MediaEvent.RemoteJoined)
            emitRemoteMicrophone()
        }
        room.localParticipant.setMicrophoneEnabled(micOn)
        // Hung up while the microphone was opened: the camera stays off.
        if (video && !released) {
            // The call camera runs on CameraX, whose exposure can be set (see tuneCamera); without it, Camera2 as before.
            try {
                useCameraX()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                dropCameraX()
            }
            if (released) return
            isVideoCall = true
            wantCamera = cameraOn
            // Without a camera (no permission, another app holds it) the call goes on by voice instead of failing.
            try {
                applyCamera()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                wantCamera = false
                _events.emit(MediaEvent.CameraFailed)
            }
        }
    }

    /**
     * Set once connect() has joined the room. Not Room.state: that only turns CONNECTED when the
     * media transport is up, a moment after joining, and LiveKit accepts these calls before then
     * (it calls them itself while connecting). Gating on it dropped the camera and mute changes.
     */
    @Volatile private var joined = false

    override suspend fun setMicrophoneEnabled(enabled: Boolean) {
        // Before joining there is nothing to change; connect() applies the wish.
        if (!joined) return
        room.localParticipant.setMicrophoneEnabled(enabled)
    }

    override suspend fun setCameraEnabled(enabled: Boolean) {
        if (!joined) return
        wantCamera = enabled
        if (_audioOnly.value) {
            // Turning the camera on while the video is paused for the network: the person wants video now.
            if (enabled) resumeVideo()
            return
        }
        try {
            applyCamera()
        } catch (e: Throwable) {
            if (enabled) wantCamera = false
            throw e as? Exception ?: IllegalStateException(e)
        }
    }

    /**
     * Everything that opens, closes, turns or resizes the camera waits here for the one before it. With a lock for each,
     * two at the same moment could publish two camera tracks or leave none.
     */
    private val cameraLock = Mutex()

    /**
     * Closes the camera off the main thread, always. WebRTC waits there until a camera that is still opening has opened, and
     * LiveKit's CameraX camera needs the main thread for that: on the main thread both waited for ever, and the app stood still
     * (a second flip, a turned-off camera or End within the second in which a camera opens).
     */
    private suspend fun stopCamera(track: LocalVideoTrack) {
        withContext(NonCancellable + Dispatchers.IO) { runCatching { track.stopCapture() } }
    }

    /** Brings the camera in line with what the person wants and the network allows at this moment. */
    private suspend fun applyCamera() = cameraLock.withLock {
        val enabled = wantCamera && !_audioOnly.value
        val camera = room.localParticipant.getTrackPublication(Track.Source.CAMERA)
        if (enabled && camera == null) {
            // The first camera track is ours, not LiveKit's default, so it carries the zoom processor.
            publishOwnCamera()
        } else if (camera != null) {
            if (!enabled) (camera.track as? LocalVideoTrack)?.let { stopCamera(it) }
            room.localParticipant.setCameraEnabled(enabled)
        }
        val wanted = pending
        if (enabled && wanted != null) {
            pending = null
            (room.localParticipant.getTrackPublication(Track.Source.CAMERA)?.track as? LocalVideoTrack)
                ?.let { republishCamera(it, wanted.first, wanted.second) }
        }
        _localVideo.value = if (enabled) room.localParticipant.getTrackPublication(Track.Source.CAMERA)?.track as? LocalVideoTrack else null
    }

    override fun switchCamera() {
        scope.launch { flipFrontBack() }
    }

    /** One flip at a time: a second tap while the camera is being reopened is ignored. */
    private var flipping = false

    /**
     * Front to back or back to front, on a camera that is on. Returns whether it flipped.
     *
     * Publishes a fresh camera track facing the other way, through the same [republishCamera] the
     * quality change used, and which worked on the phones. The SDK's switchCamera() failed silently
     * on some phones ("switching camera failed", v120-v122), and restartTrack() closed the app on
     * the owner's phone (v123), so neither is used.
     */
    private suspend fun flipFrontBack(): Boolean {
        if (!joined || flipping) return false
        flipping = true
        return try {
            cameraLock.withLock {
                val publication = room.localParticipant.getTrackPublication(Track.Source.CAMERA) ?: return@withLock false
                val old = publication.track as? LocalVideoTrack ?: return@withLock false
                // A turned-off camera stays off: publishing a new track would switch it on.
                if (publication.muted) return@withLock false
                val target = if (old.options.position == CameraPosition.BACK) CameraPosition.FRONT else CameraPosition.BACK
                if (!hasCamera(target)) return@withLock false
                val flipped = republishCamera(old, publishedQuality ?: quality, forced = userPicked, position = target)
                if (flipped) _localFront.value = target == CameraPosition.FRONT
                flipped
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Any failure (an Error from the SDK included) leaves the call as it was instead of
            // closing the app.
            false
        } finally {
            flipping = false
        }
    }

    private fun hasCamera(position: CameraPosition): Boolean {
        val facing = if (position == CameraPosition.FRONT) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
        val cameras = cameraManager ?: return false
        return try {
            cameras.cameraIdList.any { cameras.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == facing }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * The back camera's light (owner, 2026-11-21). LiveKit's usual camera (Camera2 through WebRTC) cannot turn
     * the light on. Since 2026-12-04 calls start on LiveKit's CameraX camera (see tuneCamera); on a phone where that
     * failed, the camera moves to CameraX the first time the light is wanted, through the same [republishCamera] a
     * flip uses.
     */
    override suspend fun setTorch(on: Boolean): Boolean {
        if (!joined) return false
        return try {
            cameraLock.withLock {
                val publication = room.localParticipant.getTrackPublication(Track.Source.CAMERA) ?: return@withLock !on
                var track = publication.track as? LocalVideoTrack ?: return@withLock !on
                if (publication.muted || track.options.position == CameraPosition.FRONT) return@withLock !on
                var camera = track.capturer.getCameraX()?.value
                if (camera == null) {
                    if (!on) return@withLock true
                    useCameraX()
                    if (!republishCamera(track, publishedQuality ?: quality, forced = userPicked, position = CameraPosition.BACK)) return@withLock false
                    track = _localVideo.value as? LocalVideoTrack ?: return@withLock false
                    camera = withTimeoutOrNull(4_000) { track.capturer.getCameraX()?.first { it != null } } ?: return@withLock false
                }
                if (on && !camera.cameraInfo.hasFlashUnit()) return@withLock false
                camera.cameraControl.enableTorch(on)
                true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Never let the light end the call.
            false
        }
    }

    /** LiveKit's CameraX camera, registered for this call only and kept running in the background like a call. */
    private var cameraXProvider: CameraXProvider? = null
    private val callLifecycle = CallLifecycle()

    private suspend fun useCameraX() {
        if (cameraXProvider != null) return
        withContext(Dispatchers.Main) { callLifecycle.resume() }
        val provider = CameraXHelper.createCameraProvider(callLifecycle)
        CameraCapturerUtils.registerCameraProvider(provider)
        cameraXProvider = provider
    }

    /** Back to the usual Camera2 camera for the tracks created from now on. */
    private fun dropCameraX() {
        cameraXProvider?.let { runCatching { CameraCapturerUtils.unregisterCameraProvider(it) } }
        cameraXProvider = null
    }

    override suspend fun requestPeerSwitchCamera() {
        if (!joined) return
        // Tiny reliable message on our own topic; the payload is unused, the topic carries the meaning.
        room.localParticipant.publishData(SWITCH_CAMERA_PAYLOAD, DataPublishReliability.RELIABLE, topic = TOPIC_SWITCH_CAMERA)
    }

    override fun setCameraZoom(zoom: Float) {
        this.zoom = zoom.coerceIn(1f, MAX_ZOOM)
        // Tell the other phone, so its Zoom menu shows the level this camera is at.
        val level = this.zoom
        scope.launch { sendZoom("is", level) }
    }

    override suspend fun requestPeerCameraZoom(zoom: Float) = sendZoom("set", zoom.coerceIn(1f, MAX_ZOOM))

    private suspend fun sendZoom(kind: String, level: Float) {
        if (!joined) return
        try {
            room.localParticipant.publishData("$kind:$level".encodeToByteArray(), DataPublishReliability.RELIABLE, topic = TOPIC_CAMERA_ZOOM)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Not delivered when the connection is down; the zoom itself still applies here.
        }
    }

    private suspend fun onZoomMessage(text: String) {
        val kind = text.substringBefore(':')
        val level = text.substringAfter(':').toFloatOrNull()?.takeIf { !it.isNaN() }?.coerceIn(1f, MAX_ZOOM) ?: return
        when (kind) {
            "set" -> {
                setCameraZoom(level)
                _events.emit(MediaEvent.CameraZoomedByPeer(level))
            }
            "is" -> _events.emit(MediaEvent.PeerCameraZoom(level))
        }
    }

    /** Publishes the camera the first time it is turned on, with the zoom processor (Auto size). */
    private suspend fun publishOwnCamera() {
        try {
            publishOwnCameraOnce()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // CameraX could not open this phone's camera: once more on the usual Camera2 camera.
            if (cameraXProvider == null) throw e
            dropCameraX()
            publishOwnCameraOnce()
        }
    }

    private suspend fun publishOwnCameraOnce() {
        val p = preset(quality)
        val participant = room.localParticipant
        // The capture defaults already carry this call's size (set at creation and by capQuality).
        val track = participant.createVideoTrack(videoProcessor = zoomProcessor())
        val watch = CameraWatch(track)
        val published = try {
            track.startCapture()
            participant.publishVideoTrack(
                track,
                VideoTrackPublishOptions(
                    videoEncoding = p.encoding,
                    simulcast = false,
                    source = Track.Source.CAMERA,
                    degradationPreference = AUTO_DEGRADATION,
                ),
            )
        } catch (e: Throwable) {
            // The camera must not stay open behind a call that shows none.
            stopCamera(track)
            track.dispose()
            throw e
        }
        if (published) {
            applySent(track)
            tuneCamera(track)
            openAgainWithoutPicture(track, watch, again = 0)
        } else {
            stopCamera(track)
            track.dispose()
            useLiveKitCamera()
        }
    }

    /**
     * LiveKit's own camera track, without zoom, rather than no video. Not with the background blurred: that track cannot blur,
     * and the room would show; then the call goes on by voice.
     */
    private suspend fun useLiveKitCamera() {
        check(!blurOn) { "the camera cannot open with the background blurred" }
        room.localParticipant.setCameraEnabled(true)
    }

    /** The other person's microphone: on only while it is published and not muted. */
    private suspend fun emitRemoteMicrophone() {
        val peer = room.remoteParticipants.values.firstOrNull() ?: return
        val mic = peer.getTrackPublication(Track.Source.MICROPHONE)
        _events.emit(MediaEvent.RemoteMicrophone(on = mic != null && !mic.muted))
    }

    /** The system call (core-telecom) routes audio from now on; see [HandoverAudioHandler]. */
    fun handAudioToSystem() = audio.handOver()

    /** The other person is silenced here while an ordinary phone call is on. */
    private var remoteSilenced = false

    override fun setRemoteSilenced(silenced: Boolean) {
        remoteSilenced = silenced
        for (p in room.remoteParticipants.values) {
            (p.getTrackPublication(Track.Source.MICROPHONE)?.track as? RemoteAudioTrack)?.setVolume(if (silenced) 0.0 else 1.0)
        }
    }

    override fun setSpeakerphone(enabled: Boolean) {
        // With a system call the speaker goes through telecom instead (SystemCallSync).
        if (audio.handedOver) return
        val handler = audio.own
        val wanted = handler.availableAudioDevices.firstOrNull {
            if (enabled) it is AudioDevice.Speakerphone else it is AudioDevice.Earpiece
        }
        // Headsets stay selected when present; this only flips between loudspeaker and earpiece.
        if (handler.availableAudioDevices.none { it is AudioDevice.BluetoothHeadset || it is AudioDevice.WiredHeadset }) {
            handler.selectDevice(wanted)
        }
    }

    private fun preset(q: CaptureQuality): VideoPreset {
        // Blurring every frame is too much for the phone right now: a smaller picture from the camera on.
        if (effectsHeld && blurOn && !userPicked) return Sharp.P360
        val sharp = when (q) {
            CaptureQuality.P1080 -> return Sharp.P1080
            CaptureQuality.P720 -> Sharp.P720
            CaptureQuality.P540 -> Sharp.P540
            CaptureQuality.P360 -> Sharp.P360
        }
        return if (smooth && smoothFps > 30 && !warm) Smooth(sharp, smoothFps) else sharp
    }

    /** A [Sharp] size at a higher frame rate (owner 2026-11-23). */
    private class Smooth(base: Sharp, fps: Int) : VideoPreset {
        override val capture = VideoCaptureParameter(base.capture.width, base.capture.height, fps)
        override val encoding = VideoEncoding(VideoQualityPolicy.maxBitrate(base.capture.height, fps), fps)
    }

    /** LiveKit's 16:9 sizes at 30 fps; the data they may take is in [VideoQualityPolicy.maxBitrate]. */
    private enum class Sharp(width: Int, height: Int) : VideoPreset {
        P360(640, 360),
        P540(960, 540),
        P720(1280, 720),
        P1080(1920, 1080),
        ;

        override val capture = VideoCaptureParameter(width, height, 30)
        override val encoding = VideoEncoding(VideoQualityPolicy.maxBitrate(height, 30), 30)
    }

    override val autoQuality: CaptureQuality get() = quality

    /** Applies the admin's "highest video size" before the camera starts (Admin Console → Settings). */
    override fun capQuality(max: CaptureQuality) {
        quality = VideoQualityPolicy.cap(capable, max)
        room.videoTrackCaptureDefaults = LocalVideoTrackOptions(captureParams = preset(quality).capture)
        room.videoTrackPublishDefaults = publishDefaults(quality)
    }

    /**
     * One copy of the video, not three (owner 2026-12-24: sharper video). In a call of two the server always passed on the
     * large copy, and the two small ones took about 0.5 Mbps of the upload from it (measured: 41 % of the data). What they were
     * for, a receiver on a weak network, is now asked for by that phone ([syncVideoMax]).
     */
    private fun publishDefaults(q: CaptureQuality) = VideoTrackPublishDefaults(
        videoEncoding = preset(q).encoding,
        simulcast = false,
        // When the network is short, keep the frame rate and shrink the picture (see AUTO_DEGRADATION).
        degradationPreference = AUTO_DEGRADATION,
    )

    /** The user picked a fixed size in the call; then the network fallback stays out of the way. */
    @Volatile private var userPicked = false

    /** Sending at most 360p at 30 fps because this phone's connection is poor (owner 2026-11-23). */
    @Volatile private var slowNetwork = false
    private var slowJob: Job? = null

    /** A size change is on its way. */
    private var adapting = false

    /**
     * Follows the network (owner 2026-11-23: "agar network slow hai toh 360p and 30 pr dedo … network ke according
     * quality better ho jaye"). LiveKit rates this phone's connection every few seconds. Poor (or lost) for about
     * 6 s: the camera captures 360p, 30 fps. Good or excellent for about 20 s: back to the size and frame rate the
     * phone chose (up to 60 fps). Only in Auto; a size the user picked is kept. The waits stop one bad or good moment
     * from flipping the picture back and forth.
     *
     * The same camera track stays published and only its capture size changes (owner 2026-12-04, video of a call:
     * the camera went off and on again and again). Until then each change unpublished the camera and published a
     * new one, so the other phone saw the avatar, then a black picture for seconds, on every rating change.
     */
    private fun onLocalConnectionQuality(quality: String) {
        if (userPicked) return
        val poor = quality == "POOR" || quality == "LOST"
        val good = quality == "GOOD" || quality == "EXCELLENT"
        when {
            poor && !slowNetwork -> retarget(slow = true, afterMs = 6_000)
            good && slowNetwork -> retarget(slow = false, afterMs = 20_000)
            // A rating that does not confirm the pending change cancels it.
            else -> slowJob?.cancel()
        }
    }

    private fun retarget(slow: Boolean, afterMs: Long) {
        if (slowJob?.isActive == true) return
        slowJob = scope.launch {
            delay(afterMs)
            slowNetwork = slow
            adaptCamera()
        }
    }

    /**
     * Brings the camera's size and frame rate in line with [preset] (the network, the phone's heat, the blur). Same track,
     * same publication: the other phone keeps the picture (at most a short freeze).
     */
    private suspend fun adaptCamera() {
        if (adapting) return
        adapting = true
        try {
            cameraLock.withLock {
                val publication = room.localParticipant.getTrackPublication(Track.Source.CAMERA)
                val track = publication?.track as? LocalVideoTrack
                // A turned-off camera picks the size up when it is turned on.
                if (userPicked || !joined || released || track == null || publication.muted) return@withLock
                val capture = preset(quality).capture
                if (track.options.captureParams == capture) {
                    applySent(track)
                    return@withLock
                }
                // It closes the camera first: off the main thread, see [stopCamera].
                withContext(Dispatchers.IO) { track.capturer.changeCaptureFormat(capture.width, capture.height, capture.maxFps) }
                // Turning the camera off and on restarts capture from these options; keep them at this size.
                track.options = track.options.copy(captureParams = capture)
                applySent(track)
                // The camera was opened again: its brightness is set again as well.
                scope.launch {
                    delay(CAMERA_SETTLE_MS)
                    if (!released) tuneCamera(track)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // The camera could not change size; it keeps sending as it was.
        } finally {
            adapting = false
        }
    }

    /** What was last set on which track, so that nothing is set twice. */
    private var sentOn: Pair<LocalVideoTrack, VideoQualityPolicy.Sent>? = null

    /** Sends no more than this phone's network carries and the other phone wants; the camera is not touched. */
    private fun applySent(track: LocalVideoTrack) {
        if (userPicked) return
        val capture = track.options.captureParams
        val cap = listOfNotNull(_peerMax.value, if (slowNetwork) 360 else null).minOrNull()
        val sent = VideoQualityPolicy.sent(capture.height, capture.maxFps, cap)
        val last = sentOn
        if (last != null && last.first === track && last.second == sent) return
        if (SentVideo.apply(track, sent.scaleDownBy, sent.maxBitrate, sent.fps)) sentOn = track to sent
    }

    /** The size the camera was last published at (the user's pick or Auto), reused by [restartCamera]. */
    private var publishedQuality: CaptureQuality? = null

    /**
     * Republishes the camera in use at the same size and facing (a fresh capture), for a camera that stopped delivering
     * frames, e.g. when a foldable phone was folded or unfolded (owner 2026-11-30). Not while the camera is being changed
     * anyway.
     */
    override suspend fun restartCamera(): Boolean {
        if (!joined || released || !cameraLock.tryLock()) return false
        try {
            val publication = room.localParticipant.getTrackPublication(Track.Source.CAMERA) ?: return false
            val old = publication.track as? LocalVideoTrack ?: return false
            if (publication.muted) return false
            return republishCamera(old, publishedQuality ?: quality, forced = userPicked)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return false
        } finally {
            cameraLock.unlock()
        }
    }

    /** A size picked while the camera was off; applied when it is turned back on. */
    private var pending: Pair<CaptureQuality, Boolean>? = null

    /**
     * Republishes the camera at the new size. Forced: 30 fps and no WebRTC degradation, so size and
     * frame rate stay whatever the other phone asks for; on a weak network the picture gets blockier instead. Auto: the
     * size follows the network (keep the frame rate, lower the size), as at the start of the call.
     * A fresh track is created: enabling again after an unpublish would reuse LiveKit's cached,
     * stopped default track. The facing camera is kept.
     */
    override suspend fun setVideoQuality(quality: CaptureQuality, forced: Boolean) {
        userPicked = forced
        // A size the user picked wins over the slow-network fallback; Auto lets it work again.
        if (forced) {
            slowJob?.cancel()
            slowNetwork = false
        }
        cameraLock.withLock {
            val publication = room.localParticipant.getTrackPublication(Track.Source.CAMERA)
            val old = publication?.track as? LocalVideoTrack
            if (!joined || old == null) return
            // Republishing a turned-off camera would start sending again; wait until it is turned on.
            if (publication.muted) pending = quality to forced else republishCamera(old, quality, forced)
        }
    }

    private suspend fun republishCamera(
        old: LocalVideoTrack,
        quality: CaptureQuality,
        forced: Boolean,
        /** Open this camera instead of the one in use (front/back flip). */
        position: CameraPosition? = null,
        /** How often this camera was opened again because no picture came. */
        again: Int = 0,
    ): Boolean {
        val p = preset(quality)
        val participant = room.localParticipant
        val options = if (position == null) {
            old.options.copy(captureParams = p.capture)
        } else {
            old.options.copy(captureParams = p.capture, deviceId = null, position = position)
        }
        val fresh = participant.createVideoTrack(options = options, videoProcessor = zoomProcessor())
        val before = CameraWatch(old)
        _localVideo.value = null
        stopCamera(old)
        before.awaitClosed()
        participant.unpublishTrack(old)
        if (released) {
            fresh.dispose()
            return false
        }
        val watch = CameraWatch(fresh)
        fresh.startCapture()
        val published = participant.publishVideoTrack(
            fresh,
            VideoTrackPublishOptions(
                videoEncoding = p.encoding,
                simulcast = false,
                source = Track.Source.CAMERA,
                degradationPreference = if (forced) RtpParameters.DegradationPreference.DISABLED else AUTO_DEGRADATION,
            ),
        )
        if (published) {
            _localVideo.value = fresh
            publishedQuality = quality
            applySent(fresh)
            tuneCamera(fresh)
            openAgainWithoutPicture(fresh, watch, again)
        } else {
            stopCamera(fresh)
            fresh.dispose()
            // The old camera is already unpublished: without this the call would go on with no camera at all (owner
            // 2026-12-01: "camera band ho jata hai").
            try {
                useLiveKitCamera()
                _localVideo.value = participant.getTrackPublication(Track.Source.CAMERA)?.track as? LocalVideoTrack
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Nothing more to try; the camera button can still turn it on again.
                _events.emit(MediaEvent.CameraFailed)
            }
        }
        return published
    }

    /**
     * A camera that was opened but gives no picture: the other person saw black and nothing in the app noticed. It is opened once
     * more, then once more on the usual Camera2 camera; after that the call goes on by voice and says so.
     */
    private fun openAgainWithoutPicture(track: LocalVideoTrack, watch: CameraWatch, again: Int) {
        scope.launch {
            if (watch.delivers()) return@launch
            try {
                cameraLock.withLock {
                    val publication = room.localParticipant.getTrackPublication(Track.Source.CAMERA)
                    // Turned off, turned round or replaced in the meantime.
                    if (released || !joined || publication == null || publication.track !== track || publication.muted) return@launch
                    if (again < 2) {
                        if (again == 1) dropCameraX()
                        republishCamera(track, publishedQuality ?: quality, forced = userPicked, again = again + 1)
                    } else {
                        wantCamera = false
                        stopCamera(track)
                        room.localParticipant.setCameraEnabled(false)
                        _localVideo.value = null
                        _events.emit(MediaEvent.CameraFailed)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                _events.emit(MediaEvent.CameraFailed)
            }
        }
    }

    /**
     * Leaves the room and lets everything go. A camera is closed first and off the main thread, as it may still be opening
     * ([stopCamera]); the microphone is silent from this moment on.
     */
    private fun leaveRoom() {
        val main = Handler(Looper.getMainLooper())
        val camera = room.localParticipant.getTrackPublication(Track.Source.CAMERA)?.track as? LocalVideoTrack
        fun leave() {
            room.disconnect()
            room.release()
            egl?.release()
        }
        if (camera == null) {
            main.post { callLifecycle.destroy() }
            return leave()
        }
        runCatching { (room.localParticipant.getTrackPublication(Track.Source.MICROPHONE)?.track as? LocalAudioTrack)?.enabled = false }
        val left = AtomicBoolean(false)
        thread(name = "leave-call") {
            runCatching { camera.stopCapture() }
            main.post {
                callLifecycle.destroy()
                if (left.compareAndSet(false, true)) leave()
            }
        }
        // A camera that never finishes opening must not keep the call's connection.
        main.postDelayed({ if (left.compareAndSet(false, true)) thread(name = "leave-call") { runCatching { leave() } } }, CAMERA_STUCK_MS)
    }

    override fun disconnect() {
        if (released) return
        released = true
        cameraXProvider?.let { CameraCapturerUtils.unregisterCameraProvider(it) }
        cameraXProvider = null
        _localVideo.value = null
        _remoteVideo.value = null
        leaveRoom()
        audioOnlyJob?.cancel()
        _audioOnly.value = false
        _remoteCameraOff.value = false
        autoAudioOnly = true
        isVideoCall = false
        blurOn = false
        effectsHeld = false
        _effectsPaused.value = false
        _receiveCap.value = null
        _peerMax.value = null
        lastAdviceAtMs = 0L
        blurrer?.close()
        blurrer = null
        scope.cancel()
    }

    /**
     * Both peer connections' WebRTC stats, reduced to plain values (docs/08 §11). Null on any failure. Not on the main thread:
     * LiveKit waits there until its own thread is free, every 2 s, and with that busy the screen stood still.
     */
    override suspend fun stats(): StatsSample? {
        if (released) return null
        return try {
            withContext(Dispatchers.IO) {
                withTimeoutOrNull(1_500) {
                    val publisher: RTCStatsGetter = room::getPublisherRTCStats
                    val subscriber: RTCStatsGetter = room::getSubscriberRTCStats
                    WebRtcStats.sample(publisher.getStats().toRaw(), subscriber.getStats().toRaw())
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun RTCStatsReport.toRaw(): List<RawStat> = statsMap.values.map { RawStat(it.id, it.type, it.members) }
}

/**
 * What Auto gives up first when the network or the phone cannot keep up: picture size, not smoothness
 * (owner request 2026-11-12: do not fall below 25 fps quickly). WebRTC keeps the frame rate and sends a
 * smaller picture. From 2026-11-03 to then it was BALANCED, which lowered both together.
 */
private val AUTO_DEGRADATION = RtpParameters.DegradationPreference.MAINTAIN_FRAMERATE

/** How long a hang-up waits for a camera that is still opening. */
private const val CAMERA_STUCK_MS = 5_000L

/** How long the other phone's last picture stays when its camera track is replaced (flip, size change, light). */
private const val REMOTE_VIDEO_GRACE_MS = 1_500L

/** How much brighter than the camera's own choice the call camera exposes (see tuneCamera); about 2/3 of a stop. */
private const val EXPOSURE_BOOST_EV = 0.67f

/** Poor connection for this long pauses the video (audio-only fallback); good for [VIDEO_BACK_AFTER_MS] brings it back. */
private const val AUDIO_ONLY_AFTER_MS = 15_000L
private const val VIDEO_BACK_AFTER_MS = 20_000L

/** A limit on the other phone's video is asked for again this often, in case the message got lost. */
private const val ASK_AGAIN_MS = 10_000L

/** How long the camera takes to open again after its size or frame rate changed. */
private const val CAMERA_SETTLE_MS = 1_500L

/** A very hot phone keeps the lighter video this long after it was last that hot. */
private const val HOT_HOLD_MS = 60_000L

/** Highest camera zoom (digital); matches CallController.MAX_CAMERA_ZOOM. */
private const val MAX_ZOOM = 3f

/** Device capability check for 1080p capture (docs/08-calling.md §8). */
/**
 * 60 when a camera of this phone reports a 60 fps auto-exposure range and can deliver 1280×720 at 60 fps, and the
 * phone is neither in power-saving mode nor warm; else 30. Phones that cannot keep it up fall back to 30 on their own
 * (the capturer picks the closest range the camera supports).
 */
private fun chooseFrameRate(context: Context): Int {
    val power = context.getSystemService(PowerManager::class.java)
    if (lowEndPhone(context) || power?.isPowerSaveMode == true || (power?.currentThermalStatus ?: 0) >= PowerManager.THERMAL_STATUS_MODERATE) return 30
    val hd = Size(1280, 720)
    val sixty = try {
        val cameras = context.getSystemService(CameraManager::class.java)
        cameras.cameraIdList.any { id ->
            val chars = cameras.getCameraCharacteristics(id)
            val ranges = chars.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES).orEmpty()
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return@any false
            val sizes = map.getOutputSizes(android.graphics.SurfaceTexture::class.java)?.toList().orEmpty()
            // A frame every ≤ 16.7 ms at 720p is 60 fps.
            ranges.any { it.upper >= 60 } && hd in sizes &&
                map.getOutputMinFrameDuration(android.graphics.SurfaceTexture::class.java, hd) <= 16_700_000L
        }
    } catch (_: Exception) {
        false
    }
    return if (sixty) 60 else 30
}

private fun chooseQuality(context: Context): CaptureQuality {
    val power = context.getSystemService(PowerManager::class.java)
    val supports1080p30 = try {
        val cameras = context.getSystemService(CameraManager::class.java)
        cameras.cameraIdList.any { id ->
            val chars = cameras.getCameraCharacteristics(id)
            val map = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return@any false
            val fhd = Size(1920, 1080)
            val sizes = map.getOutputSizes(android.graphics.SurfaceTexture::class.java)?.toList().orEmpty()
            // Minimum frame duration in ns; ≤ 33.4 ms means at least 30 fps at that size.
            fhd in sizes && map.getOutputMinFrameDuration(android.graphics.SurfaceTexture::class.java, fhd) <= 33_400_000L
        }
    } catch (_: Exception) {
        false
    }
    return VideoQualityPolicy.choose(supports1080p30, power?.currentThermalStatus ?: 0, power?.isPowerSaveMode == true, lowEndPhone(context))
}

/** Little memory (Android Go, or under 3 GB): 540p at 30 fps at most, so every frame is encoded in time (owner 2026-12-04). */
private fun lowEndPhone(context: Context): Boolean = try {
    val am = context.getSystemService(android.app.ActivityManager::class.java)
    val info = android.app.ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
    am?.isLowRamDevice == true || (info.totalMem in 1 until 3_000_000_000L)
} catch (_: Exception) {
    false
}

/**
 * LiveKit's usual audio routing until a system call takes over (docs/08-calling.md §10). Two owners
 * of audio mode, focus and routing would fight, so once Android's telecom framework has the call
 * this stops LiveKit's handler. Without a system call it behaves exactly like [AudioSwitchHandler].
 */
private class HandoverAudioHandler(val own: AudioSwitchHandler) : AudioHandler {
    private var started = false

    @Volatile
    var handedOver = false
        private set

    @Synchronized
    override fun start() {
        started = true
        if (!handedOver) own.start()
    }

    @Synchronized
    override fun stop() {
        if (started && !handedOver) own.stop()
        started = false
    }

    /** Starts the audio switch again (it only sees Bluetooth devices allowed when it started). */
    @Synchronized
    fun restart() {
        if (started && !handedOver) {
            own.stop()
            own.start()
        }
    }

    @Synchronized
    fun handOver() {
        if (handedOver) return
        handedOver = true
        if (started) own.stop()
    }

}

/** Keeps the call's CameraX camera running for the whole call, also while the app is in the background. */
private class CallLifecycle : LifecycleOwner {
    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry

    fun resume() {
        if (registry.currentState != Lifecycle.State.DESTROYED) registry.currentState = Lifecycle.State.RESUMED
    }

    fun destroy() {
        // A lifecycle that never started cannot be destroyed (LifecycleRegistry refuses INITIALIZED → DESTROYED).
        if (registry.currentState != Lifecycle.State.INITIALIZED) registry.currentState = Lifecycle.State.DESTROYED
    }
}

/** A place the call can be heard (owner 2026-11-26). */
enum class AudioOutput { BLUETOOTH, WIRED, EARPIECE, SPEAKER }

data class AudioOutputs(
    val available: List<AudioOutput> = emptyList(),
    val selected: AudioOutput? = null,
    /** The connected earbuds' or headset's own name, e.g. "Galaxy Buds2". */
    val bluetoothName: String? = null,
)

private fun outputOf(device: AudioDevice): AudioOutput? = when (device) {
    is AudioDevice.BluetoothHeadset -> AudioOutput.BLUETOOTH
    is AudioDevice.WiredHeadset -> AudioOutput.WIRED
    is AudioDevice.Earpiece -> AudioOutput.EARPIECE
    is AudioDevice.Speakerphone -> AudioOutput.SPEAKER
    else -> null
}
