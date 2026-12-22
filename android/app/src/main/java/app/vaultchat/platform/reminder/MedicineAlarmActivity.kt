package app.vaultchat.platform.reminder

import android.content.Intent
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
import app.vaultchat.domain.wellness.DoseStatus
import app.vaultchat.domain.wellness.DoseTime
import app.vaultchat.ui.theme.VaultChatTheme
import app.vaultchat.ui.wellness.BodyState
import app.vaultchat.ui.wellness.MedicineAlarmScreen
import app.vaultchat.ui.wellness.body3d.BodyMode
import app.vaultchat.ui.wellness.body3d.BodyScene
import app.vaultchat.ui.wellness.healed
import kotlinx.coroutines.delay

/**
 * The medicine alarm's full screen (D-37), also over the lock screen. It shows only the medicines due and three answers;
 * nothing else of the app can be reached from it. After "Taken" the body heals, then it closes.
 */
class MedicineAlarmActivity : ComponentActivity() {
    private var dose by mutableStateOf<DoseTime?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dark = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = dark, navigationBarStyle = dark)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val container = (application as VaultChatApplication).container
        val asked = with(Reminders) { intent.dose() }
        if (asked == null || container.authRepository.currentUser() == null) {
            finish()
            return
        }
        dose = asked
        container.reminders.opened(asked)
        setContent {
            val shown = dose ?: return@setContent
            val own by container.wellness.state.collectAsStateWithLifecycle()
            val ringing by container.reminders.ringing.collectAsStateWithLifecycle()
            // Kept from when it opened: once taken they are no longer due.
            val due = remember(shown) { container.wellness.state.value.own.due(shown.day, shown.minute) }
            var taken by remember(shown) { mutableStateOf(false) }
            val body = remember { BodyState(BodyMode.MEDICINE).apply { show(healed(own.own, shown.day)) } }
            LaunchedEffect(taken) {
                if (!taken) return@LaunchedEffect
                delay((BodyScene.ACTION_S * 1000).toLong())
                finish()
            }
            // Answered on the notification, or its time is over.
            LaunchedEffect(ringing, taken) { if (ringing == null && !taken) finish() }
            BackHandler { container.reminders.later(shown) }
            VaultChatTheme {
                MedicineAlarmScreen(
                    body = body,
                    minute = shown.minute,
                    medicines = due,
                    taken = taken,
                    onTaken = {
                        val before = container.wellness.state.value.own
                        val slots = before.slots(shown.day)
                        taken = true
                        body.play(if (slots.isEmpty()) 1f else (slots.count { it.status == DoseStatus.TAKEN } + due.size).toFloat() / slots.size)
                        container.reminders.answer(shown, DoseStatus.TAKEN)
                    },
                    onLater = { container.reminders.later(shown) },
                    onSkip = { container.reminders.answer(shown, DoseStatus.SKIPPED) },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        with(Reminders) { intent.dose() }?.let { dose = it }
    }
}
