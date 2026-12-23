package app.vaultchat.ui.wellness

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vaultchat.R
import app.vaultchat.data.wellness.PersonWellnessDto
import app.vaultchat.data.wellness.WellnessRepository
import app.vaultchat.domain.wellness.GivenWater
import app.vaultchat.domain.wellness.ReminderTimes
import app.vaultchat.domain.wellness.WaterPlan
import app.vaultchat.ui.components.InitialsAvatar
import app.vaultchat.ui.components.PrimaryButton
import app.vaultchat.ui.theme.Spacing
import app.vaultchat.ui.wellness.body3d.BodyMode
import kotlinx.coroutines.launch

/** The water module (D-37): the 3D body fills with every glass; the day's count, the reminders and the connected people's day. */
@Composable
fun WaterScreen(repository: WellnessRepository, onBack: () -> Unit) {
    val state by repository.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val now = rememberNow()
    val plan = state.own.plan
    val drinks = state.own.drinksOn(now.toLocalDate())
    val goal = state.own.waterGoal
    fun share(count: Int) = count.toFloat() / goal
    val body = remember { BodyState(BodyMode.WATER).apply { show(share(drinks)) } }
    LaunchedEffect(drinks, goal) { body.show(share(drinks)) }
    LifecycleResumeEffect(Unit) {
        scope.launch { repository.sync() }
        onPauseOrDispose { }
    }
    var editing by remember { mutableStateOf(false) }
    /** Whose reminders are being set by the user (D-40): a username. */
    var giving by remember { mutableStateOf<String?>(null) }

    BodyStage(body, stringResource(R.string.water_title), onBack) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text("$drinks", style = MaterialTheme.typography.displaySmall, color = WaterBlue)
            Spacer(Modifier.width(Spacing.sm))
            Text(
                stringResource(R.string.water_of_glasses, goal),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f).padding(bottom = 5.dp),
            )
            if (drinks > 0) TextButton(onClick = { repository.undoDrink() }) { Text(stringResource(R.string.water_undo)) }
        }
        Button(
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                body.play(share(drinks + 1))
                repository.drink()
            },
            colors = ButtonDefaults.buttonColors(containerColor = WaterBlue),
            modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp),
        ) {
            Icon(painterResource(R.drawable.ic_water), contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(Spacing.sm))
            Text(stringResource(R.string.water_drink))
        }
        if (state.own.waterPlans.isNotEmpty()) ReminderPermissions(fullScreen = true)
        val next = ReminderTimes.nextWater(state.own.copy(givenWater = emptyList()), now)
        Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceContainer, onClick = { editing = true }) {
            Row(Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.md), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.wellness_reminders), style = MaterialTheme.typography.titleMedium)
                    Text(
                        when {
                            !plan.enabled -> stringResource(R.string.water_reminders_off)
                            next == null -> stringResource(R.string.water_goal_reached)
                            next.toLocalDate() == now.toLocalDate() -> stringResource(R.string.water_next, minuteText(context, next.hour * 60 + next.minute))
                            else -> stringResource(R.string.water_next_tomorrow, minuteText(context, next.hour * 60 + next.minute))
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = plan.enabled, onCheckedChange = { repository.setPlan(plan.copy(enabled = it)) })
            }
        }
        state.own.givenWater.forEach { g -> GivenWaterRow(g) { repository.refuseWaterFrom(g.by.username) } }
        if (state.canGive && state.people.isNotEmpty()) {
            TextButton(onClick = { giving = state.people.first().username }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.given_water_add)) }
        }
        val people = state.people.filter { it.water.enabled || it.water.drinks.isNotEmpty() || !it.givenWater.isNullOrEmpty() }
        if (people.isNotEmpty()) {
            SectionTitle(stringResource(R.string.wellness_people))
            people.forEach { p -> WaterPerson(p) { giving = p.username } }
        }
        Text(stringResource(R.string.water_shared), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (editing) {
        WaterPlanSheet(plan, onSave = {
            repository.setPlan(it)
            editing = false
        }, onDismiss = { editing = false })
    }
    giving?.let { username ->
        val set = state.people.firstOrNull { it.username == username }?.givenWater?.firstOrNull()?.toGiven()?.plan
        var busy by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        fun send(what: suspend () -> Boolean) {
            busy = true
            failed = false
            scope.launch {
                failed = !what()
                busy = false
                if (!failed) giving = null
            }
        }
        WaterPlanSheet(
            set ?: WaterPlan(),
            onSave = { send { repository.setWaterFor(username, it) } },
            onDismiss = { giving = null },
            busy = busy,
            onRemove = if (set == null) null else ({ send { repository.removeWaterFor(username) } }),
        ) {
            ForWhom(state.people, username, me = false) {
                if (!busy && it != null) {
                    giving = it
                    failed = false
                }
            }
            if (failed) NotGiven()
        }
    }
}

@Composable
private fun planLine(p: WaterPlan): String {
    val context = LocalContext.current
    return stringResource(R.string.given_water_line, p.goal, minuteText(context, p.startMinute), minuteText(context, p.endMinute), intervalText(p.intervalMinutes))
}

/** Water reminders someone set for the user: seen by the two of them, removed by either. */
@Composable
private fun GivenWaterRow(given: GivenWater, onRemove: () -> Unit) {
    Surface(shape = RoundedCornerShape(18.dp), color = WaterBlue.copy(alpha = 0.10f)) {
        Row(Modifier.padding(start = Spacing.lg, top = Spacing.sm, bottom = Spacing.sm, end = Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.given_by, given.by.name), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(planLine(given.plan), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = onRemove) { Text(stringResource(R.string.given_remove)) }
        }
    }
}

@Composable
private fun WaterPerson(p: PersonWellnessDto, onGiven: () -> Unit) {
    val goal = p.toOwn("").waterGoal
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        InitialsAvatar(p.name, size = 38.dp, avatar = p.avatar)
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f)) {
            Row {
                Text(p.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(stringResource(R.string.water_short, p.water.drinks.size, goal), style = MaterialTheme.typography.bodyMedium, color = WaterBlue)
            }
            Spacer(Modifier.size(Spacing.xs))
            LinearProgressIndicator(
                progress = { (p.water.drinks.size.toFloat() / goal).coerceIn(0f, 1f) },
                color = WaterBlue,
                trackColor = WaterBlue.copy(alpha = 0.15f),
                modifier = Modifier.fillMaxWidth(),
            )
            p.givenWater?.firstOrNull()?.let {
                Text(
                    stringResource(R.string.given_yours, planLine(it.toGiven().plan)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClickLabel = stringResource(R.string.given_change), onClick = onGiven).padding(vertical = Spacing.xs),
                )
            }
        }
    }
}

private val INTERVALS = listOf(30, 60, 90, 120, 180, 240)

@Composable
private fun intervalText(m: Int): String = when {
    m < 60 -> stringResource(R.string.every_minutes, m)
    m % 60 == 0 -> stringResource(R.string.every_hours, (m / 60).toString())
    else -> stringResource(R.string.every_hours, "${m / 60}.5")
}

/** The goal, the hours and how often; [top] says for whom, when it is not for the user. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun WaterPlanSheet(
    plan: WaterPlan,
    onSave: (WaterPlan) -> Unit,
    onDismiss: () -> Unit,
    busy: Boolean = false,
    onRemove: (() -> Unit)? = null,
    top: @Composable () -> Unit = {},
) {
    var edited by remember(plan) { mutableStateOf(plan) }
    var picking by remember { mutableStateOf<Boolean?>(null) }
    val context = LocalContext.current
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = Spacing.xl).padding(bottom = Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.lg),
        ) {
            Text(stringResource(R.string.water_plan_title), style = MaterialTheme.typography.headlineSmall)
            top()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.water_plan_goal), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Stepper(edited.goal, 1..WaterPlan.MAX_GOAL) { edited = edited.copy(goal = it) }
            }
            TimeRow(stringResource(R.string.water_plan_from), minuteText(context, edited.startMinute)) { picking = true }
            TimeRow(stringResource(R.string.water_plan_to), minuteText(context, edited.endMinute)) { picking = false }
            Text(stringResource(R.string.water_plan_every), style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                INTERVALS.forEach { m ->
                    FilterChip(selected = edited.intervalMinutes == m, onClick = { edited = edited.copy(intervalMinutes = m) }, label = { Text(intervalText(m)) })
                }
            }
            val valid = edited.startMinute < edited.endMinute
            Text(stringResource(R.string.water_spoken), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!valid) Text(stringResource(R.string.water_plan_order), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            PrimaryButton(stringResource(R.string.wellness_save), onClick = { onSave(edited.copy(enabled = true)) }, enabled = valid, loading = busy)
            if (onRemove != null) {
                TextButton(onClick = onRemove, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.given_water_stop), color = MaterialTheme.colorScheme.error) }
            }
        }
    }
    picking?.let { start ->
        TimeDialog(if (start) edited.startMinute else edited.endMinute, onPicked = {
            edited = if (start) edited.copy(startMinute = it) else edited.copy(endMinute = it)
            picking = null
        }, onDismiss = { picking = null })
    }
}

@Composable
private fun TimeRow(label: String, time: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = Spacing.xs), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.primaryContainer) {
            Text(time, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp))
        }
    }
}

@Composable
private fun Stepper(value: Int, range: IntRange, onChange: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedButton(onClick = { onChange(value - 1) }, enabled = value > range.first, shape = CircleShape) { Text("−") }
        Text("$value", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = Spacing.lg))
        OutlinedButton(onClick = { onChange(value + 1) }, enabled = value < range.last, shape = CircleShape) { Text("+") }
    }
}
