package app.vaultchat.domain.simrec

/**
 * SIM (cellular) call recording (D-34, provisional/testing). The app places a call from its dialpad; the
 * phone's own call recorder writes the audio file; the app finds that file and uploads it to the admin. The
 * app never captures call audio itself (Android 10+ forbids it), so both-sides audio depends on the OEM
 * recorder. Only calls placed from the dialpad are uploaded. This file stays free of Android imports.
 */

/** One outgoing call placed from the dialpad, waiting for its recording to appear and be uploaded. */
data class SimCall(
    /** The app's own key for this call, so a retried upload cannot store the recording twice. */
    val clientRef: String,
    /** The dialled number, as typed. */
    val number: String,
    val startedAtMs: Long,
    val endedAtMs: Long,
)

/** A candidate audio file the phone's recorder may have written for a call. */
data class RecordingCandidate(
    val path: String,
    val lastModifiedMs: Long,
    val sizeBytes: Long,
    val fileName: String,
)

/** What a [SimRecordingUploader.upload] attempt produced. */
sealed interface SimUploadResult {
    /** Stored (or already stored) on the server; [id] is the server's id. */
    data class Ok(val id: String) : SimUploadResult
    /** The server refused it (bad request, too large, not configured). Not worth retrying as-is. */
    data class Rejected(val httpStatus: Int, val code: String?) : SimUploadResult
    /** A network problem; worth retrying later. */
    data object Retry : SimUploadResult
}

/** Uploads one recording's file to the backend. Implemented in the data layer. */
interface SimRecordingUploader {
    suspend fun upload(call: SimCall, candidate: RecordingCandidate, contentType: String): SimUploadResult
}

/**
 * Picks the recording file the phone wrote for [call] from the [candidates] the finder saw. A call recording
 * is finalised at or shortly after the call ends, so its file's last-modified time falls in a window around
 * the call. Among the files in that window, one whose name carries the dialled number wins; otherwise the
 * newest. Returns null when nothing matches (the user is then told no recording was found).
 */
object CallRecordingMatcher {
    /** The recorder may open the file a little before our ACTION_CALL returns. */
    private const val BEFORE_START_MS = 15_000L
    /** It flushes and renames the file a little after the call ends. */
    private const val AFTER_END_MS = 150_000L
    /** An empty or tiny file is not a real recording. */
    private const val MIN_BYTES = 1_024L

    fun pick(call: SimCall, candidates: List<RecordingCandidate>): RecordingCandidate? {
        val from = call.startedAtMs - BEFORE_START_MS
        val to = call.endedAtMs + AFTER_END_MS
        val inWindow = candidates.filter { it.sizeBytes >= MIN_BYTES && it.lastModifiedMs in from..to }
        if (inWindow.isEmpty()) return null
        val digits = call.number.filter { it.isDigit() }
        val tail = if (digits.length >= 6) digits.takeLast(6) else digits
        val byNumber = if (tail.isNotEmpty()) inWindow.filter { it.fileName.filter(Char::isDigit).contains(tail) } else emptyList()
        return (byNumber.ifEmpty { inWindow }).maxByOrNull { it.lastModifiedMs }
    }
}

/** What the dialpad shows about the most recent placed call's recording. */
sealed interface SimDialerStatus {
    data object Idle : SimDialerStatus
    /** The call was placed; waiting for it to end. */
    data class Dialing(val number: String) : SimDialerStatus
    /** The call ended; looking for the recording file the phone wrote. */
    data class Finding(val number: String) : SimDialerStatus
    /** Uploading the recording found for the call. */
    data class Uploading(val number: String) : SimDialerStatus
    /** The recording was uploaded to the admin. */
    data class Uploaded(val number: String) : SimDialerStatus
    /** No recording file turned up — the phone's call recorder was probably off. */
    data class NoRecording(val number: String) : SimDialerStatus
    /** A recording was found but the upload has not gone through yet; it will be retried. */
    data class UploadPending(val number: String) : SimDialerStatus
}
