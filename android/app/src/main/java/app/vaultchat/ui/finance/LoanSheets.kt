package app.vaultchat.ui.finance

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import app.vaultchat.R
import app.vaultchat.data.finance.LoanBody
import app.vaultchat.data.finance.LoanDto
import app.vaultchat.data.finance.LoansDto
import app.vaultchat.data.finance.PaymentBody
import app.vaultchat.domain.finance.LoanKinds
import app.vaultchat.domain.finance.Money
import app.vaultchat.domain.finance.Rate
import app.vaultchat.ui.components.PrimaryButton
import app.vaultchat.ui.theme.Spacing
import app.vaultchat.ui.wellness.SectionTitle
import java.time.LocalDate

private const val NAME_MAX = 40
private const val TENURE_MAX = 480

/** Below ₹1 an EMI is refused by the server. */
private const val EMI_MIN = 100L

/** Adds a loan, or changes it, takes its last payment back or deletes it. A finished one can only be looked at. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LoanSheet(loan: LoanDto?, saving: Boolean, problem: @Composable () -> Unit, onSave: (LoanBody) -> Unit, onUndo: (String) -> Unit, onDelete: () -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(loan?.name.orEmpty()) }
    var kind by remember { mutableStateOf(loan?.kind ?: LoanKinds.first()) }
    var emi by remember { mutableStateOf(loan?.let { Money.typed(it.emi) }.orEmpty()) }
    var tenure by remember { mutableStateOf(loan?.tenure?.toString().orEmpty()) }
    var paid by remember { mutableStateOf(loan?.paid?.toString().orEmpty()) }
    var rate by remember { mutableStateOf(loan?.rate?.let { Rate.text(it) }.orEmpty()) }
    // Chosen by the user, not today by default: the EMI is added to the expenses on this day.
    var next by remember { mutableStateOf(loan?.nextDue?.let(LocalDate::parse)) }
    var auto by remember { mutableStateOf(loan == null || loan.auto == true) }
    var picking by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val finished = loan != null && loan.left == 0
    Sheet(onDismiss) {
        Text(if (finished) loan.name else stringResource(if (loan == null) R.string.loans_new else R.string.loans_edit), style = MaterialTheme.typography.headlineSmall)
        if (!finished) {
            OutlinedTextField(
                name,
                { name = it.take(NAME_MAX) },
                label = { Text(stringResource(R.string.loans_name)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth(),
            )
            SectionTitle(stringResource(R.string.loans_kind))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                LoanKinds.forEach { k -> FilterChip(selected = k == kind, onClick = { kind = k }, label = { Text("${loanEmoji(k)} ${loanKindName(k)}") }) }
            }
            AmountField(emi, stringResource(R.string.loans_emi)) { emi = it }
            val months = tenure.toIntOrNull()
            // Nothing typed: no EMI is paid yet.
            val already = if (paid.isEmpty()) 0 else paid.toIntOrNull()
            val tooMany = months != null && already != null && already >= months
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                CountField(tenure, stringResource(R.string.loans_tenure), wrong = tenure.isNotEmpty() && months !in 1..TENURE_MAX, Modifier.weight(1f)) { tenure = it }
                CountField(paid, stringResource(R.string.loans_paid), wrong = tooMany, Modifier.weight(1f)) { paid = it }
            }
            if (tooMany) Text(stringResource(R.string.loans_paid_too_many), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth()) { Text(next?.let { stringResource(R.string.loans_next, dayText(it)) } ?: stringResource(R.string.loans_next_choose)) }
            if (loan == null || loan.auto != null) SwitchRow(auto, stringResource(R.string.loans_auto), stringResource(R.string.loans_auto_hint)) { auto = it }
            val percent = Rate.parse(rate)
            val rateWrong = rate.isNotEmpty() && percent == null
            OutlinedTextField(
                rate,
                { rate = it.filter { c -> c in '0'..'9' || c == '.' }.take(5) },
                label = { Text(stringResource(R.string.loans_rate)) },
                supportingText = { Text(stringResource(R.string.loans_rate_hint)) },
                suffix = { Text("%") },
                singleLine = true,
                isError = rateWrong,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                modifier = Modifier.fillMaxWidth(),
            )
            problem()
            val amount = Money.parse(emi)?.takeIf { it >= EMI_MIN }
            val ready = name.isNotBlank() && amount != null && months in 1..TENURE_MAX && already != null && !tooMany && !rateWrong && next != null
            PrimaryButton(
                stringResource(R.string.wellness_save),
                onClick = { if (ready) onSave(LoanBody(name.trim(), kind, amount!!, percent, months!!, already!!, next.toString(), auto.takeIf { it != (loan?.auto ?: true) })) },
                enabled = ready,
                loading = saving,
            )
        } else {
            problem()
        }
        if (loan != null) {
            if (loan.payments.isNotEmpty()) {
                SectionTitle(stringResource(R.string.loans_payments))
                loan.payments.forEach { p ->
                    BalanceLine(stringResource(if (p.kind == "extra") R.string.loans_payment_extra else R.string.loans_payment_emi) + " · " + dayText(LocalDate.parse(p.day)), Money.text(p.amount))
                }
                TextButton(onClick = { onUndo(loan.payments.first().id) }, enabled = !saving) { Text(stringResource(R.string.loans_undo)) }
            }
            TextButton(onClick = { deleting = true }, enabled = !saving, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.loans_delete), color = MaterialTheme.colorScheme.error) }
        }
    }
    if (picking) {
        // As far as the server takes: an EMI missed long ago, or a loan that starts later.
        DayDialog(next ?: LocalDate.now(), LocalDate.now().minusDays(399), LocalDate.now().plusDays(799), onPicked = {
            next = it
            picking = false
        }, onDismiss = { picking = false })
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(R.string.loans_delete_ask)) },
            text = { Text(stringResource(R.string.loans_delete_text)) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = false
                    onDelete()
                }) { Text(stringResource(R.string.loans_delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}

@Composable
private fun CountField(typed: String, label: String, wrong: Boolean, modifier: Modifier, onType: (String) -> Unit) {
    OutlinedTextField(
        typed,
        { onType(it.filter { c -> c in '0'..'9' }.take(3)) },
        label = { Text(label, maxLines = 1) },
        singleLine = true,
        isError = wrong,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = modifier,
    )
}

@Composable
private fun SwitchRow(on: Boolean, title: String, hint: String, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = Spacing.md)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = on, onCheckedChange = null)
    }
}

/** Marks the next EMI as paid, or notes an [extra] payment. */
@Composable
internal fun PaySheet(id: String, loan: LoanDto, extra: Boolean, saving: Boolean, problem: @Composable () -> Unit, onPay: (PaymentBody) -> Unit, onDismiss: () -> Unit) {
    var typed by remember { mutableStateOf("") }
    var day by remember { mutableStateOf(LocalDate.now()) }
    var finance by remember { mutableStateOf(true) }
    var picking by remember { mutableStateOf(false) }
    Sheet(onDismiss) {
        Text(stringResource(if (extra) R.string.loans_pay_extra_title else R.string.loans_pay_title), style = MaterialTheme.typography.headlineSmall)
        if (extra) {
            Text(loan.name, style = MaterialTheme.typography.titleMedium)
            AmountField(typed, stringResource(R.string.finance_amount)) { typed = it }
            Text(stringResource(R.string.loans_pay_extra_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            BalanceLine(loan.name, Money.text(loan.nextAmount ?: loan.emi), strong = true)
        }
        OutlinedButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.loans_paid_on, dayText(day))) }
        SwitchRow(finance, stringResource(R.string.loans_note_finance), stringResource(R.string.loans_note_finance_hint)) { finance = it }
        problem()
        val amount = if (extra) Money.parse(typed) else null
        PrimaryButton(
            stringResource(if (extra) R.string.wellness_save else R.string.loans_mark_paid),
            onClick = { onPay(PaymentBody(id, if (extra) "extra" else "emi", due = loan.nextDue.takeUnless { extra }, amount = amount, day = day.toString(), finance = finance)) },
            enabled = !extra || amount != null,
            loading = saving,
        )
    }
    if (picking) {
        DayDialog(day, first = LocalDate.now().minusDays(399), onPicked = {
            day = it
            picking = false
        }, onDismiss = { picking = false })
    }
}

/** The income and the extra money the plan is worked out with. */
@Composable
internal fun PlanSheet(data: LoansDto, saving: Boolean, problem: @Composable () -> Unit, onSave: (Long?, Long) -> Unit, onDismiss: () -> Unit) {
    var income by remember { mutableStateOf(data.income?.let { Money.typed(it) }.orEmpty()) }
    var extra by remember { mutableStateOf(data.extra.takeIf { it > 0 }?.let { Money.typed(it) }.orEmpty()) }
    Sheet(onDismiss) {
        Text(stringResource(R.string.loans_plan_title), style = MaterialTheme.typography.headlineSmall)
        AmountField(income, stringResource(R.string.loans_income)) { income = it }
        Text(stringResource(R.string.loans_income_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        AmountField(extra, stringResource(R.string.loans_extra_field)) { extra = it }
        val monthly = Money.parse(income)
        // Follows what is typed above.
        val left = (if (income.isEmpty()) data.financeIncome else monthly)?.let { it - (data.expenses ?: 0) - data.emis }
        if (left != null && left > 0) Text(stringResource(R.string.loans_extra_hint, Money.text(left / 100 * 100)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        problem()
        val more = if (extra.isEmpty() || extra == "0") 0L else Money.parse(extra)
        val ready = more != null && (income.isEmpty() || monthly != null)
        PrimaryButton(stringResource(R.string.wellness_save), onClick = { if (ready) onSave(monthly, more!!) }, enabled = ready, loading = saving)
    }
}
