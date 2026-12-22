package app.vaultchat.ui.wellness

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vaultchat.R
import app.vaultchat.domain.wellness.ShakeCounter
import app.vaultchat.domain.wellness.WakeSum
import app.vaultchat.domain.wellness.WakeTask
import app.vaultchat.platform.clock.Ringing
import app.vaultchat.ui.components.AppIcons
import app.vaultchat.ui.theme.Spacing
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale

private val Glass = Color(0xFF0B1426)
private val SunLight = Color(0xFFFFC46B)

/**
 * The ringing clock alarm (D-38): the valley starts at night and grows lighter by itself a little; the task (shaking the
 * phone, or three sums) raises the sun, and when it is done the sun stands over the mountains and the alarm stops.
 */
@Composable
internal fun ClockAlarmScreen(ringing: Ringing, awake: Boolean, onBusy: () -> Unit, onAwake: () -> Unit, onSnooze: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val now = rememberNow()
    var progress by remember(ringing.since) { mutableFloatStateOf(0f) }
    var minutes by remember(ringing.since) { mutableFloatStateOf(0f) }
    LaunchedEffect(ringing.since) {
        while (true) {
            minutes = (System.currentTimeMillis() - ringing.since) / 60_000f
            delay(1_000)
        }
    }
    val nature = remember { NatureState(0.04f).apply { header = 0.16f } }
    nature.covered = if (awake) 0f else 0.40f
    nature.pace = if (awake) 0.55f else 1.4f
    nature.day = if (awake) 1f else 0.12f + 0.10f * minutes.coerceAtMost(1f) + 0.38f * progress
    val hasShake = remember { context.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null }
    var sums by remember(ringing.since) { mutableStateOf(ringing.alarm.task == WakeTask.SUMS || !hasShake) }
    val shade = Shadow(Color.Black.copy(alpha = 0.5f), blurRadius = 24f)

    Box(Modifier.fillMaxSize().then(if (awake) Modifier.clickable(onClick = onClose) else Modifier)) {
        NatureView(nature, Modifier.fillMaxSize())
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = Spacing.lg), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(Spacing.xl))
            Text(minuteText(context, now.hour * 60 + now.minute), style = MaterialTheme.typography.displaySmall.copy(fontSize = 68.sp, fontWeight = FontWeight.Light, shadow = shade), color = Color.White)
            Text(
                if (awake) stringResource(R.string.clock_good_morning) else ringing.alarm.label.ifBlank { stringResource(R.string.clock_good_morning) },
                style = MaterialTheme.typography.headlineSmall.copy(shadow = shade),
                color = Color.White,
                textAlign = TextAlign.Center,
            )
            if (awake) {
                val day = LocalDate.now().dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())
                Text(stringResource(R.string.clock_good_day, day), style = MaterialTheme.typography.titleMedium.copy(shadow = shade), color = Color.White)
            }
            Spacer(Modifier.weight(1f))
            AnimatedVisibility(visible = !awake, enter = fadeIn(), exit = fadeOut()) {
                Column(
                    Modifier.widthIn(max = 420.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Glass.copy(alpha = 0.62f)).padding(Spacing.xl),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Spacing.md),
                ) {
                    val advance: (Float) -> Unit = {
                        progress = it
                        onBusy()
                        if (it >= 1f) onAwake()
                    }
                    if (sums) SumTask(ringing.since, onBusy, advance) else ShakeTask(ringing.since, enabled = !awake, onProgress = advance) { sums = true }
                    if (ringing.snoozesLeft > 0 && !ringing.trial) {
                        OutlinedButton(onClick = onSnooze, colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White), modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.clock_snooze, ringing.alarm.snoozeMinutes, ringing.snoozesLeft))
                        }
                    }
                }
            }
            if (awake) {
                Button(onClick = onClose, colors = ButtonDefaults.buttonColors(containerColor = Glass.copy(alpha = 0.6f), contentColor = Color.White)) { Text(stringResource(R.string.clock_close)) }
            }
            Spacer(Modifier.height(Spacing.lg))
        }
    }
}

@Composable
private fun ShakeTask(key: Long, enabled: Boolean, onProgress: (Float) -> Unit, onSums: () -> Unit) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val counter = remember(key) { ShakeCounter() }
    var count by remember(key) { mutableIntStateOf(0) }
    val report by rememberUpdatedState(onProgress)
    DisposableEffect(key, enabled) {
        val sensors = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                if (!counter.feed(e.values[0], e.values[1], e.values[2], e.timestamp / 1_000_000)) return
                count = counter.count
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                report(counter.progress)
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        if (enabled) sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sensors.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME) }
        onDispose { sensors?.unregisterListener(listener) }
    }
    val shown by animateFloatAsState(count.toFloat() / counter.target, label = "shakes")
    Box(contentAlignment = Alignment.Center) {
        CircularProgressIndicator(progress = { shown }, color = SunLight, trackColor = Color.White.copy(alpha = 0.18f), strokeWidth = 9.dp, modifier = Modifier.size(128.dp))
        Text("$count/${counter.target}", style = MaterialTheme.typography.headlineSmall, color = Color.White)
    }
    Text(stringResource(R.string.clock_shake), style = MaterialTheme.typography.titleMedium, color = Color.White, textAlign = TextAlign.Center)
    TextButton(onClick = onSums) { Text(stringResource(R.string.clock_cannot_shake), color = SunLight) }
}

@Composable
private fun SumTask(key: Long, onBusy: () -> Unit, onProgress: (Float) -> Unit) {
    val haptics = LocalHapticFeedback.current
    var sum by remember(key) { mutableStateOf(WakeSum.make()) }
    var right by remember(key) { mutableIntStateOf(0) }
    var typed by remember(key) { mutableStateOf("") }
    var wrong by remember(key) { mutableStateOf(false) }

    fun type(d: Char) {
        onBusy()
        typed += d
        if (typed.length < sum.answer.toString().length) return
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        wrong = typed.toIntOrNull() != sum.answer
        if (!wrong) {
            right++
            onProgress(right / WakeSum.NEEDED.toFloat())
        }
        sum = WakeSum.make()
        typed = ""
    }

    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        repeat(WakeSum.NEEDED) { i -> Box(Modifier.size(12.dp).clip(CircleShape).background(if (i < right) SunLight else Color.White.copy(alpha = 0.25f))) }
    }
    Text("${sum.text} = ${typed.ifEmpty { "?" }}", style = MaterialTheme.typography.displaySmall, color = Color.White)
    Text(
        stringResource(if (wrong) R.string.clock_wrong else R.string.clock_solve),
        style = MaterialTheme.typography.bodyMedium,
        color = if (wrong) SunLight else Color.White.copy(alpha = 0.8f),
    )
    for (row in listOf("12345", "67890")) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            row.forEach { d ->
                Box(
                    Modifier.weight(1f).heightIn(min = 52.dp).clip(RoundedCornerShape(16.dp)).background(Color.White.copy(alpha = 0.14f)).clickable(role = Role.Button) { type(d) },
                    contentAlignment = Alignment.Center,
                ) { Text("$d", style = MaterialTheme.typography.titleLarge, color = Color.White) }
            }
        }
    }
    TextButton(onClick = { typed = typed.dropLast(1) }, enabled = typed.isNotEmpty()) {
        Icon(AppIcons.Backspace, contentDescription = stringResource(R.string.clock_clear_digit), tint = Color.White.copy(alpha = if (typed.isEmpty()) 0.3f else 0.9f))
    }
}
