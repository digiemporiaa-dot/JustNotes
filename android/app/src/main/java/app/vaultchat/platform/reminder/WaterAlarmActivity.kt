package app.vaultchat.platform.reminder

import android.graphics.Color as AndroidColor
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
import app.vaultchat.ui.wellness.BodyState
import app.vaultchat.ui.wellness.WaterAlarmScreen
import app.vaultchat.ui.wellness.body3d.BodyMode
import app.vaultchat.ui.wellness.body3d.BodyScene
import kotlinx.coroutines.delay
import java.time.LocalDate

/** The water reminder's full screen (owner 2026-12-23), also over the lock screen; nothing else of the app is reached from it. */
class WaterAlarmActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dark = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = dark, navigationBarStyle = dark)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val container = (application as VaultChatApplication).container
        if (container.authRepository.currentUser() == null) {
            finish()
            return
        }
        setContent {
            val ringing by container.reminders.waterRinging.collectAsStateWithLifecycle()
            var drunk by remember { mutableStateOf(false) }
            val own by container.wellness.state.collectAsStateWithLifecycle()
            val count = own.own.drinksOn(LocalDate.now())
            val goal = own.own.waterGoal.coerceAtLeast(1)
            val body = remember { BodyState(BodyMode.WATER).apply { show(count.toFloat() / goal) } }
            LaunchedEffect(drunk) {
                if (!drunk) return@LaunchedEffect
                delay((BodyScene.ACTION_S * 1000).toLong())
                finish()
            }
            // Answered on the notification, or its time is over.
            LaunchedEffect(ringing, drunk) { if (!ringing && !drunk) finish() }
            BackHandler { container.reminders.waterLater() }
            VaultChatTheme {
                WaterAlarmScreen(
                    body = body,
                    count = count,
                    goal = goal,
                    drunk = drunk,
                    onDrank = {
                        drunk = true
                        body.play((count + 1).toFloat() / goal)
                        container.reminders.drank()
                    },
                    onLater = { container.reminders.waterLater() },
                )
            }
        }
    }
}
