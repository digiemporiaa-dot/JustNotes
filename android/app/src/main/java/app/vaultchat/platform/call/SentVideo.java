package app.vaultchat.platform.call;

import io.livekit.android.room.track.LocalVideoTrack;
import livekit.org.webrtc.RtpParameters;
import livekit.org.webrtc.RtpTransceiver;

/**
 * Changes what is sent of the camera video during a call (how much smaller than the camera's picture, how much data, how
 * many frames) without touching the camera: the other phone keeps the picture, with no gap.
 *
 * In Java because LiveKit keeps the track's transceiver to its own Kotlin module. The compiler still checks the name, so
 * an SDK update that moves it fails the build instead of the call.
 */
final class SentVideo {
    private SentVideo() {}

    /** Returns false when nothing was changed (not published yet, or WebRTC refused). */
    static boolean apply(LocalVideoTrack track, double scaleDownBy, int maxBitrate, int maxFps) {
        RtpTransceiver transceiver = track.getTransceiver$livekit_android_sdk_release();
        if (transceiver == null) return false;
        RtpParameters parameters = transceiver.getSender().getParameters();
        if (parameters == null || parameters.encodings.size() != 1) return false;
        RtpParameters.Encoding encoding = parameters.encodings.get(0);
        encoding.scaleResolutionDownBy = scaleDownBy;
        encoding.maxBitrateBps = maxBitrate;
        encoding.maxFramerate = maxFps;
        return transceiver.getSender().setParameters(parameters);
    }
}
