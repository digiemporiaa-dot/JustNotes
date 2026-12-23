package app.vaultchat.ui.wellness

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vaultchat.R
import app.vaultchat.data.wellness.PersonWellnessDto
import app.vaultchat.data.wellness.WellnessRepository
import app.vaultchat.domain.wellness.DoseSlot
import app.vaultchat.domain.wellness.DoseStatus
import app.vaultchat.domain.wellness.Giver
import app.vaultchat.domain.wellness.Medicine
import app.vaultchat.domain.wellness.OwnWellness
import app.vaultchat.ui.components.InitialsAvatar
import app.vaultchat.ui.components.PrimaryButton
import app.vaultchat.ui.components.VaultIconButton
import app.vaultchat.ui.theme.Spacing
import app.vaultchat.ui.wellness.body3d.BodyMode
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.util.UUID

/** The day's taken share; a day without doses counts as healthy. */
internal fun healed(own: OwnWellness, day: LocalDate): Float {
    val slots = own.slots(day)
    return if (slots.isEmpty()) 1f else slots.count { it.status == DoseStatus.TAKEN }.toFloat() / slots.size
}

/** The medicine module (D-37): the 3D body heals with every dose; the day's doses, and what the connected people took. */
@Composable
fun MedicineScreen(repository: WellnessRepository, onBack: () -> Unit) {
    val state by repository.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val now = rememberNow()
    val today = now.toLocalDate()
    val minuteNow = now.hour * 60 + now.minute
    val slots = state.own.slots(today)
    val share = healed(state.own, today)
    val body = remember { BodyState(BodyMode.MEDICINE).apply { show(share) } }
    LaunchedEffect(share) { body.show(share) }
    LifecycleResumeEffect(Unit) {
        scope.launch { repository.sync() }
        onPauseOrDispose { }
    }
    var editing by remember { mutableStateOf<Medicine?>(null) }
    /** For a medicine the user set for someone else (D-40): their username. */
    var person by remember { mutableStateOf<String?>(null) }

    fun edit(m: Medicine, of: String? = null) {
        person = of
        editing = m
    }

    fun toggle(slot: DoseSlot) {
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        val take = slot.status != DoseStatus.TAKEN
        if (take) body.play((slots.count { it.status == DoseStatus.TAKEN } + 1f) / slots.size)
        repository.setDoses(listOf(slot.medicine.id), today, slot.minute, if (take) DoseStatus.TAKEN else null)
    }

    BodyStage(
        body,
        stringResource(R.string.medicine_title),
        onBack,
        actions = { VaultIconButton(Icons.Filled.Add, stringResource(R.string.medicine_add), { edit(NEW) }, tint = Color.White) },
    ) {
        if (slots.isEmpty()) {
            Text(stringResource(R.string.medicine_empty_title), style = MaterialTheme.typography.titleLarge)
            Text(stringResource(R.string.medicine_empty_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            PrimaryButton(stringResource(R.string.medicine_add), onClick = { edit(NEW) })
        } else {
            val taken = slots.count { it.status == DoseStatus.TAKEN }
            Text(
                if (taken == slots.size) stringResource(R.string.medicine_all_taken) else stringResource(R.string.medicine_taken_count, taken, slots.size),
                style = MaterialTheme.typography.titleLarge,
                color = HealGreen,
            )
            ReminderPermissions(fullScreen = true)
            slots.forEach { slot -> DoseRow(slot, late = slot.minute <= minuteNow, onToggle = { toggle(slot) }, onEdit = { edit(slot.medicine) }) }
        }
        val people = state.people.filter { it.medicines.isNotEmpty() }
        if (people.isNotEmpty()) {
            SectionTitle(stringResource(R.string.wellness_people))
            people.forEach { p -> MedicinePerson(p, minuteNow) { edit(it, p.username) } }
        }
        Text(stringResource(R.string.medicine_shared), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    editing?.let { m ->
        val whose = person
        val by = m.by
        if (whose == null && by != null) {
            // Set by someone else: they change it, the user can only say no to it.
            GivenMedicineDialog(m, by, onRemove = {
                repository.removeMedicine(m.id)
                editing = null
            }, onDismiss = { editing = null })
            return@let
        }
        var busy by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        fun send(what: suspend () -> Boolean) {
            busy = true
            failed = false
            scope.launch {
                failed = !what()
                busy = false
                if (!failed) editing = null
            }
        }
        // One id for every try, so saving again after a lost answer does not add it twice.
        val id = remember(m, whose) { m.id.ifEmpty { UUID.randomUUID().toString() } }
        MedicineSheet(
            m,
            onSave = { name, dose, times ->
                if (whose == null) {
                    repository.saveMedicine(id, name, dose, times)
                    editing = null
                } else {
                    send { repository.saveMedicineFor(whose, id, name, dose, times) }
                }
            },
            onDelete = {
                if (whose == null) {
                    repository.removeMedicine(m.id)
                    editing = null
                } else {
                    send { repository.removeMedicineFor(whose, m.id) }
                }
            },
            onDismiss = { editing = null },
            busy = busy,
        ) {
            // Who it is for is chosen once; afterwards it stays theirs.
            val choice = if (m.id.isEmpty()) state.people else state.people.filter { it.username == whose }
            if (state.canGive && choice.isNotEmpty() && (m.id.isEmpty() || whose != null)) {
                ForWhom(choice, whose, me = m.id.isEmpty()) {
                    if (!busy) {
                        person = it
                        failed = false
                    }
                }
            }
            if (failed) NotGiven()
        }
    }
}

@Composable
private fun GivenMedicineDialog(m: Medicine, by: Giver, onRemove: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(m.name) },
        text = { Text(stringResource(R.string.given_medicine_body, by.name)) },
        confirmButton = { TextButton(onClick = onRemove) { Text(stringResource(R.string.given_remove), color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
    )
}

/** An empty form: a medicine without an id. */
private val NEW = Medicine(id = "", name = "", times = listOf(9 * 60))

@Composable
private fun statusLine(status: DoseStatus?, late: Boolean): Pair<String, Color>? = when {
    status == DoseStatus.TAKEN -> stringResource(R.string.dose_taken) to HealGreen
    status == DoseStatus.SKIPPED -> stringResource(R.string.dose_skipped) to MaterialTheme.colorScheme.onSurfaceVariant
    late -> stringResource(R.string.dose_not_yet) to MaterialTheme.colorScheme.error
    else -> null
}

@Composable
private fun DoseRow(slot: DoseSlot, late: Boolean, onToggle: () -> Unit, onEdit: () -> Unit) {
    val context = LocalContext.current
    val taken = slot.status == DoseStatus.TAKEN
    val time = minuteText(context, slot.minute)
    val label = stringResource(R.string.medicine_mark, slot.medicine.name, time)
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f).clickable(onClickLabel = stringResource(R.string.medicine_edit), onClick = onEdit).padding(vertical = Spacing.xs)) {
            Text(slot.medicine.name, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row {
                Text(
                    if (slot.medicine.dose.isBlank()) time else "$time · ${slot.medicine.dose}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                statusLine(slot.status, late)?.let { (text, color) -> Text("  $text", style = MaterialTheme.typography.bodyMedium, color = color, maxLines = 1) }
            }
            slot.medicine.by?.let { Text(stringResource(R.string.given_by, it.name), style = MaterialTheme.typography.bodySmall, color = HealGreen, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        Box(
            Modifier.size(48.dp).clip(CircleShape).toggleable(value = taken, role = Role.Checkbox, onValueChange = { onToggle() }).semantics { contentDescription = label },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.size(34.dp).clip(CircleShape).background(if (taken) HealGreen else Color.Transparent).border(2.dp, HealGreen, CircleShape),
                contentAlignment = Alignment.Center,
            ) { if (taken) Icon(Icons.Filled.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp)) }
        }
    }
}

@Composable
private fun MedicinePerson(p: PersonWellnessDto, minuteNow: Int, onEdit: (Medicine) -> Unit) {
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth()) {
        InitialsAvatar(p.name, size = 38.dp, avatar = p.avatar)
        Spacer(Modifier.width(Spacing.md))
        Column(Modifier.weight(1f)) {
            Text(p.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            p.toOwn("").let { own ->
                own.medicines.flatMap { m -> m.times.map { m to it } }.sortedBy { it.second }.forEach { (m, minute) ->
                    val status = own.doses.firstOrNull { it.medicineId == m.id && it.minute == minute }?.status
                    // In someone else's list only the user can be who set it.
                    val yours = m.by != null
                    Row(
                        if (yours) Modifier.heightIn(min = 48.dp).clickable(onClickLabel = stringResource(R.string.given_change)) { onEdit(m) } else Modifier,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            "${minuteText(context, minute)} · ${m.name}" + if (yours) " · " + stringResource(R.string.given_by_you) else "",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        statusLine(status, minute <= minuteNow)?.let { (text, color) -> Text(text, style = MaterialTheme.typography.bodyMedium, color = color) }
                    }
                }
            }
        }
    }
}

/** Adds a medicine, or changes or removes one. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun MedicineSheet(
    medicine: Medicine,
    onSave: (String, String, List<Int>) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
    busy: Boolean = false,
    top: @Composable () -> Unit = {},
) {
    var name by remember { mutableStateOf(medicine.name) }
    var dose by remember { mutableStateOf(medicine.dose) }
    var times by remember { mutableStateOf(medicine.times) }
    var picking by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val new = medicine.id.isEmpty()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).imePadding().navigationBarsPadding().padding(horizontal = Spacing.xl).padding(bottom = Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.lg),
        ) {
            Text(stringResource(if (new) R.string.medicine_add else R.string.medicine_edit), style = MaterialTheme.typography.headlineSmall)
            top()
            OutlinedTextField(
                name,
                { name = it.take(Medicine.TEXT_MAX) },
                label = { Text(stringResource(R.string.medicine_name)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                dose,
                { dose = it.take(Medicine.TEXT_MAX) },
                label = { Text(stringResource(R.string.medicine_dose)) },
                placeholder = { Text(stringResource(R.string.medicine_dose_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(stringResource(R.string.medicine_times), style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                times.sorted().forEach { t ->
                    InputChip(
                        selected = true,
                        onClick = { times = times - t },
                        label = { Text(minuteText(context, t)) },
                        trailingIcon = { Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.medicine_remove_time), modifier = Modifier.size(16.dp)) },
                    )
                }
                if (times.size < Medicine.TIMES_MAX) {
                    AssistChip(
                        onClick = { picking = true },
                        label = { Text(stringResource(R.string.medicine_add_time)) },
                        leadingIcon = { Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    )
                }
            }
            PrimaryButton(stringResource(R.string.wellness_save), onClick = { onSave(name, dose, times) }, enabled = name.isNotBlank() && times.isNotEmpty(), loading = busy)
            if (!new) {
                TextButton(onClick = { removing = true }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.medicine_delete), color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
    if (picking) {
        TimeDialog(times.maxOrNull()?.let { (it + 720) % 1440 } ?: (9 * 60), onPicked = {
            times = (times + it).distinct()
            picking = false
        }, onDismiss = { picking = false })
    }
    if (removing) {
        AlertDialog(
            onDismissRequest = { removing = false },
            title = { Text(stringResource(R.string.medicine_delete_title, medicine.name)) },
            text = { Text(stringResource(if (medicine.by == null) R.string.medicine_delete_body else R.string.given_delete_body)) },
            confirmButton = { TextButton(onClick = { removing = false; onDelete() }) { Text(stringResource(R.string.medicine_delete), color = MaterialTheme.colorScheme.error) } },
            dismissButton = { TextButton(onClick = { removing = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

/** Picks a time of day. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TimeDialog(minute: Int, onPicked: (Int) -> Unit, onDismiss: () -> Unit) {
    val picker = rememberTimePickerState(minute / 60, minute % 60, DateFormat.is24HourFormat(LocalContext.current))
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { TimePicker(picker) },
        confirmButton = { TextButton(onClick = { onPicked(picker.hour * 60 + picker.minute) }) { Text(stringResource(R.string.wellness_ok)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
