package app.vaultchat.platform.simrec

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.telephony.PhoneStateListener
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import androidx.core.content.ContextCompat
import app.vaultchat.domain.simrec.CallRecordingMatcher
import app.vaultchat.domain.simrec.RecordingCandidate
import app.vaultchat.domain.simrec.SimCall
import app.vaultchat.domain.simrec.SimDialerStatus
import app.vaultchat.domain.simrec.SimRecordingUploader
import app.vaultchat.domain.simrec.SimUploadResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * Places a cellular call from the app's dialpad and, once it ends, finds the recording the phone's own call
 * recorder wrote and uploads it to the admin (D-34). The app never records the audio itself. Only calls placed
 * here are uploaded. Uploads that fail (network) are kept and retried on the next app start.
 */
class SimCallCoordinator(
    context: Context,
    private val finder: OemCallRecordingFinder,
    private val uploader: SimRecordingUploader,
    private val scope: CoroutineScope,
) {
    private val appContext = context.applicationContext
    private val telephony = appContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
    private val prefs = appContext.getSharedPreferences("sim_recordings", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()

    private val _status = MutableStateFlow<SimDialerStatus>(SimDialerStatus.Idle)
    val status: StateFlow<SimDialerStatus> = _status

    @Serializable
    private data class Pending(val clientRef: String, val number: String, val startedAt: Long, val endedAt: Long, val path: String, val contentType: String)

    /** The call placed from the dialpad that we are still watching, if any. */
    @Volatile private var active: SimCall? = null
    @Volatile private var sawOffHook = false
    private var callback: TelephonyCallback? = null
    @Suppress("DEPRECATION") private var legacyListener: PhoneStateListener? = null

    fun hasFileAccess(): Boolean = finder.hasFileAccess()

    /** Places the call and begins watching for its end. The caller must already hold CALL_PHONE + READ_PHONE_STATE. */
    @SuppressLint("MissingPermission")
    fun placeCall(number: String) {
        val trimmed = number.trim()
        if (trimmed.isEmpty()) return
        val call = SimCall(clientRef = "sim-" + UUID.randomUUID(), number = trimmed, startedAtMs = System.currentTimeMillis(), endedAtMs = 0)
        active = call
        sawOffHook = false
        _status.value = SimDialerStatus.Dialing(trimmed)
        registerCallStateWatch()
        val intent = Intent(Intent.ACTION_CALL, Uri.fromParts("tel", trimmed, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { appContext.startActivity(intent) }
    }

    private fun onCallState(state: Int) {
        val call = active ?: return
        when (state) {
            TelephonyManager.CALL_STATE_OFFHOOK -> sawOffHook = true
            TelephonyManager.CALL_STATE_IDLE -> {
                // IDLE before we ever saw OFFHOOK is the phone settling right after we dialled; ignore it.
                if (!sawOffHook) return
                active = null
                unregisterCallStateWatch()
                handleEnded(call.copy(endedAtMs = System.currentTimeMillis()))
            }
        }
    }

    private fun handleEnded(call: SimCall) {
        _status.value = SimDialerStatus.Finding(call.number)
        scope.launch {
            // The recorder flushes the file around the end of the call; look a few times over ~45 s.
            var candidate: RecordingCandidate? = null
            repeat(9) {
                delay(5_000)
                val since = call.startedAtMs - 30_000
                candidate = CallRecordingMatcher.pick(call, finder.candidatesSince(since))
                if (candidate != null) return@repeat
            }
            val found = candidate
            if (found == null) {
                _status.value = SimDialerStatus.NoRecording(call.number)
                return@launch
            }
            _status.value = SimDialerStatus.Uploading(call.number)
            savePending(Pending(call.clientRef, call.number, call.startedAtMs, call.endedAtMs, found.path, finder.contentTypeFor(found.fileName)))
            when (val r = uploader.upload(call, found, finder.contentTypeFor(found.fileName))) {
                is SimUploadResult.Ok -> { removePending(call.clientRef); _status.value = SimDialerStatus.Uploaded(call.number) }
                is SimUploadResult.Rejected -> { removePending(call.clientRef); _status.value = SimDialerStatus.NoRecording(call.number) }
                SimUploadResult.Retry -> _status.value = SimDialerStatus.UploadPending(call.number)
            }
        }
    }

    /** Retries any recording whose upload did not go through (called on app start). */
    fun retryPending() {
        scope.launch {
            for (p in loadPending()) {
                val call = SimCall(p.clientRef, p.number, p.startedAt, p.endedAt)
                val candidate = RecordingCandidate(p.path, 0, 0, p.path.substringAfterLast('/'))
                when (uploader.upload(call, candidate, p.contentType)) {
                    is SimUploadResult.Ok, is SimUploadResult.Rejected -> removePending(p.clientRef)
                    SimUploadResult.Retry -> Unit
                }
            }
        }
    }

    private suspend fun savePending(p: Pending) = mutex.withLock {
        val list = loadPendingUnlocked().filter { it.clientRef != p.clientRef } + p
        prefs.edit().putString(KEY, json.encodeToString(list)).apply()
    }

    private suspend fun removePending(clientRef: String) = mutex.withLock {
        val list = loadPendingUnlocked().filter { it.clientRef != clientRef }
        prefs.edit().putString(KEY, json.encodeToString(list)).apply()
    }

    private suspend fun loadPending(): List<Pending> = mutex.withLock { loadPendingUnlocked() }

    private fun loadPendingUnlocked(): List<Pending> =
        runCatching { prefs.getString(KEY, null)?.let { json.decodeFromString<List<Pending>>(it) } }.getOrNull() ?: emptyList()

    @SuppressLint("MissingPermission")
    private fun registerCallStateWatch() {
        val tm = telephony ?: return
        if (ContextCompat.checkSelfPermission(appContext, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
                override fun onCallStateChanged(state: Int) = onCallState(state)
            }
            callback = cb
            runCatching { tm.registerTelephonyCallback(appContext.mainExecutor, cb) }
        } else {
            @Suppress("DEPRECATION")
            val listener = object : PhoneStateListener() {
                @Deprecated("Deprecated in Java")
                override fun onCallStateChanged(state: Int, phoneNumber: String?) = onCallState(state)
            }
            legacyListener = listener
            @Suppress("DEPRECATION")
            runCatching { tm.listen(listener, PhoneStateListener.LISTEN_CALL_STATE) }
        }
    }

    private fun unregisterCallStateWatch() {
        val tm = telephony ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            callback?.let { runCatching { tm.unregisterTelephonyCallback(it) } }
            callback = null
        } else {
            @Suppress("DEPRECATION")
            legacyListener?.let { runCatching { tm.listen(it, PhoneStateListener.LISTEN_NONE) } }
            legacyListener = null
        }
    }

    /** The dialpad calls this when the user dismisses the last result. */
    fun clearStatus() { _status.value = SimDialerStatus.Idle }

    private companion object {
        const val KEY = "pending_uploads"
    }
}
