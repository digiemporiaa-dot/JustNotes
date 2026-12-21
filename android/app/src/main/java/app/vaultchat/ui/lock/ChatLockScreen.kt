package app.vaultchat.ui.lock

import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import app.vaultchat.R
import app.vaultchat.domain.lock.ChatLockSession
import app.vaultchat.domain.lock.PasscodeCheck
import app.vaultchat.domain.lock.PasscodeLock
import app.vaultchat.ui.components.AppIcons
import app.vaultchat.ui.components.PrimaryButton
import app.vaultchat.ui.theme.screenBackground
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * The chats lock (D-36, owner 2026-12-21: "chats open krte hue biometric or passcode lgao"), shown instead of any chat
 * screen while the chats are locked. On a phone without a screen lock the chats stay shut; otherwise the user first
 * chooses a passcode of 4 to 6 digits, then opens the chats with the fingerprint or face (where the phone has one) or
 * that passcode. Back returns to the notes. A forgotten passcode: sign out and in again ([onForgot]).
 */
@Composable
fun ChatLockScreen(
    userId: String,
    passcode: PasscodeLock,
    session: ChatLockSession,
    onBack: () -> Unit,
    onForgot: () -> Unit,
) {
    val context = LocalContext.current
    BackHandler(onBack = onBack)
    // Checked again each time the app comes back (from the phone's settings, for one).
    var deviceSecure by remember { mutableStateOf(isDeviceSecure(context)) }
    var hasPasscode by remember(userId) { mutableStateOf(passcode.isSet(userId)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { deviceSecure = isDeviceSecure(context) }
    val scope = rememberCoroutineScope()
    var setupFailed by remember { mutableStateOf(false) }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize().screenBackground().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 420.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                when {
                    !deviceSecure -> NoScreenLock(session, onBack)
                    !hasPasscode -> ChoosePasscode(failed = setupFailed) { code ->
                        setupFailed = false
                        scope.launch {
                            val saved = withContext(Dispatchers.Default) { runCatching { passcode.set(userId, code) }.isSuccess }
                            if (saved) {
                                hasPasscode = true
                                session.unlock()
                            } else {
                                setupFailed = true
                            }
                        }
                    }
                    else -> Unlock(userId, passcode, session, onBack, onForgot)
                }
            }
        }
    }
}

@Composable
private fun Header(title: String, body: String?) {
    Spacer(Modifier.height(24.dp))
    Box(
        Modifier.size(64.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Filled.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(30.dp))
    }
    Spacer(Modifier.height(16.dp))
    Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() })
    if (body != null) {
        Spacer(Modifier.height(8.dp))
        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

@Composable
private fun NoScreenLock(session: ChatLockSession, onBack: () -> Unit) {
    val context = LocalContext.current
    Header(stringResource(R.string.chat_lock_no_screen_lock_title), stringResource(R.string.chat_lock_no_screen_lock_body))
    Spacer(Modifier.height(24.dp))
    PrimaryButton(stringResource(R.string.chat_lock_open_settings), onClick = {
        session.expectReturn()
        try {
            context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    })
    TextButton(onClick = onBack) { Text(stringResource(R.string.chat_lock_back)) }
}

@Composable
private fun ChoosePasscode(failed: Boolean, onChosen: (String) -> Unit) {
    var first by remember { mutableStateOf<String?>(null) }
    var code by remember { mutableStateOf("") }
    var mismatch by remember { mutableStateOf(false) }
    val confirming = first != null
    Header(
        stringResource(if (confirming) R.string.chat_lock_setup_again else R.string.chat_lock_setup_title),
        if (confirming) null else stringResource(R.string.chat_lock_setup_body),
    )
    Spacer(Modifier.height(20.dp))
    Dots(filled = code.length, total = first?.length ?: code.length.coerceAtLeast(PasscodeLock.MIN_LENGTH))
    Message(
        when {
            mismatch -> stringResource(R.string.chat_lock_setup_mismatch)
            failed -> stringResource(R.string.chat_lock_failed)
            else -> null
        },
    )
    fun submit(value: String) {
        val chosen = first
        when {
            chosen == null -> {
                first = value
                code = ""
                mismatch = false
            }
            chosen == value -> onChosen(value)
            else -> {
                first = null
                code = ""
                mismatch = true
            }
        }
    }
    Keypad(
        enabled = true,
        onDigit = { d ->
            if (code.length < PasscodeLock.MAX_LENGTH) {
                code += d
                mismatch = false
                // While confirming, it completes at the first one's length.
                if (confirming && code.length == first?.length) submit(code)
            }
        },
        onDelete = { code = code.dropLast(1) },
    )
    if (!confirming) {
        Spacer(Modifier.height(12.dp))
        PrimaryButton(stringResource(R.string.chat_lock_next), onClick = { submit(code) }, enabled = PasscodeLock.valid(code))
    }
}

@Composable
private fun Unlock(userId: String, passcode: PasscodeLock, session: ChatLockSession, onBack: () -> Unit, onForgot: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val length = passcode.lengthFor(userId) ?: PasscodeLock.MIN_LENGTH
    var code by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var waitUntil by remember { mutableLongStateOf(passcode.waitUntil(userId)) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var triesLeft by remember { mutableIntStateOf(-1) }
    var failed by remember { mutableStateOf(false) }
    var askForgot by remember { mutableStateOf(false) }
    val waiting = now < waitUntil
    LaunchedEffect(waitUntil) {
        while (System.currentTimeMillis() < waitUntil) {
            now = System.currentTimeMillis()
            delay(250)
        }
        now = System.currentTimeMillis()
    }

    val activity = remember(context) { context.findFragmentActivity() }
    val canUseBiometric = remember(activity) {
        activity != null && BiometricManager.from(context).canAuthenticate(BIOMETRIC_WEAK) == BiometricManager.BIOMETRIC_SUCCESS
    }
    val promptTitle = stringResource(R.string.chat_lock_prompt_title)
    val usePasscode = stringResource(R.string.chat_lock_prompt_use_passcode)
    fun askBiometric() {
        val host = activity ?: return
        val prompt = BiometricPrompt(
            host,
            ContextCompat.getMainExecutor(context),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    passcode.forgive(userId)
                    session.unlock()
                }
            },
        )
        prompt.authenticate(
            BiometricPrompt.PromptInfo.Builder()
                .setTitle(promptTitle)
                .setNegativeButtonText(usePasscode)
                .setAllowedAuthenticators(BIOMETRIC_WEAK)
                .setConfirmationRequired(false)
                .build(),
        )
    }
    // The fingerprint or face is asked for at once (once the screen is in front); the keypad stays for the passcode.
    var asked by remember { mutableStateOf(false) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        if (canUseBiometric && !asked) {
            asked = true
            askBiometric()
        }
    }

    fun check(value: String) {
        checking = true
        scope.launch {
            val result = withContext(Dispatchers.Default) { passcode.check(userId, value) }
            checking = false
            code = ""
            failed = false
            triesLeft = -1
            now = System.currentTimeMillis()
            when (result) {
                PasscodeCheck.Ok -> session.unlock()
                is PasscodeCheck.Wrong -> {
                    triesLeft = result.triesLeft
                    waitUntil = result.waitUntilMs
                }
                is PasscodeCheck.Waiting -> waitUntil = result.untilMs
                PasscodeCheck.Failed -> failed = true
                // Cleared meanwhile (signed out elsewhere): nothing to open with.
                PasscodeCheck.NotSet -> onBack()
            }
        }
    }

    Header(stringResource(R.string.chat_lock_title), stringResource(R.string.chat_lock_enter))
    Spacer(Modifier.height(20.dp))
    Dots(filled = code.length, total = length)
    val message = when {
        waiting -> stringResource(R.string.chat_lock_wait, formatWait(waitUntil - now))
        failed -> stringResource(R.string.chat_lock_failed)
        triesLeft > 0 -> pluralStringResource(R.plurals.chat_lock_tries_left, triesLeft, triesLeft)
        triesLeft == 0 -> stringResource(R.string.chat_lock_wrong)
        else -> null
    }
    Message(message)
    Keypad(
        enabled = !waiting && !checking,
        onDigit = { d ->
            if (code.length < length) {
                code += d
                if (code.length == length) check(code)
            }
        },
        onDelete = { code = code.dropLast(1) },
        onBiometric = if (canUseBiometric) ({ askBiometric() }) else null,
    )
    Spacer(Modifier.height(8.dp))
    TextButton(onClick = { askForgot = true }) { Text(stringResource(R.string.chat_lock_forgot)) }
    TextButton(onClick = onBack) { Text(stringResource(R.string.chat_lock_back)) }

    if (askForgot) {
        AlertDialog(
            onDismissRequest = { askForgot = false },
            title = { Text(stringResource(R.string.chat_lock_forgot_title)) },
            text = { Text(stringResource(R.string.chat_lock_forgot_body)) },
            confirmButton = {
                TextButton(onClick = {
                    askForgot = false
                    onForgot()
                }) { Text(stringResource(R.string.chat_lock_forgot_confirm)) }
            },
            dismissButton = { TextButton(onClick = { askForgot = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/** The passcode's digits as dots: [filled] of [total]. */
@Composable
private fun Dots(filled: Int, total: Int) {
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.semantics(mergeDescendants = true) {}) {
        repeat(total.coerceAtLeast(filled)) { i ->
            val on = i < filled
            Box(
                Modifier.size(14.dp).clip(CircleShape)
                    .background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface)
                    .border(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = if (on) 1f else 0.45f), CircleShape),
            )
        }
    }
}

@Composable
private fun Message(text: String?) {
    Box(Modifier.height(44.dp).fillMaxWidth(), contentAlignment = Alignment.Center) {
        if (text != null) Text(text, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
    }
}

/** A phone-style number pad; the bottom row has the fingerprint (if any), 0 and delete. */
@Composable
private fun Keypad(enabled: Boolean, onDigit: (Char) -> Unit, onDelete: () -> Unit, onBiometric: (() -> Unit)? = null) {
    val deleteLabel = stringResource(R.string.chat_lock_delete)
    val biometricLabel = stringResource(R.string.chat_lock_use_biometric)
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        for (row in listOf("123", "456", "789")) {
            Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                for (d in row) Key(d.toString(), enabled, description = null) { onDigit(d) }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            if (onBiometric != null) Key("", true, biometricLabel, icon = AppIcons.Fingerprint) { onBiometric() } else Spacer(Modifier.size(KEY))
            Key("0", enabled, description = null) { onDigit('0') }
            Key("", enabled, deleteLabel, icon = AppIcons.Backspace) { onDelete() }
        }
    }
}

private val KEY = 72.dp

@Composable
private fun Key(label: String, enabled: Boolean, description: String?, icon: ImageVector? = null, onClick: () -> Unit) {
    Box(
        Modifier.size(KEY).clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary.copy(alpha = if (enabled) 0.08f else 0.03f))
            .clickable(enabled = enabled, onClick = onClick)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        val tint = MaterialTheme.colorScheme.onSurface.copy(alpha = if (enabled) 1f else 0.35f)
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(28.dp))
        } else {
            Text(label, fontSize = 28.sp, fontWeight = FontWeight.Medium, color = tint)
        }
    }
}

private fun formatWait(ms: Long): String {
    val s = ((ms + 999) / 1000).coerceAtLeast(0)
    return String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
}

private fun isDeviceSecure(context: Context): Boolean =
    context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

private tailrec fun Context.findFragmentActivity(): FragmentActivity? = when (this) {
    is FragmentActivity -> this
    is ContextWrapper -> baseContext.findFragmentActivity()
    else -> null
}
