package app.vaultchat.platform.call;

import io.livekit.android.room.track.LocalVideoTrack;
import java.util.List;
import livekit.org.webrtc.RtpParameters;
import livekit.org.webrtc.RtpTransceiver;

/**
 * Sets how much smaller each sent copy of the camera video is than the camera's own picture. LiveKit works that out once,
 * when the track is published; after the camera went from 720p to 360p the smallest copy was a 90p one.
 *
 * In Java because LiveKit keeps the track's transceiver to its own Kotlin module. The compiler still checks the name, so
 * an SDK update that moves it fails the build instead of the call.
 */
final class SimulcastLayers {
    private SimulcastLayers() {}

    interface Scales {
        List<Double> of(int copies);
    }

    /** Returns false when nothing was changed (not published yet, one copy only, or WebRTC refused). */
    static boolean apply(LocalVideoTrack track, Scales scales) {
        RtpTransceiver transceiver = track.getTransceiver$livekit_android_sdk_release();
        if (transceiver == null) return false;
        RtpParameters parameters = transceiver.getSender().getParameters();
        if (parameters == null || parameters.encodings.size() < 2) return false;
        List<Double> wanted = scales.of(parameters.encodings.size());
        for (int i = 0; i < parameters.encodings.size(); i++) parameters.encodings.get(i).scaleResolutionDownBy = wanted.get(i);
        return transceiver.getSender().setParameters(parameters);
    }
}
