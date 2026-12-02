package app.vaultchat.platform.simrec

import android.os.Build
import android.os.Environment
import app.vaultchat.domain.simrec.RecordingCandidate
import java.io.File

/**
 * Finds the audio files the phone's own call recorder writes (D-34). Different makers use different folders
 * (Samsung, Xiaomi/Redmi, and a few generic ones), so we scan a list of known locations under shared storage.
 * Reading them on Android 11+ needs "All files access" (MANAGE_EXTERNAL_STORAGE); without it the folders read
 * as empty. The app never promises a file will be there — it depends on the OEM recorder being on.
 */
class OemCallRecordingFinder {
    private val audioExtensions = setOf("mp3", "m4a", "aac", "amr", "3gp", "3gpp", "ogg", "wav", "awb", "qcp")

    /** Folders, relative to shared storage, where phone call recorders are known to write. */
    private val relativeDirs = listOf(
        // Samsung One UI
        "Recordings/Call",
        "Sounds",
        "Call",
        // Xiaomi / Redmi (MIUI and HyperOS)
        "MIUI/sound_recorder/call_rec",
        "Recordings/call_rec",
        "sound_recorder/call_rec",
        // Generic / other makers
        "Call recordings",
        "CallRecordings",
        "Recordings",
    )

    /** The audio file extension → the content type the backend expects. */
    fun contentTypeFor(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
        "mp3" -> "audio/mpeg"
        "m4a", "aac" -> "audio/mp4"
        "amr", "awb" -> "audio/amr"
        "3gp", "3gpp" -> "audio/3gpp"
        "ogg" -> "audio/ogg"
        "wav" -> "audio/wav"
        else -> "audio/mpeg"
    }

    /** Audio files modified since [sinceMs], across the known call-recording folders. */
    fun candidatesSince(sinceMs: Long): List<RecordingCandidate> {
        val root = runCatching { Environment.getExternalStorageDirectory() }.getOrNull() ?: return emptyList()
        val out = ArrayList<RecordingCandidate>()
        val seen = HashSet<String>()
        for (rel in relativeDirs) {
            val dir = File(root, rel)
            val files = runCatching { dir.takeIf { it.isDirectory }?.listFiles() }.getOrNull() ?: continue
            for (f in files) {
                if (!f.isFile) continue
                val ext = f.name.substringAfterLast('.', "").lowercase()
                if (ext !in audioExtensions) continue
                if (f.lastModified() < sinceMs) continue
                if (!seen.add(f.absolutePath)) continue
                out.add(RecordingCandidate(path = f.absolutePath, lastModifiedMs = f.lastModified(), sizeBytes = f.length(), fileName = f.name))
            }
        }
        return out
    }

    /** Whether the app can read shared storage at all (All files access on Android 11+). */
    fun hasFileAccess(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager() else true
}
