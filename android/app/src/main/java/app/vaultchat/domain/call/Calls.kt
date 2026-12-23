package app.vaultchat.domain.call

import kotlinx.coroutines.flow.Flow

/** [TALK] is the walkie-talkie: live one-way audio of at most 10 s (D-26); see Talk.kt. */
enum class CallKind { VIDEO, VOICE, TALK }

enum class CallStatus { RINGING, ACCEPTED, ACTIVE, ENDED, DECLINED, CANCELLED, MISSED, FAILED }

data class CallInfo(
    val id: String,
    val kind: CallKind,
    val status: CallStatus,
    val isCaller: Boolean,
    val peerUsername: String,
)

data class JoinInfo(
    val callId: String,
    val livekitUrl: String,
    val livekitToken: String,
    val ringTimeoutSeconds: Int,
    /** The admin's "highest video size" setting; null if the server sent none or an unknown value. */
    val maxQuality: CaptureQuality? = null,
)

enum class CallFailure { NOT_FOUND, IN_PROGRESS, PEER_BUSY, NOT_ACTIVE, MEDIA_UNAVAILABLE, RATE_LIMITED, SESSION_ENDED, NETWORK, UNEXPECTED }

sealed interface CallResult<out T> {
    data class Ok<T>(val value: T) : CallResult<T>
    data class Failure(val reason: CallFailure) : CallResult<Nothing>
}

interface CallRepository {
    suspend fun start(connectionId: String, kind: CallKind): CallResult<JoinInfo>
    suspend fun current(): CallResult<CallInfo?>
    suspend fun get(callId: String): CallResult<CallInfo>
    suspend fun accept(callId: String): CallResult<JoinInfo>
    suspend fun decline(callId: String): CallResult<Unit>
    suspend fun cancel(callId: String): CallResult<Unit>
    suspend fun end(callId: String, reason: String): CallResult<Unit>
    suspend fun diagnostics(callId: String, summary: Map<String, Any?>): CallResult<Unit>
}

/** What the call logic needs from the media layer (LiveKit on Android, a fake in tests). */
sealed interface MediaEvent {
    data object RemoteJoined : MediaEvent
    data object RemoteLeft : MediaEvent
    data object Reconnecting : MediaEvent
    /** This phone is back; [RemoteJoined] or [RemoteLeft] comes just before it and says whether the other person is there. */
    data object Reconnected : MediaEvent
    /** The camera could not be opened (no permission, or another app holds it); the call goes on by voice. */
    data object CameraFailed : MediaEvent
    /** The server closed the room: the call is over, and the server knows why. */
    data object RoomClosed : MediaEvent
    /** The other person's microphone, as the server reports it: published and not muted. */
    data class RemoteMicrophone(val on: Boolean) : MediaEvent
    /** The other person asked, during the call, to flip this phone's camera (front/back). */
    data object CameraSwitchedByPeer : MediaEvent
    /** The other person set this phone's camera zoom during the call (owner request 2026-11-03). */
    data class CameraZoomedByPeer(val zoom: Float) : MediaEvent
    /** The other person's camera zoom, as their phone reports it after each change. */
    data class PeerCameraZoom(val zoom: Float) : MediaEvent
    /** The media connection is gone for good (could not reconnect). */
    data object Disconnected : MediaEvent
}

interface MediaSession {
    val events: Flow<MediaEvent>
    /**
     * Connects and publishes the microphone if [micOn] (and, for video calls, the camera if [cameraOn]),
     * so a mute chosen while it rang holds. Throws on failure.
     */
    suspend fun connect(url: String, token: String, video: Boolean, micOn: Boolean = true, cameraOn: Boolean = true)
    suspend fun setMicrophoneEnabled(enabled: Boolean)
    suspend fun setCameraEnabled(enabled: Boolean)
    /** The size the phone picked by itself (used for "Auto"). */
    val autoQuality: CaptureQuality get() = CaptureQuality.P720
    /**
     * Changes the sent video size mid-call; the camera restarts, so video pauses for a moment.
     * [forced]: send exactly this size at 30 fps (one layer, no automatic lowering); otherwise the
     * size may adapt to the network as in Auto.
     */
    suspend fun setVideoQuality(quality: CaptureQuality, forced: Boolean) = Unit
    /** Caps the size Auto sends at the admin's setting; called before [connect]. */
    fun capQuality(max: CaptureQuality) = Unit
    fun switchCamera()
    /**
     * Turns the back camera's light on or off during a video call (owner, 2026-11-21). Returns false when it
     * could not (no light, front camera, camera off). A no-op returning false where there is no camera.
     */
    suspend fun setTorch(on: Boolean): Boolean = false
    /** Night mode for the sent camera video (owner, 2026-11-21): dark parts of each frame are brightened. */
    fun setNightVideo(on: Boolean) = Unit
    /**
     * Asks the other person's phone to flip its own camera (front/back) during the call. Their app
     * switches its already-shared camera and shows that it happened; it cannot turn a camera on.
     * A no-op where the media layer cannot send it (e.g. the test fake).
     */
    suspend fun requestPeerSwitchCamera() = Unit
    /**
     * Opens the camera in use again at the same size and facing, for a camera that stopped delivering frames
     * ([CameraStall]). Returns whether it was restarted; false where there is no camera or it is turned off.
     */
    suspend fun restartCamera(): Boolean = false
    /**
     * Zooms the video this phone sends (digital zoom: the middle of the picture, enlarged), 1 = none.
     * The other phone is told the new level. A no-op where unsupported (e.g. the test fake).
     */
    fun setCameraZoom(zoom: Float) = Unit
    /** Asks the other person's phone to zoom its camera to [zoom]; like the camera switch, they see a notice. */
    suspend fun requestPeerCameraZoom(zoom: Float) = Unit
    fun setSpeakerphone(enabled: Boolean)
    /** Silences the other person on this phone (while an ordinary phone call is on), or lets them be heard again. */
    fun setRemoteSilenced(silenced: Boolean) = Unit
    /** Releases camera, microphone and the connection. Safe to call more than once. */
    fun disconnect()

    /**
     * Acts on the latest [LinkAdvice] (owner 2026-12-04: smooth video on a weak network), every 2 s in a video call;
     * only changes matter. A no-op where unsupported (e.g. the test fake).
     */
    fun applyLink(advice: LinkAdvice) = Unit

    /** Current WebRTC statistics, or null when unavailable (not connected, or the SDK failed). */
    suspend fun stats(): StatsSample? = null
}
