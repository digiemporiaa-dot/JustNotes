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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.vaultchat.R
import app.vaultchat.domain.wellness.Medicine
import app.vaultchat.ui.theme.Spacing

/** What rings: the time, the medicines and "Taken", "In 10 minutes" or "Skip this one", over the 3D body (D-37). */
@Composable
internal fun MedicineAlarmScreen(
    body: BodyState,
    minute: Int,
    medicines: List<Medicine>,
    taken: Boolean,
    onTaken: () -> Unit,
    onLater: () -> Unit,
    onSkip: () -> Unit,
) {
    val context = LocalContext.current
    body.header = 0.2f
    body.covered = if (taken) 0.12f else 0.36f
    Box(Modifier.fillMaxSize()) {
        BodyView(body, Modifier.fillMaxSize())
        Column(
            Modifier.fillMaxSize().safeDrawingPadding().padding(Spacing.xxl),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(minuteText(context, minute), style = MaterialTheme.typography.displaySmall, color = Color.White)
            Text(
                stringResource(if (taken) R.string.medicine_well_done else R.string.medicine_reminder_title),
                style = MaterialTheme.typography.titleLarge,
                color = Color.White.copy(alpha = 0.85f),
                textAlign = TextAlign.Center,
            )
            Box(Modifier.weight(1f))
            if (!taken) {
                Column(
                    Modifier.widthIn(max = 460.dp).fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Spacing.md),
                ) {
                    Column(Modifier.heightIn(max = 120.dp).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                        medicines.forEach { m ->
                            Text(
                                if (m.dose.isBlank()) m.name else "${m.name} · ${m.dose}",
                                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = Color.White,
                                textAlign = TextAlign.Center,
                            )
                            m.by?.let {
                                Text(stringResource(R.string.given_by, it.name), style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.8f), textAlign = TextAlign.Center)
                            }
                        }
                    }
                    Button(
                        onClick = onTaken,
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF5CF0A8), contentColor = Color(0xFF052018)),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 60.dp),
                    ) { Text(stringResource(R.string.medicine_taken), style = MaterialTheme.typography.titleLarge) }
                    OutlinedButton(
                        onClick = onLater,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp),
                    ) { Text(stringResource(R.string.medicine_later)) }
                    TextButton(onClick = onSkip) { Text(stringResource(R.string.medicine_skip), color = Color.White.copy(alpha = 0.75f)) }
                }
            }
        }
    }
}
