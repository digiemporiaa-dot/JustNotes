package app.vaultchat.ui.call

import android.app.KeyguardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.delay

/**
 * A ringing call brings the app up over the lock screen, and until the call screen is there (the call is first read from the
 * server) whatever was open would be seen and could be tapped on a locked phone: the notes, finance, medicines. While
 * [waking] and the phone is locked this covers it; on an unlocked phone it shows nothing.
 */
@Composable
internal fun LockedPhoneCover(waking: Boolean) {
    val context = LocalContext.current
    val keyguard = remember { context.getSystemService(KeyguardManager::class.java) }
    // Read at once, so that not even the first picture shows what is under it.
    var locked by remember(waking) { mutableStateOf(waking && keyguard?.isKeyguardLocked == true) }
    LaunchedEffect(waking) {
        while (waking) {
            locked = keyguard?.isKeyguardLocked == true
            delay(250)
        }
    }
    if (!locked) return
    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).pointerInput(Unit) {
            awaitPointerEventScope { while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() } }
        },
    )
}
