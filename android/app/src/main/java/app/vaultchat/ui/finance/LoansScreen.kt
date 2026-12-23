package app.vaultchat.ui.finance

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vaultchat.R
import app.vaultchat.data.finance.EntryDto
import app.vaultchat.data.finance.LoanDto
import app.vaultchat.data.finance.LoansDto
import app.vaultchat.domain.finance.EntryKind
import app.vaultchat.domain.finance.Money
import app.vaultchat.domain.finance.Rate
import app.vaultchat.ui.components.PrimaryButton
import app.vaultchat.ui.components.TopBar
import app.vaultchat.ui.theme.Spacing
import app.vaultchat.ui.wellness.ReminderPermissions
import app.vaultchat.ui.wellness.rememberNow
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** What is open over the list. */
private sealed interface Form {
    /** A new loan has no [loan]; its [id] stays the same while it is tried again. */
    data class Edit(val id: String, val loan: LoanDto?) : Form
    data class Pay(val paymentId: String, val loan: LoanDto, val extra: Boolean) : Form
    data object Plan : Form
    data class Expense(val entry: EntryDto) : Form
}

/**
 * Loans and EMIs (D-42, owner 2026-12-23), seen by the user alone: when they will be debt free, each loan with its next
 * EMI and what is left, the usual month, and the AI's plan.
 */
@Composable
fun LoansScreen(viewModel: LoansViewModel, onBack: () -> Unit, onSessionEnded: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose { }
    }
    LaunchedEffect(state.sessionEnded) { if (state.sessionEnded) onSessionEnded() }
    var form by remember { mutableStateOf<Form?>(null) }
    val today = rememberNow().toLocalDate()
    val data = state.data

    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).statusBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        TopBar(stringResource(R.string.loans_title), onBack)
        LazyColumn(
            Modifier.widthIn(max = 640.dp).fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(start = Spacing.screen, end = Spacing.screen, top = Spacing.sm, bottom = Spacing.md + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            // While a form is open it says what went wrong itself.
            state.problem?.takeIf { form == null }?.let { p -> item(key = "problem") { ProblemBanner(p, viewModel::refresh) } }
            if (data == null) {
                if (state.problem == null) item { Box(Modifier.fillMaxWidth().padding(Spacing.xxxl), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
                return@LazyColumn
            }
            val add = { form = Form.Edit(FinanceViewModel.newId(), null) }
            if (data.loans.isEmpty()) {
                item(key = "empty") {
                    Card {
                        Text(stringResource(R.string.loans_empty_title), style = MaterialTheme.typography.titleLarge)
                        Text(stringResource(R.string.loans_empty), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        PrimaryButton(stringResource(R.string.loans_add), onClick = add)
                    }
                }
            } else {
                item(key = "free") { DebtFreeCard(data) { form = Form.Plan } }
                if (data.pace != null) item(key = "permissions") { ReminderPermissions(fullScreen = false) }
                // The EMI coming first on top; finished loans at the end.
                val loans = data.loans.sortedWith(compareBy(nullsLast()) { it.nextDue })
                items(loans, key = { it.id }) { l ->
                    LoanCard(
                        l,
                        today,
                        first = l.id == data.first && data.loans.count { it.left > 0 } > 1,
                        busy = state.saving,
                        onOpen = { form = Form.Edit(l.id, l) },
                        onPay = { extra -> form = Form.Pay(FinanceViewModel.newId(), l, extra) },
                    )
                }
                val open = loans.filter { it.left > 0 }
                if (open.any { it.auto == true || it.rate == null }) item(key = "notes") { LoanNotes(open) }
                item(key = "add") { OutlinedButton(onClick = add, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.loans_add)) } }
            }
            item(key = "month") {
                MonthCard(data, onChange = { form = Form.Plan }) {
                    form = Form.Expense(EntryDto(FinanceViewModel.newId(), LocalDate.now().toString(), EntryKind.EXPENSE.id, 0, EntryKind.EXPENSE.categories.first()))
                }
            }
            if (data.pace != null || data.advice != null) {
                item(key = "advice") {
                    AdviceCard(stringResource(R.string.loans_advice), data.advice) {
                        AskAi(
                            stringResource(if (data.advice == null) R.string.loans_ask else R.string.finance_ask_again),
                            data.ai,
                            enabled = data.pace != null,
                            asking = state.asking,
                            sends = R.string.loans_ask_note,
                            onAsk = viewModel::askAdvice,
                        )
                    }
                }
            }
            item(key = "private") { Text(stringResource(R.string.loans_private), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }

    val close = {
        form = null
        viewModel.problemSeen()
    }
    val done = { form = null }
    val problem: @Composable () -> Unit = { state.problem?.let { ProblemBanner(it, null) } }
    when (val f = form) {
        null -> Unit
        is Form.Edit -> LoanSheet(
            loan = f.loan,
            saving = state.saving,
            problem = problem,
            onSave = { viewModel.save(f.id, it, done) },
            onUndo = { payment -> viewModel.undo(f.id, payment, done) },
            onDelete = { viewModel.remove(f.id, done) },
            onDismiss = close,
        )
        is Form.Pay -> PaySheet(f.paymentId, f.loan, f.extra, state.saving, problem, onPay = { viewModel.pay(f.loan.id, it, done) }, onDismiss = close)
        Form.Plan -> if (data != null) PlanSheet(data, state.saving, problem, onSave = { income, extra -> viewModel.setPlan(income, extra, done) }, onDismiss = close)
        is Form.Expense -> EntrySheet(f.entry, isNew = true, state.saving, problem, onSave = { viewModel.addExpense(it, done) }, onDelete = {}, onDismiss = close)
    }
}

/** 14 months as "1 year 2 months". */
@Composable
private fun span(months: Int): String = listOfNotNull(
    (months / 12).takeIf { it > 0 }?.let { pluralStringResource(R.plurals.span_years, it, it) },
    (months % 12).takeIf { it > 0 }?.let { pluralStringResource(R.plurals.span_months, it, it) },
).joinToString(" ")

private fun monthName(month: String): String = YearMonth.parse(month).format(DateTimeFormatter.ofPattern("LLLL yyyy", Locale.getDefault()))

/** The answer to "when am I free": at this pace, and with the extra money of the plan. */
@Composable
private fun DebtFreeCard(data: LoansDto, onPlan: () -> Unit) {
    val soft = Color.White.copy(alpha = 0.82f)
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Brush.linearGradient(listOf(NightTeal, Color(0xFF0F5A50)))).padding(Spacing.xl),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        val pace = data.pace
        if (pace == null) {
            Text(stringResource(R.string.loans_free_done), style = MaterialTheme.typography.headlineSmall, color = Color.White)
            return@Column
        }
        Text(stringResource(R.string.loans_free_by), style = MaterialTheme.typography.titleMedium, color = soft)
        Text(monthName(pace.freeBy), style = MaterialTheme.typography.displaySmall.copy(fontSize = 34.sp), color = Color.White)
        Text(span(pace.months) + " · " + stringResource(R.string.loans_owed, Money.text(data.loans.sumOf { it.balance } / 100 * 100)), style = MaterialTheme.typography.bodyMedium, color = soft)
        val faster = data.faster
        val sooner = if (faster == null) 0 else pace.months - faster.months
        val less = if (faster == null) 0 else (pace.interest - faster.interest) / 100 * 100
        if (faster != null && (sooner > 0 || less > 0)) {
            Column(Modifier.fillMaxWidth().padding(top = Spacing.sm).clip(RoundedCornerShape(18.dp)).background(Color.White.copy(alpha = 0.12f)).padding(Spacing.md)) {
                Text(
                    if (data.extra > 0) stringResource(R.string.loans_faster, Money.text(data.extra), monthName(faster.freeBy)) else stringResource(R.string.loans_faster_rolled, monthName(faster.freeBy)),
                    style = MaterialTheme.typography.titleMedium,
                    color = CoinGold,
                )
                val gains = listOfNotNull(
                    if (sooner > 0) stringResource(R.string.loans_sooner, span(sooner)) else null,
                    if (less > 0) stringResource(R.string.loans_saves, Money.text(less)) else null,
                )
                Text(gains.joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = Color.White)
            }
        }
        TextButton(onClick = onPlan) { Text(stringResource(R.string.loans_extra_set), color = Color.White) }
    }
}

/** One loan, kept small so several fit on the screen; a tap opens all of it. */
@Composable
private fun LoanCard(loan: LoanDto, today: LocalDate, first: Boolean, busy: Boolean, onOpen: () -> Unit, onPay: (extra: Boolean) -> Unit) {
    val due = loan.nextDue?.let(LocalDate::parse)
    val soft = MaterialTheme.colorScheme.onSurfaceVariant
    val kind = loanKindName(loan.kind)
    val progress = stringResource(R.string.loans_progress, loan.paid, loan.tenure)
    Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest, onClick = onOpen, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = Spacing.lg, end = Spacing.lg, top = Spacing.md, bottom = if (due == null) Spacing.md else 0.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(loanEmoji(loan.kind), fontSize = 20.sp, modifier = Modifier.clearAndSetSemantics { contentDescription = kind })
                Column(Modifier.weight(1f).padding(horizontal = Spacing.md)) {
                    Text(loan.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (due == null) progress else stringResource(R.string.loans_about_left, Money.text(loan.balance / 100 * 100)),
                        style = MaterialTheme.typography.bodySmall,
                        color = soft,
                    )
                }
                Column(horizontalAlignment = Alignment.End) {
                    if (due == null) {
                        Text(stringResource(R.string.loans_finished), style = MaterialTheme.typography.bodySmall, color = soft)
                    } else {
                        val days = ChronoUnit.DAYS.between(today, due)
                        Text(Money.text(loan.nextAmount ?: loan.emi), style = MaterialTheme.typography.titleMedium)
                        Text(
                            when {
                                days < 0 -> stringResource(R.string.loans_overdue, dayText(due))
                                days == 0L -> stringResource(R.string.loans_due_today)
                                days == 1L -> stringResource(R.string.loans_due_tomorrow)
                                else -> stringResource(R.string.loans_due_on, dayText(due))
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (days < 0) MaterialTheme.colorScheme.error else soft,
                        )
                    }
                }
            }
            Bar(loan.paid.toFloat() / loan.tenure.coerceAtLeast(1), IncomeGreen)
            if (due == null) return@Column
            // Most loans have it on, which is said once under the list; only the others say so themselves.
            val notes = listOfNotNull(
                if (first) stringResource(R.string.loans_first) else null,
                loan.rate?.let { stringResource(R.string.loans_rate_line, Rate.text(it)) },
                if (loan.auto == false) stringResource(R.string.loans_auto_off) else null,
            )
            if (notes.isNotEmpty()) Text(notes.joinToString(" · "), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(progress, style = MaterialTheme.typography.bodySmall, color = soft, modifier = Modifier.weight(1f))
                val days = ChronoUnit.DAYS.between(today, due)
                val padding = PaddingValues(horizontal = Spacing.sm)
                // Prominent when it is time for it, a quiet button before and while it is done by itself.
                if (days < 0 || (days <= 5 && loan.auto != true)) {
                    Button(onClick = { onPay(false) }, enabled = !busy, contentPadding = PaddingValues(horizontal = Spacing.md)) { Text(stringResource(R.string.loans_mark_paid)) }
                } else {
                    TextButton(onClick = { onPay(false) }, enabled = !busy, contentPadding = padding) { Text(stringResource(R.string.loans_mark_paid)) }
                }
                TextButton(onClick = { onPay(true) }, enabled = !busy, contentPadding = padding) { Text(stringResource(R.string.loans_pay_extra)) }
            }
        }
    }
}

/** What holds for the loans above, said once instead of on every card. */
@Composable
private fun LoanNotes(open: List<LoanDto>) {
    val lines = listOfNotNull(
        if (open.any { it.auto == true }) stringResource(R.string.loans_auto_line) else null,
        if (open.any { it.rate == null }) stringResource(R.string.loans_no_rate) else null,
    )
    Text(lines.joinToString("\n"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = Spacing.xs))
}

/** The usual month the plan is made from. */
@Composable
private fun MonthCard(data: LoansDto, onChange: () -> Unit, onExpense: () -> Unit) {
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.loans_month), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = onChange) { Text(stringResource(R.string.loans_change)) }
        }
        BalanceLine(stringResource(R.string.finance_income), data.monthIncome?.let { Money.text(it) } ?: stringResource(R.string.loans_income_unknown))
        BalanceLine(stringResource(R.string.loans_expenses), "− " + Money.text(data.expenses ?: 0))
        BalanceLine(stringResource(R.string.loans_emis), "− " + Money.text(data.emis))
        data.leftOver?.let {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            BalanceLine(stringResource(if (it < 0) R.string.loans_short else R.string.loans_left_over), Money.text(kotlin.math.abs(it)), strong = true)
        }
        if (data.extra > 0) BalanceLine(stringResource(R.string.loans_extra), Money.text(data.extra))
        Text(stringResource(R.string.loans_month_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick = onExpense, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.loans_add_expense)) }
    }
}

internal fun dayText(day: LocalDate): String = day.format(DateTimeFormatter.ofPattern(if (day.year == LocalDate.now().year) "d MMM" else "d MMM yyyy", Locale.getDefault()))

@Composable
internal fun loanKindName(kind: String): String = stringResource(
    when (kind) {
        "home" -> R.string.loans_k_home
        "car" -> R.string.loans_k_car
        "bike" -> R.string.loans_k_bike
        "personal" -> R.string.loans_k_personal
        "education" -> R.string.loans_k_education
        "gold" -> R.string.loans_k_gold
        "card" -> R.string.loans_k_card
        "gadget" -> R.string.loans_k_gadget
        "family" -> R.string.loans_k_family
        else -> R.string.loans_k_other
    },
)

internal fun loanEmoji(kind: String): String = when (kind) {
    "home" -> "🏠"
    "car" -> "🚗"
    "bike" -> "🏍️"
    "personal" -> "👤"
    "education" -> "🎓"
    "gold" -> "🪙"
    "card" -> "💳"
    "gadget" -> "📱"
    "family" -> "👪"
    else -> "🧾"
}
