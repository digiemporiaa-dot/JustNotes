package app.vaultchat.ui.finance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import app.vaultchat.R
import app.vaultchat.data.finance.EntryDto
import app.vaultchat.domain.finance.EntryKind
import app.vaultchat.domain.finance.Money
import app.vaultchat.ui.components.PrimaryButton
import app.vaultchat.ui.theme.Spacing
import app.vaultchat.ui.wellness.SectionTitle
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private const val NOTE_MAX = 60

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Sheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).imePadding().navigationBarsPadding().padding(horizontal = Spacing.xl).padding(bottom = Spacing.xl),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
            content = content,
        )
    }
}

/** Letters are kept out; what is left may still be too much, which the button then refuses. */
@Composable
private fun AmountField(typed: String, label: String, onType: (String) -> Unit) {
    OutlinedTextField(
        typed,
        { onType(it.filter { c -> c in '0'..'9' || c == '.' || c == ',' }.take(16)) },
        label = { Text(label) },
        prefix = { Text("₹") },
        singleLine = true,
        isError = typed.isNotEmpty() && Money.parse(typed) == null,
        textStyle = MaterialTheme.typography.headlineSmall,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        modifier = Modifier.fillMaxWidth(),
    )
}

/** Adds an entry, or changes or removes one. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EntrySheet(entry: EntryDto, isNew: Boolean, saving: Boolean, problem: @Composable () -> Unit, onSave: (EntryDto) -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit) {
    var kind by remember { mutableStateOf(entry.side) }
    var category by remember { mutableStateOf(entry.category) }
    var typed by remember { mutableStateOf(if (isNew) "" else Money.typed(entry.amount)) }
    var note by remember { mutableStateOf(entry.note) }
    var day by remember { mutableStateOf(LocalDate.parse(entry.day)) }
    var picking by remember { mutableStateOf(false) }
    Sheet(onDismiss) {
        Text(stringResource(if (isNew) R.string.finance_new else R.string.finance_edit), style = MaterialTheme.typography.headlineSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            EntryKind.entries.forEach { k ->
                FilterChip(
                    selected = k == kind,
                    onClick = {
                        if (category !in k.categories) category = k.categories.first()
                        kind = k
                    },
                    label = { Text(stringResource(when (k) { EntryKind.INCOME -> R.string.finance_income; EntryKind.EXPENSE -> R.string.finance_expense; EntryKind.SAVING -> R.string.finance_saving })) },
                )
            }
        }
        if (kind == EntryKind.SAVING) Text(stringResource(R.string.finance_saving_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        AmountField(typed, stringResource(R.string.finance_amount)) { typed = it }
        SectionTitle(stringResource(R.string.finance_category))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            kind.categories.forEach { c -> FilterChip(selected = c == category, onClick = { category = c }, label = { Text("${categoryEmoji(c)} ${categoryName(kind, c)}") }) }
        }
        OutlinedTextField(
            note,
            { note = it.take(NOTE_MAX) },
            label = { Text(stringResource(R.string.finance_note)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth()) { Text(day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))) }
        problem()
        val amount = Money.parse(typed)
        PrimaryButton(
            stringResource(R.string.wellness_save),
            onClick = { if (amount != null) onSave(entry.copy(day = day.toString(), kind = kind.id, amount = amount, category = category, note = note.trim())) },
            enabled = amount != null,
            loading = saving,
        )
        if (!isNew) TextButton(onClick = onDelete, enabled = !saving, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.finance_delete), color = MaterialTheme.colorScheme.error) }
    }
    if (picking) {
        DayDialog(day, onPicked = {
            day = it
            picking = false
        }, onDismiss = { picking = false })
    }
}

/** A day up to today: the month counts what has happened. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DayDialog(day: LocalDate, onPicked: (LocalDate) -> Unit, onDismiss: () -> Unit) {
    val today = remember { LocalDate.now() }
    val picker = rememberDatePickerState(
        initialSelectedDateMillis = day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
        yearRange = today.minusMonths(59).year..today.year,
        selectableDates = object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long): Boolean {
                val d = Instant.ofEpochMilli(utcTimeMillis).atZone(ZoneOffset.UTC).toLocalDate()
                return d <= today && d > today.minusMonths(59)
            }
        },
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = { picker.selectedDateMillis?.let { onPicked(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) } ?: onDismiss() }) { Text(stringResource(R.string.wellness_ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    ) { DatePicker(picker) }
}

@Composable
internal fun GoalSheet(goal: Long?, saving: Boolean, problem: @Composable () -> Unit, onSave: (Long?) -> Unit, onDismiss: () -> Unit) {
    var typed by remember { mutableStateOf(goal?.let { Money.typed(it) }.orEmpty()) }
    Sheet(onDismiss) {
        Text(stringResource(R.string.finance_goal), style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(R.string.finance_goal_hint), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        AmountField(typed, stringResource(R.string.finance_goal_month)) { typed = it }
        problem()
        val amount = Money.parse(typed)
        PrimaryButton(stringResource(R.string.wellness_save), onClick = { onSave(amount) }, enabled = amount != null, loading = saving)
        if (goal != null) TextButton(onClick = { onSave(null) }, enabled = !saving, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.finance_goal_remove)) }
    }
}
