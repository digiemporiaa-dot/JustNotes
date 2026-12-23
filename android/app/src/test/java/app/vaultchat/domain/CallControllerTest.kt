package app.vaultchat.domain

import app.vaultchat.domain.call.CallController
import app.vaultchat.domain.call.CallEndReason
import app.vaultchat.domain.call.CallFailure
import app.vaultchat.domain.call.CallInfo
import app.vaultchat.domain.call.CallKind
import app.vaultchat.domain.call.CallPhase
import app.vaultchat.domain.call.CallRepository
import app.vaultchat.domain.call.CallResult
import app.vaultchat.domain.call.CallStatus
import app.vaultchat.domain.call.CaptureQuality
import app.vaultchat.domain.call.VideoQualityChoice
import app.vaultchat.domain.call.JoinInfo
import app.vaultchat.domain.call.MediaEvent
import app.vaultchat.domain.call.MediaSession
import app.vaultchat.domain.call.StatsSample
import app.vaultchat.domain.realtime.RealtimeSignal
import app.vaultchat.domain.realtime.RealtimeSignals
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FakeCallRepo : CallRepository {
    var status = CallStatus.RINGING
    var startResult: CallResult<JoinInfo> = CallResult.Ok(JoinInfo("c1", "wss://lk", "tok", 45))
    val calls = mutableListOf<String>()
    val diagnostics = mutableListOf<Map<String, Any?>>()

    /** When set, start() waits for it, like a slow network while the call is being created. */
    var startGate: CompletableDeferred<Unit>? = null
    var acceptGate: CompletableDeferred<Unit>? = null
    /** How long the server takes to hear that the call is over, and how often that fails first. */
    var overMs = 0L
    var overFails = 0
    var cancelResult: CallResult<Unit> = CallResult.Ok(Unit)
    private suspend fun over(result: CallResult<Unit>, what: String): CallResult<Unit> {
        delay(overMs)
        calls += what
        return if (overFails-- > 0) CallResult.Failure(CallFailure.NETWORK) else result
    }
    override suspend fun start(connectionId: String, kind: CallKind): CallResult<JoinInfo> {
        startGate?.await()
        return startResult.also { calls += "start" }
    }
    override suspend fun current() = CallResult.Ok(null)
    override suspend fun get(callId: String) = CallResult.Ok(CallInfo(callId, CallKind.VIDEO, status, true, "bob")).also { calls += "get" }
    override suspend fun accept(callId: String): CallResult<JoinInfo> {
        acceptGate?.await()
        return CallResult.Ok(JoinInfo(callId, "wss://lk", "tok", 45)).also { calls += "accept" }
    }
    override suspend fun decline(callId: String) = over(CallResult.Ok(Unit), "decline")
    override suspend fun cancel(callId: String) = over(cancelResult, "cancel")
    override suspend fun end(callId: String, reason: String) = over(CallResult.Ok(Unit), "end:$reason")
    override suspend fun diagnostics(callId: String, summary: Map<String, Any?>) = CallResult.Ok(Unit).also { diagnostics += summary }
}

class FakeMedia : MediaSession {
    override val events = MutableSharedFlow<MediaEvent>(extraBufferCapacity = 16)
    var connected = false
    var disconnects = 0
    var failConnect = false
    var video: Boolean? = null
    val log = mutableListOf<String>()

    var connectedMic: Boolean? = null
    /** When set, connect() waits for it, as joining the room takes a moment. */
    var connectGate: CompletableDeferred<Unit>? = null
    override suspend fun connect(url: String, token: String, video: Boolean, micOn: Boolean, cameraOn: Boolean) {
        connectGate?.await()
        if (failConnect) throw IllegalStateException("no media")
        connected = true
        this.video = video
        connectedMic = micOn
    }
    override suspend fun setMicrophoneEnabled(enabled: Boolean) { log += "mic:$enabled" }
    /** The camera cannot be opened, as when another app holds it. */
    var cameraBroken = false
    /** When set, the camera takes until then to open. */
    var cameraGate: CompletableDeferred<Unit>? = null
    override suspend fun setCameraEnabled(enabled: Boolean) {
        if (enabled) cameraGate?.await()
        if (enabled && cameraBroken) throw IllegalStateException("no camera")
        log += "cam:$enabled"
    }
    override val autoQuality = CaptureQuality.P1080
    override fun capQuality(max: CaptureQuality) { log += "cap:$max" }
    override suspend fun setVideoQuality(quality: CaptureQuality, forced: Boolean) { log += "quality:$quality" + if (forced) ":forced" else "" }
    override fun setRemoteSilenced(silenced: Boolean) { log += "silenced:$silenced" }
    override fun switchCamera() { log += "switch" }
    var peerSwitchRequests = 0
    override suspend fun requestPeerSwitchCamera() { peerSwitchRequests++; log += "switch-peer" }
    override fun setCameraZoom(zoom: Float) { log += "zoom:$zoom" }
    override suspend fun requestPeerCameraZoom(zoom: Float) { log += "zoom-peer:$zoom" }
    override fun setSpeakerphone(enabled: Boolean) { log += "speaker:$enabled" }
    override fun disconnect() {
        connected = false
        disconnects++
    }
    var nextStats: StatsSample? = null
    override suspend fun stats() = nextStats
    var cameraRestarts = 0
    override suspend fun restartCamera(): Boolean { cameraRestarts++; return true }
}

@OptIn(ExperimentalCoroutinesApi::class)
class CallControllerTest {
    private val repo = FakeCallRepo()
    private val media = FakeMedia()

    private fun TestScope.controller() = CallController(repo, media, backgroundScope, nowMs = { testScheduler.currentTime })

    @Test
    fun `outgoing video call rings, is answered and becomes active when the peer's media arrives`() = runTest {
        val c = controller()
        c.startOutgoing("conn", CallKind.VIDEO, "bob")
        runCurrent()
        assertEquals(CallPhase.RINGING_OUT, c.state.value.phase)
        assertTrue("caller joins the room while ringing", media.connected)
        assertEquals(true, media.video)

        repo.status = CallStatus.ACCEPTED
        advanceTimeBy(CallController.STATUS_POLL_MS + 1)
        assertEquals(CallPhase.CONNECTING, c.state.value.phase)

        media.events.emit(MediaEvent.RemoteJoined)
        runCurrent()
        assertEquals(CallPhase.ACTIVE, c.state.value.phase)
    }

    @Test
    fun `switching the peer camera asks the media layer, and a peer request is surfaced`() = runTest {
        val c = controller()
        c.startOutgoing("conn", CallKind.VIDEO, "bob")
        runCurrent()

        c.switchPeerCamera()
        runCurrent()
        assertEquals(1, media.peerSwitchRequests)

        // The other side flipped our camera: the UI gets a bumped counter to show a notice.
        assertEquals(0, c.state.value.cameraFlippedByPeer)
        media.events.emit(MediaEvent.CameraSwitchedByPeer)
        runCurrent()
        assertEquals(1, c.state.value.cameraFlippedByPeer)
    }

    @Test
    fun `camera zoom - own and peer levels are clamped, sent, and a peer zoom is surfaced`() = runTest {
        val c = controller()
        c.startOutgoing("conn", CallKind.VIDEO, "bob")
        runCurrent()

        c.setMyCameraZoom(2f)
        assertEquals(2f, c.state.value.cameraZoom)
        c.setMyCameraZoom(9f) // above the largest level
        assertEquals(CallController.MAX_CAMERA_ZOOM, c.state.value.cameraZoom)
        c.setPeerCameraZoom(1.5f)
        runCurrent()
        assertEquals(1.5f, c.state.value.peerCameraZoom)
        assertEquals(listOf("zoom:2.0", "zoom:3.0", "zoom-peer:1.5"), media.log.filter { it.startsWith("zoom") })

        // The other side zoomed our camera: state follows and the UI gets a bumped counter for a notice.
        media.events.emit(MediaEvent.CameraZoomedByPeer(2f))
        runCurrent()
        assertEquals(2f, c.state.value.cameraZoom)
        assertEquals(1, c.state.value.cameraZoomedByPeer)
        // Their own report of their zoom updates what our menu shows, without a notice.
        media.events.emit(MediaEvent.PeerCameraZoom(1f))
        runCurrent()
        assertEquals(1f, c.state.value.peerCameraZoom)
        assertEquals(1, c.state.value.cameraZoomedByPeer)
    }

    @Test
    fun `camera zoom does nothing on a voice call`() = runTest {
        val c = controller()
        c.startOutgoing("conn", CallKind.VOICE, "bob")
        runCurrent()
        c.setMyCameraZoom(2f)
        c.setPeerCameraZoom(2f)
        runCurrent()
        assertEquals(1f, c.state.value.cameraZoom)
        assertTrue(media.log.none { it.startsWith("zoom") })
    }

    @Test
    fun `switching the peer camera does nothing on a voice call`() = runTest {
        val c = controller()
        c.startOutgoing("conn", CallKind.VOICE, "bob")
        runCurrent()
        c.switchPeerCamera()
        runCurrent()
        assertEquals(0, media.peerSwitchRequests)
    }

    @Test
    fun `declined and unanswered calls end and release media`() = runTest {
        val c = controller()
        c.startOutgoing("conn", CallKind.VOICE, "bob")
        runCurrent()
        assertEquals(false, media.video)
        repo.status = CallStatus.MISSED
        advanceTimeBy(CallController.STATUS_POLL_MS + 1)
        assertEquals(CallEndReason.NO_ANSWER, c.state.value.endReason)
        assertFalse(media.connected)
        runCurrent()
        assertEquals("no answer is not reported again", false, repo.calls.any { it.startsWith("end:") })
        assertEquals(1, repo.diagnostics.size)
    }

    @Test
    fun `hanging up while ringing cancels, after answer it ends`() = runTest {
        val c = controller()
        c.startOutgoing("conn", CallKind.VIDEO, "bob")
        runCurrent()
        c.hangup()
        runCurrent()
        assertEquals(CallEndReason.CANCELLED, c.state.value.endReason)
        assertTrue("cancel" in repo.calls)

        val c2 = controller()
        repo.status = CallStatus.RINGING
        c2.startOutgoing("conn", CallKind.VIDEO, "bob")
        runCurrent()
        media.events.emit(MediaEvent.RemoteJoined)
        runCurrent()
        c2.hangup()
        runCurrent()
        assertEquals(CallEndReason.HANGUP, c2.state.value.endReason)
        assertTrue("end:hangup" in repo.calls)
    }

    @Test
    fun `incoming call can be accepted, joins media, and ends when the peer hangs up`() = runTest {
        val c = controller()
        c.showIncoming(CallInfo("c9", CallKind.VIDEO, CallStatus.RINGING, false, "alice"))
        assertEquals(CallPhase.RINGING_IN, c.state.value.phase)
        c.accept()
        runCurrent()
        assertTrue("accept" in repo.calls)
        assertTrue(media.connected)
        media.events.emit(MediaEvent.RemoteJoined)
        runCurrent()
        assertEquals(CallPhase.ACTIVE, c.state.value.phase)
        repo.status = CallStatus.ENDED // they hung up
        media.events.emit(MediaEvent.RemoteLeft)
        runCurrent()
        assertEquals(CallEndReason.REMOTE_HANGUP, c.state.value.endReason)
        assertFalse(media.connected)
    }

    @Test
    fun `an unanswered incoming call is answered by the phone after 10 s`() = runTest {
        val c = controller()
        c.showIncoming(CallInfo("c9", CallKind.VIDEO, CallStatus.RINGING, false, "alice"))
        assertEquals(CallPhase.RINGING_IN, c.state.value.phase)
        advanceTimeBy(CallController.AUTO_ANSWER_MS - 1)
        runCurrent()
        assertEquals("still ringing just before the timeout", CallPhase.RINGING_IN, c.state.value.phase)
        advanceTimeBy(2)
        runCurrent()
        assertTrue("accept" in repo.calls)
        assertTrue(media.connected)
    }

    @Test
    fun `an incoming call declined before 10 s is not auto-answered`() = runTest {
        val c = controller()
        c.showIncoming(CallInfo("c9", CallKind.VOICE, CallStatus.RINGING, false, "alice"))
        c.decline()
        runCurrent()
        advanceTimeBy(CallController.AUTO_ANSWER_MS + 1)
        runCurrent()
        assertFalse("accept" in repo.calls)
        assertEquals(CallEndReason.DECLINED, c.state.value.endReason)
    }

    @Test
    fun `declining an incoming call tells the server`() = runTest {
        val c = controller()
        c.showIncoming(CallInfo("c9", CallKind.VOICE, CallStatus.RINGING, false, "alice"))
        c.decline()
        runCurrent()
        assertTrue("decline" in repo.calls)
        assertEquals(CallEndReason.DECLINED, c.state.value.endReason)
    }

    @Test
    fun `gives up after 30 s of reconnecting, but recovers if the network returns in time`() = runTest {
        val c = controller()
        c.showIncoming(CallInfo("c9", CallKind.VIDEO, CallStatus.RINGING, false, "alice"))
        repo.status = CallStatus.ACTIVE
        c.accept()
        runCurrent()
        media.events.emit(MediaEvent.RemoteJoined)
        runCurrent()

        media.events.emit(MediaEvent.Reconnecting)
        runCurrent()
        assertEquals(CallPhase.RECONNECTING, c.state.value.phase)
        advanceTimeBy(10_000)
        media.events.emit(MediaEvent.Reconnected)
        runCurrent()
        assertEquals(CallPhase.ACTIVE, c.state.value.phase)

        media.events.emit(MediaEvent.Reconnecting)
        runCurrent()
        advanceTimeBy(CallController.RECONNECT_GIVE_UP_MS + 1)
        assertEquals(CallEndReason.NETWORK_LOST, c.state.value.endReason)
        runCurrent()
        assertTrue("end:network_lost" in repo.calls)
        assertEquals(2, c.state.value.reconnects)
    }

    @Test
    fun `media connection failure ends the call and reports an error`() = runTest {
        media.failConnect = true
        val c = controller()
        c.startOutgoing("conn", CallKind.VIDEO, "bob")
        // runCurrent (not advanceUntilIdle): the controller runs in backgroundScope, which
        // advanceUntilIdle deliberately does not wait for.
        runCurrent()
        assertEquals(CallEndReason.FAILED, c.state.value.endReason)
        assertTrue("end:error" in repo.calls)
    }

    @Test
    fun `busy and unavailable are reported without contacting media`() = runTest {
        repo.startResult = CallResult.Failure(CallFailure.IN_PROGRESS)
        val c = controller()
        c.startOutgoing("conn", CallKind.VIDEO, "bob")
        runCurrent()
        assertEquals(CallEndReason.BUSY, c.state.value.endReason)
        // The other person on a call with someone else is told apart (owner 2026-11-22).
        repo.startResult = CallResult.Failure(CallFailure.PEER_BUSY)
        val peer = controller()
        peer.startOutgoing("conn", CallKind.VOICE, "bob")
        runCurrent()
        assertEquals(CallEndReason.PEER_BUSY, peer.state.value.endReason)
        repo.startResult = CallResult.Failure(CallFailure.MEDIA_UNAVAILABLE)
        val c2 = controller()
        c2.startOutgoing("conn", CallKind.VIDEO, "bob")
        runCurrent()
        assertEquals(CallEndReason.MEDIA_UNAVAILABLE, c2.state.value.endReason)
        assertFalse(media.connected)
    }

    @Test
    fun `controls toggle microphone, camera and speaker, and voice calls have no camera`() = runTest {
        val c = controller()
        c.startOutgoing("conn", CallKind.VOICE, "bob")
        runCurrent()
        c.toggleMicrophone()
        c.toggleCamera()
        c.toggleSpeaker()
        runCurrent()
        assertFalse(c.state.value.micOn)
        assertFalse(c.state.value.cameraOn)
        assertTrue("mic:false" in media.log)
        assertFalse(media.log.any { it.startsWith("cam:") })
        assertTrue("speaker:true" in media.log)
    }

    @Test
    fun `a mute chosen while it rings holds when the call connects`() = runTest {
        val c = controller()
        c.showIncoming(CallInfo("c1", CallKind.VIDEO, CallStatus.RINGING, isCaller = false, peerUsername = "bob"))
        c.toggleMicrophone()
        runCurrent()
        assertFalse(c.state.value.micOn)
        c.accept()
        runCurrent()
        assertTrue(media.connected)
        assertEquals("joins muted", false, media.connectedMic)
    }

    @Test
    fun `quick repeated mute taps end in the state the screen shows`() = runTest {
        val c = controller()
        c.startOutgoing("conn", CallKind.VIDEO, "bob")
        runCurrent()
        repeat(3) { c.toggleMicrophone() }
        runCurrent()
        assertFalse(c.state.value.micOn)
        assertEquals("mic:false", media.log.last { it.startsWith("mic:") })
    }

    @Test
    fun `the other person's mute is shown as the server reports it`() = runTest {
        val c = controller()
        c.startOutgoing("conn", CallKind.VIDEO, "bob")
        runCurrent()
        media.events.emit(MediaEvent.RemoteJoined)
        runCurrent()
        assertTrue(c.state.value.remoteMicOn)
        media.events.emit(MediaEvent.RemoteMicrophone(on = false))
        runCurrent()
        assertFalse(c.state.value.remoteMicOn)
        media.events.emit(MediaEvent.RemoteMicrophone(on = true))
        runCurrent()
        assertTrue(c.state.value.remoteMicOn)
    }

    @Test
    fun `the admin's highest video size is applied before the call joins`() = runTest {
        repo.startResult = CallResult.Ok(JoinInfo("c1", "wss://lk", "tok", 45, maxQuality = CaptureQuality.P720))
        val c = controller()
        c.startOutgoing("conn", CallKind.VIDEO, "bob")
        runCurrent()
        assertTrue(media.connected)
        assertEquals("cap:P720", media.log.first { it.startsWith("cap:") })
    }

    @Test
    fun `the sent video size can be changed during the call, and Auto returns to the phone's own pick`() = runTest {
        val c = controller()
        c.startOutgoing("conn", CallKind.VIDEO, "bob")
        runCurrent()
        c.setVideoQuality(VideoQualityChoice.P540)
        runCurrent()
        assertEquals(VideoQualityChoice.P540, c.state.value.videoQuality)
        c.setVideoQuality(VideoQualityChoice.AUTO)
        runCurrent()
        assertEquals(listOf("quality:P540:forced", "quality:P1080"), media.log.filter { it.startsWith("quality:") })
    }

    @Test
    fun `voice calls have no video size to change`() = runTest {
        val c = controller()
        c.startOutgoing("conn", CallKind.VOICE, "bob")
        runCurrent()
        c.setVideoQuality(VideoQualityChoice.P360)
        runCurrent()
        assertEquals(VideoQualityChoice.AUTO, c.state.value.videoQuality)
        assertFalse(media.log.any { it.startsWith("quality:") })
    }

    @Test
    fun `diagnostics contain numbers and labels only`() = runTest {
        val c = controller()
        c.startOutgoing("conn", CallKind.VIDEO, "bob")
        runCurrent()
        media.events.emit(MediaEvent.RemoteJoined)
        runCurrent()
        advanceTimeBy(65_000)
        c.hangup()
        runCurrent()
        val d = repo.diagnostics.single()
        assertEquals(setOf("kind", "endReason", "durationSec", "reconnects"), d.keys)
        assertEquals(65L, d["durationSec"])
    }

    @Test
    fun `call statistics are sampled while connected and summarised at the end`() = runTest {
        val c = controller()
        c.startOutgoing("conn", CallKind.VIDEO, "bob")
        runCurrent()
        var sent = 0L
        media.nextStats = StatsSample(rttMs = 80.0, bytesSent = 0, sendWidth = 1280, sendHeight = 720, candidateType = "srflx", protocol = "udp")
        media.events.emit(MediaEvent.RemoteJoined)
        runCurrent()
        repeat(5) {
            sent += 250_000 // 1 Mbps over 2 s
            media.nextStats = media.nextStats!!.copy(bytesSent = sent, rttMs = 80.0 + it * 10)
            advanceTimeBy(CallController.STATS_INTERVAL_MS)
        }
        assertEquals("the debug overlay sees the latest sample", 120.0, c.liveStats.value?.rttMs)
        runCurrent() // the sample due at this very moment
        c.hangup()
        runCurrent()
        val d = repo.diagnostics.single()
        assertEquals(6, d["statsSamples"])
        assertEquals(80, d["rttMsMin"])
        assertEquals(120, d["rttMsMax"])
        assertEquals(1000, d["sendKbpsAvg"])
        assertEquals("1280x720", d["sendResMax"])
        assertEquals("srflx/udp", d["path"])
        assertTrue("within the server's 40-key limit", d.size <= 40)
    }

    @Test
    fun `a live call signal ends the ringing at once instead of at the next poll`() = runTest {
        val live = object : RealtimeSignals {
            override val signals = MutableSharedFlow<RealtimeSignal>(extraBufferCapacity = 8)
            override val connected = MutableStateFlow(true)
        }
        val c = CallController(repo, media, backgroundScope, { testScheduler.currentTime }, live)
        c.startOutgoing("conn", CallKind.VIDEO, "bob")
        runCurrent()
        repo.status = CallStatus.DECLINED
        advanceTimeBy(5_000)
        assertEquals("no 2 s polling while connected", CallPhase.RINGING_OUT, c.state.value.phase)
        live.signals.emit(RealtimeSignal.CallChanged("c1"))
        runCurrent()
        assertEquals(CallEndReason.DECLINED, c.state.value.endReason)
    }

    @Test
    fun `a camera that stops delivering frames is restarted, at most once per cooldown and only while on`() = runTest {
        val c = controller()
        c.startOutgoing("conn", CallKind.VIDEO, "bob")
        runCurrent()
        media.nextStats = StatsSample(sourceFrames = 100, framesEncoded = 90)
        media.events.emit(MediaEvent.RemoteJoined)
        runCurrent()
        fun tick() { advanceTimeBy(CallController.STATS_INTERVAL_MS); runCurrent() }

        // Frames keep coming: nothing happens.
        for (f in listOf(160L, 220L, 280L)) { media.nextStats = StatsSample(sourceFrames = f, framesEncoded = f - 10); tick() }
        assertEquals(0, media.cameraRestarts)

        // The camera stops: restarted once three samples agree.
        media.nextStats = StatsSample(sourceFrames = 400, framesEncoded = 390)
        repeat(3) { tick() }
        assertEquals(1, media.cameraRestarts)

        // Still stopped: not again before the cooldown, then once more.
        repeat(3) { tick() }
        assertEquals(1, media.cameraRestarts)
        repeat(2) { tick() }
        assertEquals(2, media.cameraRestarts)

        // Turned off by the user: frames stop on purpose, no restart.
        c.toggleCamera()
        runCurrent()
        repeat(8) { tick() }
        assertEquals(2, media.cameraRestarts)

        c.hangup()
        runCurrent()
        assertEquals("the Calls page shows how often the camera was restarted", 2, repo.diagnostics.single()["cameraRestarts"])
    }

    @Test
    fun `hanging up while the call is still being created cancels it on the server and never rings`() = runTest {
        val c = controller()
        val gate = CompletableDeferred<Unit>()
        repo.startGate = gate
        c.startOutgoing("conn", CallKind.VIDEO, "bob")
        runCurrent()
        assertEquals(CallPhase.STARTING, c.state.value.phase)

        c.hangup()
        runCurrent()
        assertEquals(CallPhase.ENDED, c.state.value.phase)

        // The server answers after the hang-up: the call is cancelled, not brought back.
        gate.complete(Unit)
        runCurrent()
        assertEquals(CallPhase.ENDED, c.state.value.phase)
        assertEquals(listOf("start", "cancel"), repo.calls)
        assertFalse("no media join for a call the person hung up", media.connected)
    }

    @Test
    fun `End closes the microphone and camera at once, however slow the network is, and the server still hears it`() = runTest {
        val c = controller()
        c.startOutgoing("conn", CallKind.VIDEO, "bob")
        runCurrent()
        media.events.emit(MediaEvent.RemoteJoined)
        runCurrent()
        repo.overMs = 10_000
        repo.overFails = 2
        c.hangup()
        runCurrent()
        assertEquals(CallPhase.ENDED, c.state.value.phase)
        assertEquals(CallEndReason.HANGUP, c.state.value.endReason)
        assertFalse(media.connected)
        advanceTimeBy(60_000)
        assertEquals("told again until it went through", 3, repo.calls.count { it == "end:hangup" })
        assertEquals(1, repo.diagnostics.size)
    }

    @Test
    fun `declining is instant too`() = runTest {
        val c = controller()
        repo.overMs = 10_000
        c.showIncoming(CallInfo("c1", CallKind.VIDEO, CallStatus.RINGING, false, "alice"))
        runCurrent()
        c.decline()
        runCurrent()
        assertEquals(CallEndReason.DECLINED, c.state.value.endReason)
        advanceTimeBy(11_000)
        assertEquals(listOf("decline"), repo.calls.filter { it != "get" })
    }

    @Test
    fun `a call answered just as it is cancelled is ended, not left running for the other person`() = runTest {
        val c = controller()
        c.startOutgoing("conn", CallKind.VOICE, "bob")
        runCurrent()
        repo.cancelResult = CallResult.Failure(CallFailure.NOT_ACTIVE)
        c.hangup()
        runCurrent()
        assertEquals(CallEndReason.CANCELLED, c.state.value.endReason)
        assertEquals(listOf("cancel", "end:hangup"), repo.calls.filter { it == "cancel" || it.startsWith("end") })
    }

    @Test
    fun `hanging up while an accept is on its way joins nothing`() = runTest {
        val c = controller()
        val gate = CompletableDeferred<Unit>()
        repo.acceptGate = gate
        c.showIncoming(CallInfo("c1", CallKind.VIDEO, CallStatus.RINGING, false, "alice"))
        c.accept()
        runCurrent()
        c.hangup()
        runCurrent()
        assertEquals(CallPhase.ENDED, c.state.value.phase)
        gate.complete(Unit)
        runCurrent()
        assertFalse(media.connected)
        assertEquals("the accept won on the server: it is told once more", listOf("end:hangup", "accept", "end:hangup"), repo.calls.filter { it != "get" })
    }

    @Test
    fun `hanging up while the media connects leaves nothing open`() = runTest {
        val c = controller()
        val gate = CompletableDeferred<Unit>()
        media.connectGate = gate
        c.startOutgoing("conn", CallKind.VIDEO, "bob")
        runCurrent()
        c.hangup()
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        assertEquals(CallPhase.ENDED, c.state.value.phase)
        assertFalse(media.connected)
    }

    /** A video call that both people are in. */
    private suspend fun TestScope.activeCall(): CallController {
        val c = controller()
        c.startOutgoing("conn", CallKind.VIDEO, "bob")
        runCurrent()
        repo.status = CallStatus.ACTIVE
        media.events.emit(MediaEvent.RemoteJoined)
        runCurrent()
        assertEquals(CallPhase.ACTIVE, c.state.value.phase)
        return c
    }

    @Test
    fun `a phone that changes networks leaves and comes back without ending the call`() = runTest {
        val c = activeCall()
        media.events.emit(MediaEvent.RemoteLeft)
        runCurrent()
        assertEquals(CallPhase.RECONNECTING, c.state.value.phase)
        assertTrue(c.state.value.peerAway)
        assertTrue(media.connected)
        advanceTimeBy(8_000)
        media.events.emit(MediaEvent.RemoteJoined)
        runCurrent()
        assertEquals(CallPhase.ACTIVE, c.state.value.phase)
        assertFalse(c.state.value.peerAway)
        advanceTimeBy(60_000)
        assertEquals(CallPhase.ACTIVE, c.state.value.phase)
        assertEquals("only this phone's own reconnects are counted", 0, c.state.value.reconnects)
    }

    @Test
    fun `a hang-up still ends the call at once, because the server says so`() = runTest {
        val c = activeCall()
        repo.status = CallStatus.ENDED
        media.events.emit(MediaEvent.RemoteLeft)
        runCurrent()
        assertEquals(CallEndReason.REMOTE_HANGUP, c.state.value.endReason)
        assertFalse(media.connected)
    }

    @Test
    fun `someone who does not come back ends the call after a while`() = runTest {
        val c = activeCall()
        media.events.emit(MediaEvent.RemoteLeft)
        advanceTimeBy(CallController.PEER_BACK_MS - 1_000)
        assertEquals(CallPhase.RECONNECTING, c.state.value.phase)
        advanceTimeBy(1_100)
        assertEquals(CallEndReason.REMOTE_HANGUP, c.state.value.endReason)
        assertTrue("end:hangup" in repo.calls)
    }

    @Test
    fun `the other person left while this phone was reconnecting - the call does not stay on alone`() = runTest {
        val c = activeCall()
        media.events.emit(MediaEvent.Reconnecting)
        runCurrent()
        media.events.emit(MediaEvent.RemoteLeft)
        runCurrent()
        assertFalse("it is this phone that is away", c.state.value.peerAway)
        media.events.emit(MediaEvent.Reconnected)
        runCurrent()
        assertTrue(c.state.value.peerAway)
        advanceTimeBy(CallController.PEER_BACK_MS + 100)
        assertEquals(CallPhase.ENDED, c.state.value.phase)
    }

    @Test
    fun `someone joining while this phone is still reconnecting does not hide that`() = runTest {
        val c = activeCall()
        media.events.emit(MediaEvent.Reconnecting)
        media.events.emit(MediaEvent.RemoteLeft)
        media.events.emit(MediaEvent.RemoteJoined)
        runCurrent()
        assertEquals(CallPhase.RECONNECTING, c.state.value.phase)
        advanceTimeBy(CallController.RECONNECT_GIVE_UP_MS + 100)
        assertEquals(CallEndReason.NETWORK_LOST, c.state.value.endReason)
    }

    @Test
    fun `a caller whose network changes while it rings goes on ringing, and the answer still counts`() = runTest {
        val c = controller()
        c.startOutgoing("conn", CallKind.VIDEO, "bob")
        runCurrent()
        media.events.emit(MediaEvent.Reconnecting)
        media.events.emit(MediaEvent.RemoteLeft) // nobody in the room yet
        media.events.emit(MediaEvent.Reconnected)
        runCurrent()
        assertEquals(CallPhase.RINGING_OUT, c.state.value.phase)
        // Answered during a reconnect: known, and given the usual time to join.
        media.events.emit(MediaEvent.Reconnecting)
        repo.status = CallStatus.ACCEPTED
        advanceTimeBy(CallController.STATUS_POLL_MS + 1)
        media.events.emit(MediaEvent.Reconnected)
        runCurrent()
        assertEquals(CallPhase.CONNECTING, c.state.value.phase)
        advanceTimeBy(CallController.JOIN_GIVE_UP_MS + 100)
        assertEquals(CallEndReason.NETWORK_LOST, c.state.value.endReason)
    }

    @Test
    fun `when the server closes the room the reason comes from the server`() = runTest {
        val c = controller()
        c.startOutgoing("conn", CallKind.VOICE, "bob")
        runCurrent()
        repo.status = CallStatus.DECLINED
        media.events.emit(MediaEvent.RoomClosed)
        runCurrent()
        assertEquals(CallEndReason.DECLINED, c.state.value.endReason)

        // A server that says nothing: over all the same.
        repo.status = CallStatus.RINGING
        val d = activeCall()
        media.events.emit(MediaEvent.RoomClosed)
        advanceTimeBy(CallController.REASON_WAIT_MS + 100)
        assertEquals(CallEndReason.REMOTE_HANGUP, d.state.value.endReason)
    }

    @Test
    fun `a camera that does not open leaves a voice call and a camera button that says off`() = runTest {
        val c = activeCall()
        media.events.emit(MediaEvent.CameraFailed)
        runCurrent()
        assertEquals(CallPhase.ACTIVE, c.state.value.phase)
        assertFalse(c.state.value.cameraOn)
        assertEquals(1, c.state.value.cameraProblems)
        // Tried again with the button: still broken, then free again.
        media.cameraBroken = true
        c.toggleCamera()
        runCurrent()
        assertFalse(c.state.value.cameraOn)
        assertEquals(2, c.state.value.cameraProblems)
        media.cameraBroken = false
        c.toggleCamera()
        runCurrent()
        assertTrue(c.state.value.cameraOn)
        assertTrue("cam:true" in media.log)
    }

    @Test
    fun `muting does not wait for a camera that is being opened`() = runTest {
        val c = activeCall()
        c.toggleCamera()
        runCurrent()
        media.cameraGate = CompletableDeferred()
        c.toggleCamera()
        runCurrent()
        c.toggleMicrophone()
        runCurrent()
        assertTrue("mic:false" in media.log)
        assertFalse("cam:true" in media.log)
    }

    @Test
    fun `an ordinary phone call puts the call on hold, and afterwards everything is as it was`() = runTest {
        val c = activeCall()
        media.log.clear()
        c.hold(true)
        runCurrent()
        assertEquals(setOf("silenced:true", "mic:false", "cam:false"), media.log.toSet())
        assertTrue(c.state.value.onHold)
        assertTrue("the buttons keep what the person chose", c.state.value.micOn && c.state.value.cameraOn)
        media.log.clear()
        c.hold(false)
        runCurrent()
        assertEquals(setOf("silenced:false", "mic:true", "cam:true"), media.log.toSet())
        // Muted before the phone call: muted after it.
        c.toggleMicrophone()
        c.hold(true)
        c.hold(false)
        runCurrent()
        assertEquals("mic:false", media.log.last { it.startsWith("mic") })
    }
}
