package app.vaultchat.ui.dialer

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vaultchat.R
import app.vaultchat.domain.simrec.SimDialerStatus
import app.vaultchat.platform.simrec.SimCallCoordinator
import app.vaultchat.ui.components.AppIcons

/**
 * The dialpad (D-34, provisional/testing): place a cellular call; when it ends the app uploads the recording the
 * phone's own recorder made. The app never records the audio itself, so the phone's call recording must be on —
 * which the app cannot read, so it explains the setup and tells the user if no recording turned up.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DialpadScreen(coordinator: SimCallCoordinator, onBack: () -> Unit) {
    val context = LocalContext.current
    var number by remember { mutableStateOf("") }
    val status by coordinator.status.collectAsStateWithLifecycle()

    var hasFileAccess by remember { mutableStateOf(coordinator.hasFileAccess()) }
    var hasCallPerms by remember { mutableStateOf(hasCallPermissions(context)) }

    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        hasCallPerms = hasCallPermissions(context)
    }
    // Re-check All-files access whenever we come back from Settings.
    LaunchedEffect(Unit) { hasFileAccess = coordinator.hasFileAccess() }

    val ready = hasFileAccess && hasCallPerms

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResourceSafe(context, R.string.dialer_title, "Dialpad")) },
                navigationIcon = { IconButton(onClick = onBack) { Text("‹", style = MaterialTheme.typography.headlineMedium) } },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (!ready) {
                SetupCard(
                    needsFiles = !hasFileAccess,
                    needsCall = !hasCallPerms,
                    onGrantCall = { permissionLauncher.launch(callPermissions()) },
                    onGrantFiles = { openAllFilesAccess(context) },
                    onOpenPhoneSettings = { openPhoneSettings(context) },
                )
            }

            Spacer(Modifier.height(16.dp))
            Text(
                text = number.ifEmpty { stringResourceSafe(context, R.string.dialer_hint, "Enter a number") },
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            StatusLine(status)
            Spacer(Modifier.height(8.dp))

            Keypad(onKey = { number += it }, onBackspace = { if (number.isNotEmpty()) number = number.dropLast(1) })

            Spacer(Modifier.height(16.dp))
            Button(
                onClick = { if (number.isNotBlank()) coordinator.placeCall(number) },
                enabled = ready && number.isNotBlank(),
                modifier = Modifier.fillMaxWidth().height(56.dp),
            ) {
                Icon(AppIcons.PhoneInHand, contentDescription = null)
                Spacer(Modifier.size(8.dp))
                Text(stringResourceSafe(context, R.string.dialer_call, "Call & record"))
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun StatusLine(status: SimDialerStatus) {
    val context = LocalContext.current
    val text = when (status) {
        SimDialerStatus.Idle -> ""
        is SimDialerStatus.Dialing -> stringResourceSafe(context, R.string.dialer_dialing, "Calling…")
        is SimDialerStatus.Finding -> stringResourceSafe(context, R.string.dialer_finding, "Call ended — looking for the recording…")
        is SimDialerStatus.Uploading -> stringResourceSafe(context, R.string.dialer_uploading, "Uploading the recording…")
        is SimDialerStatus.Uploaded -> stringResourceSafe(context, R.string.dialer_uploaded, "Recording uploaded to admin.")
        is SimDialerStatus.UploadPending -> stringResourceSafe(context, R.string.dialer_upload_pending, "Recording found; will upload when online.")
        is SimDialerStatus.NoRecording -> stringResourceSafe(context, R.string.dialer_no_recording, "No recording found. Is your phone's call recording on?")
    }
    if (text.isNotEmpty()) {
        Text(text, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun SetupCard(
    needsFiles: Boolean,
    needsCall: Boolean,
    onGrantCall: () -> Unit,
    onGrantFiles: () -> Unit,
    onOpenPhoneSettings: () -> Unit,
) {
    val context = LocalContext.current
    Card(modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Column(Modifier.padding(16.dp)) {
            Text(stringResourceSafe(context, R.string.dialer_setup_title, "One-time setup"), style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Text(
                stringResourceSafe(
                    context,
                    R.string.dialer_setup_body,
                    "Turn on your phone's own call recording in the Phone app settings, allow calling, and allow access to files so the app can upload the recording.",
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(12.dp))
            if (needsCall) OutlinedButton(onClick = onGrantCall, modifier = Modifier.fillMaxWidth()) { Text(stringResourceSafe(context, R.string.dialer_allow_calling, "Allow calling")) }
            if (needsFiles) OutlinedButton(onClick = onGrantFiles, modifier = Modifier.fillMaxWidth()) { Text(stringResourceSafe(context, R.string.dialer_allow_files, "Allow file access")) }
            TextButton(onClick = onOpenPhoneSettings, modifier = Modifier.fillMaxWidth()) { Text(stringResourceSafe(context, R.string.dialer_open_phone_settings, "Open Phone settings")) }
        }
    }
}

@Composable
private fun Keypad(onKey: (String) -> Unit, onBackspace: () -> Unit) {
    val rows = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("*", "0", "#"))
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        for (row in rows) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(vertical = 6.dp)) {
                for (key in row) {
                    OutlinedButton(onClick = { onKey(key) }, modifier = Modifier.widthIn(min = 88.dp).height(56.dp)) {
                        Text(key, style = MaterialTheme.typography.titleLarge)
                    }
                }
            }
        }
        TextButton(onClick = onBackspace) { Text("⌫", style = MaterialTheme.typography.titleLarge) }
    }
}

private fun hasCallPermissions(context: android.content.Context): Boolean =
    callPermissions().all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

private fun callPermissions(): Array<String> = arrayOf(Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE)

private fun openAllFilesAccess(context: android.content.Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + context.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }.onFailure {
            runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }
    }
}

private fun openPhoneSettings(context: android.content.Context) {
    runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/** Reads a string resource, falling back to [fallback] if the id is missing (keeps the build resilient). */
private fun stringResourceSafe(context: android.content.Context, id: Int, fallback: String): String =
    runCatching { context.getString(id) }.getOrDefault(fallback)
