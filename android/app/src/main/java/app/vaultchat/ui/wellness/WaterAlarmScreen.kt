package app.vaultchat.ui.wellness

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.vaultchat.R
import app.vaultchat.ui.theme.Spacing

/** While "it's water time" is said: the day's glasses, "I drank a glass" or "In 10 minutes", over the 3D body. */
@Composable
internal fun WaterAlarmScreen(body: BodyState, count: Int, goal: Int, drunk: Boolean, onDrank: () -> Unit, onLater: () -> Unit) {
    body.header = 0.2f
    body.covered = if (drunk) 0.12f else 0.28f
    Box(Modifier.fillMaxSize()) {
        BodyView(body, Modifier.fillMaxSize())
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(Spacing.xxl), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(stringResource(if (drunk) R.string.water_well_done else R.string.water_reminder_title), style = MaterialTheme.typography.headlineMedium, color = Color.White, textAlign = TextAlign.Center)
            Text(stringResource(R.string.water_count, count, goal), style = MaterialTheme.typography.titleMedium, color = Color.White.copy(alpha = 0.85f), textAlign = TextAlign.Center)
            Box(Modifier.weight(1f))
            if (!drunk) {
                Column(Modifier.widthIn(max = 460.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.md)) {
                    Button(
                        onClick = onDrank,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF7CD0FF), contentColor = Color(0xFF04213A)),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp),
                    ) { Text(stringResource(R.string.water_drank), style = MaterialTheme.typography.titleLarge) }
                    OutlinedButton(
                        onClick = onLater,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp),
                    ) { Text(stringResource(R.string.medicine_later)) }
                }
            }
        }
    }
}
