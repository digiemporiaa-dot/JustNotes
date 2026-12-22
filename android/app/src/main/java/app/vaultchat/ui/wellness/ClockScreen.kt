package app.vaultchat.ui.wellness

import android.content.Context
import android.media.AudioManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vaultchat.R
import app.vaultchat.data.wellness.PersonWellnessDto
import app.vaultchat.data.wellness.WellnessRepository
import app.vaultchat.domain.wellness.AlarmSound
import app.vaultchat.domain.wellness.ClockAlarm
import app.vaultchat.domain.wellness.ClockTimes
import app.vaultchat.domain.wellness.WakeTask
import app.vaultchat.platform.clock.ClockAlarms
import app.vaultchat.ui.components.BannerKind
import app.vaultchat.ui.components.InitialsAvatar
import app.vaultchat.ui.components.PrimaryButton
import app.vaultchat.ui.components.StatusBanner
import app.vaultchat.ui.components.VaultIconButton
import app.vaultchat.ui.theme.Spacing
import kotlinx.coroutines.launch
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDateTime
import java.time.format.TextStyle
import java.util.Locale

/** The valley's light at a time of day: night, sunrise about 6, day, sunset about 18. */
internal fun lightAt(minute: Int): Float {
    val points = listOf(0 to 0f, 270 to 0f, 345 to 0.38f, 385 to 0.62f, 480 to 1f, 960 to 1f, 1065 to 0.62f, 1110 to 0.38f, 1185 to 0f, 1440 to 0f)
    for (i in 1 until points.size) if (minute <= points[i].first) {
        val (a, x) = points[i - 1]
        val (b, y) = points[i]
        return x + (y - x) * (minute - a) / (b - a)
    }
    return 0f
}

/** The clock module (D-38): the valley in the light of this hour, the alarms, and the connected people's. */
@Composable
fun ClockScreen(repository: WellnessRepository, clock: ClockAlarms, onBack: () -> Unit) {
    val state by repository.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val now = rememberNow()
    val minute = now.hour * 60 + now.minute
    val nature = remember { NatureState(lightAt(minute)) }
    nature.day = lightAt(minute)
    var silent by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        silent = alarmVolume(context) == 0
        scope.launch { repository.sync() }
        onPauseOrDispose { }
    }
    var editing by remember { mutableStateOf<ClockAlarm?>(null) }
    val alarms = state.own.alarms.sortedBy { it.minute }
    val next = ClockTimes.next(alarms, now)?.at
    val fresh = ClockAlarm(id = "", minute = 6 * 60 + 30, days = ClockAlarm.WEEKDAYS)

    ModuleStage(
        title = stringResource(R.string.clock_title),
        onBack = onBack,
        onHeader = { nature.header = it },
        onCovered = { nature.covered = it },
        scene = { NatureView(nature, it) },
        actions = { VaultIconButton(Icons.Filled.Add, stringResource(R.string.clock_add), { editing = fresh }, tint = Color.White) },
        over = {
            Column(Modifier.fillMaxWidth().padding(top = Spacing.sm), horizontalAlignment = Alignment.CenterHorizontally) {
                val shade = Shadow(Color.Black.copy(alpha = 0.45f), blurRadius = 18f)
                Text(minuteText(context, minute), style = MaterialTheme.typography.displaySmall.copy(fontSize = 54.sp, shadow = shade), color = Color.White)
                Text(nextText(next, now), style = MaterialTheme.typography.titleMedium.copy(shadow = shade), color = Color.White)
            }
        },
    ) {
        if (alarms.isEmpty()) {
            Text(stringResource(R.string.clock_empty), style = MaterialTheme.typography.bodyLarge)
            PrimaryButton(stringResource(R.string.clock_add), onClick = { editing = fresh })
        } else {
            ReminderPermissions(fullScreen = true)
            if (silent) {
                StatusBanner(
                    kind = BannerKind.WARNING,
                    title = stringResource(R.string.clock_volume_off),
                    actionLabel = stringResource(R.string.clock_volume_fix),
                    onAction = {
                        // Android's own slider: the user decides how loud.
                        context.getSystemService(AudioManager::class.java)?.adjustStreamVolume(AudioManager.STREAM_ALARM, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                        silent = alarmVolume(context) == 0
                    },
                )
            }
            alarms.forEach { a -> AlarmRow(a, onClick = { editing = a }, onToggle = { repository.saveAlarm(a.copy(enabled = it)) }) }
        }
        val people = state.people.filter { p -> p.alarms.orEmpty().any { it.enabled } }
        if (people.isNotEmpty()) {
            SectionTitle(stringResource(R.string.wellness_people))
            people.forEach { AlarmPerson(it) }
        }
        Text(stringResource(R.string.clock_shared), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    editing?.let { a ->
        AlarmSheet(
            a,
            onSave = {
                repository.saveAlarm(it.copy(enabled = true))
                editing = null
            },
            onDelete = {
                repository.removeAlarm(a.id)
                editing = null
            },
            onTry = clock::tryOut,
            onDismiss = { editing = null },
        )
    }
}

private fun alarmVolume(context: Context): Int = context.getSystemService(AudioManager::class.java)?.getStreamVolume(AudioManager.STREAM_ALARM) ?: 1

@Composable
private fun nextText(next: LocalDateTime?, now: LocalDateTime): String {
    if (next == null) return stringResource(R.string.clock_no_next)
    val minutes = (Duration.between(now, next).seconds + 59) / 60
    return when {
        minutes < 60 -> stringResource(R.string.clock_next_minutes, minutes.toInt())
        minutes < 24 * 60 -> stringResource(R.string.clock_next_hours, (minutes / 60).toInt(), (minutes % 60).toInt())
        else -> stringResource(R.string.clock_next_days, next.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault()), minuteText(LocalContext.current, next.hour * 60 + next.minute))
    }
}

@Composable
private fun daysText(days: Int): String = when (days) {
    0 -> stringResource(R.string.clock_once)
    ClockAlarm.EVERY_DAY -> stringResource(R.string.clock_every_day)
    ClockAlarm.WEEKDAYS -> stringResource(R.string.clock_weekdays)
    ClockAlarm.WEEKENDS -> stringResource(R.string.clock_weekends)
    else -> DayOfWeek.entries.filter { days and ClockAlarm.bit(it) != 0 }.joinToString(", ") { it.getDisplayName(TextStyle.SHORT, Locale.getDefault()) }
}

@Composable
private fun AlarmRow(alarm: ClockAlarm, onClick: () -> Unit, onToggle: (Boolean) -> Unit) {
    val context = LocalContext.current
    Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainer, onClick = onClick) {
        Row(Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.md), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).alpha(if (alarm.enabled) 1f else 0.5f)) {
                Text(minuteText(context, alarm.minute), style = MaterialTheme.typography.headlineSmall)
                Text(
                    listOf(alarm.label, daysText(alarm.days)).filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Switch(checked = alarm.enabled, onCheckedChange = onToggle)
        }
    }
}

@Composable
private fun AlarmPerson(p: PersonWellnessDto) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth()) {
        InitialsAvatar(p.name, size = 38.dp, avatar = p.avatar)
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f)) {
            Text(p.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            p.alarms.orEmpty().filter { it.enabled }.forEach { a ->
                Text(
                    listOf(minuteText(context, a.minute), a.label, daysText(a.days)).filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Adds an alarm, or changes, tries out or removes one. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun AlarmSheet(alarm: ClockAlarm, onSave: (ClockAlarm) -> Unit, onDelete: () -> Unit, onTry: (ClockAlarm) -> Unit, onDismiss: () -> Unit) {
    var edited by remember { mutableStateOf(alarm) }
    var picking by remember { mutableStateOf(false) }
    val context = LocalContext.current
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).imePadding().navigationBarsPadding().padding(horizontal = Spacing.xl).padding(bottom = Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            Text(stringResource(if (alarm.id.isEmpty()) R.string.clock_add else R.string.clock_edit), style = MaterialTheme.typography.headlineSmall)
            Text(
                minuteText(context, edited.minute),
                style = MaterialTheme.typography.displaySmall.copy(fontSize = 52.sp),
                color = SunOrange,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).clickable(role = Role.Button) { picking = true }.padding(Spacing.sm),
            )
            SectionTitle(stringResource(R.string.clock_repeat) + " · " + daysText(edited.days))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                DayOfWeek.entries.forEach { d ->
                    val on = edited.ringsOn(d)
                    Box(
                        Modifier.size(42.dp).clip(CircleShape).background(if (on) SunOrange else MaterialTheme.colorScheme.surfaceContainerHigh)
                            .toggleable(value = on, role = Role.Checkbox) { edited = edited.copy(days = edited.days xor ClockAlarm.bit(d)) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            d.getDisplayName(TextStyle.NARROW, Locale.getDefault()),
                            color = if (on) Color.White else MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        )
                    }
                }
            }
            OutlinedTextField(
                edited.label,
                { edited = edited.copy(label = it.take(ClockAlarm.LABEL_MAX)) },
                label = { Text(stringResource(R.string.clock_label)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth(),
            )
            Choice(
                stringResource(R.string.clock_sound),
                listOf(AlarmSound.NATURE to stringResource(R.string.clock_sound_nature), AlarmSound.RINGTONE to stringResource(R.string.clock_sound_ringtone)),
                edited.sound,
            ) { edited = edited.copy(sound = it) }
            Choice(
                stringResource(R.string.clock_task),
                listOf(WakeTask.SHAKE to stringResource(R.string.clock_task_shake), WakeTask.SUMS to stringResource(R.string.clock_task_sums)),
                edited.task,
            ) { edited = edited.copy(task = it) }
            Choice(
                stringResource(R.string.clock_snooze_setting),
                listOf(0 to stringResource(R.string.clock_snooze_off)) + listOf(5, 10, 15).map { it to stringResource(R.string.every_minutes, it) },
                edited.snoozeMinutes,
            ) { edited = edited.copy(snoozeMinutes = it) }
            PrimaryButton(stringResource(R.string.wellness_save), onClick = { onSave(edited) })
            OutlinedButton(onClick = { onTry(edited) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.clock_try)) }
            if (alarm.id.isNotEmpty()) {
                TextButton(onClick = onDelete, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.clock_delete), color = MaterialTheme.colorScheme.error) }
            }
        }
    }
    if (picking) {
        TimeDialog(edited.minute, onPicked = {
            edited = edited.copy(minute = it)
            picking = false
        }, onDismiss = { picking = false })
    }
}

/** One of a few, as chips. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Choice(title: String, options: List<Pair<T, String>>, chosen: T, onChoose: (T) -> Unit) {
    Column {
        SectionTitle(title)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            options.forEach { (value, label) -> FilterChip(selected = value == chosen, onClick = { onChoose(value) }, label = { Text(label) }) }
        }
    }
}
