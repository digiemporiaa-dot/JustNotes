package app.vaultchat.platform.clock

import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vaultchat.VaultChatApplication
import app.vaultchat.ui.theme.VaultChatTheme
import app.vaultchat.ui.wellness.ClockAlarmScreen
import kotlinx.coroutines.delay

/**
 * The ringing clock alarm's full screen (D-38), also over the lock screen: the sunrise valley and the wake-up task. Nothing
 * else of the app can be reached from it, and Back does not leave it.
 */
class ClockAlarmActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val clear = SystemBarStyle.dark(Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = clear, navigationBarStyle = clear)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val clock = (application as VaultChatApplication).container.clock
        val first = clock.ringing.value
        if (first == null) {
            finish()
            return
        }
        setContent {
            val ringing by clock.ringing.collectAsStateWithLifecycle()
            // What it opened with stays while the sun is up after the task.
            var shown by remember { mutableStateOf(first) }
            var awake by remember { mutableStateOf(false) }
            LaunchedEffect(ringing, awake) {
                val r = ringing
                if (r != null && !awake) shown = r
                if (r == null && !awake) finish()
            }
            LaunchedEffect(awake) {
                if (!awake) return@LaunchedEffect
                delay(MORNING_MS)
                finish()
            }
            BackHandler(enabled = !awake) { }
            VaultChatTheme {
                ClockAlarmScreen(
                    ringing = shown,
                    awake = awake,
                    onBusy = ClockAlarmService::busy,
                    onAwake = {
                        awake = true
                        clock.awake()
                    },
                    onSnooze = { clock.snooze() },
                    onClose = { finish() },
                )
            }
        }
    }

    private companion object {
        /** How long the full morning is shown before it closes by itself. */
        const val MORNING_MS = 9_000L
    }
}
