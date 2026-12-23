package app.vaultchat.ui.finance

import androidx.annotation.StringRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vaultchat.R
import app.vaultchat.data.finance.AiDto
import app.vaultchat.data.finance.EntryDto
import app.vaultchat.data.finance.HistoryDto
import app.vaultchat.data.finance.PersonFinanceDto
import app.vaultchat.data.finance.ScoreDto
import app.vaultchat.data.finance.TipsDto
import app.vaultchat.domain.finance.EntryKind
import app.vaultchat.domain.finance.Money
import app.vaultchat.ui.components.BannerKind
import app.vaultchat.ui.components.InitialsAvatar
import app.vaultchat.ui.components.PrimaryButton
import app.vaultchat.ui.components.StatusBanner
import app.vaultchat.ui.components.VaultIconButton
import app.vaultchat.ui.finance.tree3d.CoinFlight
import app.vaultchat.ui.finance.tree3d.TreeLook
import app.vaultchat.ui.theme.Spacing
import app.vaultchat.ui.wellness.LightStatusBarText
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Told apart also with colour-blind eyes (checked), and always with a word or sign beside them. */
internal val IncomeGreen = Color(0xFF0F8A6A)
internal val ExpenseOrange = Color(0xFFD9480F)
internal val AsideBlue = Color(0xFF1677C8)

internal val NightTeal = Color(0xFF0B2529)
internal val CoinGold = Color(0xFFFFCB4D)
private const val STAGE = "stage"

/** How much of the sheet shows below the tree before it is pulled up, and the room the tree keeps on a low screen. */
private val SHEET_PEEK = 288.dp
private val TREE_LEAST = 220.dp

internal val EntryKind.color: Color
    get() = when (this) {
        EntryKind.INCOME -> IncomeGreen
        EntryKind.EXPENSE -> ExpenseOrange
        EntryKind.SAVING -> AsideBlue
    }

/**
 * The finance module (D-39, owner 2026-12-23): a month with income on one side and expenses on the other, what is left, the
 * score, AI tips and the last six months; the same for each connected person, only to look at.
 */
@Composable
fun FinanceScreen(viewModel: FinanceViewModel, onBack: () -> Unit, onLoans: () -> Unit, onSessionEnded: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose { }
    }
    LaunchedEffect(state.sessionEnded) { if (state.sessionEnded) onSessionEnded() }
    var editing by remember { mutableStateOf<EntryDto?>(null) }
    var goalOpen by remember { mutableStateOf(false) }
    var expectedOpen by rememberSaveable { mutableStateOf(false) }
    val shown = state.shown

    /** A new entry on today, or on the last day of a month gone by. */
    fun fresh(kind: EntryKind): EntryDto {
        val today = LocalDate.now()
        val day = if (YearMonth.from(today) == state.month) today else state.month.atEndOfMonth()
        return EntryDto(FinanceViewModel.newId(), day.toString(), kind.id, 0, kind.categories.first())
    }

    val tree = remember { TreeState() }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    if (shown != null) {
        LaunchedEffect(shown.month, shown.goal) { tree.look = shown.month.let { TreeLook.of(it.income, it.expense, it.putAside, shown.goal) } }
        // Coins fall into the tree of every month opened with something left, and leave one that was overspent.
        LaunchedEffect(shown.username, shown.month.month) {
            if (shown.month.saved > 0) tree.fly(CoinFlight.IN) else if (shown.month.saved < 0) tree.fly(CoinFlight.OUT)
        }
    }

    /** Shows the tree answering to what was just saved or deleted. */
    fun answer(vararg flight: CoinFlight) {
        scope.launch {
            list.animateScrollToItem(0)
            tree.fly(*flight)
        }
    }

    LightStatusBarText()
    BoxWithConstraints(Modifier.fillMaxSize().background(NightTeal), contentAlignment = Alignment.TopCenter) {
        val density = LocalDensity.current
        val total = constraints.maxHeight.coerceAtLeast(1).toFloat()
        var titleHeight by remember { mutableIntStateOf(0) }
        var wordsHeight by remember { mutableIntStateOf(0) }
        val stageSeen by remember { derivedStateOf { list.layoutInfo.visibleItemsInfo.isEmpty() || list.layoutInfo.visibleItemsInfo.any { it.key == STAGE } } }
        TreeView(tree, moving = stageSeen, Modifier.fillMaxSize())
        Box(Modifier.fillMaxWidth().height(with(density) { (titleHeight + wordsHeight).toDp() } + 24.dp).background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.35f), Color.Transparent))))
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.onSizeChanged { titleHeight = it.height }.statusBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    VaultIconButton(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back), onBack, tint = Color.White)
                    Spacer(Modifier.width(4.dp))
                    Text(stringResource(R.string.finance_title), style = MaterialTheme.typography.titleLarge, color = Color.White, modifier = Modifier.semantics { heading() })
                }
                MonthRow(state.month, viewModel::canGoTo, viewModel::show)
                val people = state.data?.people.orEmpty()
                if (people.size > 1 && shown != null) PeopleRow(people, shown, viewModel::look)
            }
            BoxWithConstraints(Modifier.widthIn(max = 640.dp).fillMaxWidth().weight(1f)) {
                val words = with(density) { wordsHeight.toDp() }
                val stage = maxOf(maxHeight - SHEET_PEEK, words + TREE_LEAST)
                tree.header = (titleHeight + wordsHeight) / total
                tree.covered = with(density) { (maxHeight - stage).toPx() }.coerceAtLeast(0f) / total
                val paper = MaterialTheme.colorScheme.background
                LazyColumn(
                    state = list,
                    modifier = Modifier.fillMaxSize().drawBehind {
                        // The sheet the rows lie on: it begins where the tree's place ends and moves up with it.
                        val round = 28.dp.toPx()
                        val top = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == STAGE }?.let { it.offset + it.size.toFloat() } ?: -round
                        drawRoundRect(paper, Offset(0f, top), Size(size.width, size.height - top + round), CornerRadius(round))
                    },
                    contentPadding = PaddingValues(start = Spacing.screen, end = Spacing.screen, bottom = Spacing.md + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
                    verticalArrangement = Arrangement.spacedBy(Spacing.md),
                ) {
                    item(key = STAGE) {
                        Box(
                            Modifier.fillMaxWidth().height(stage).pointerInput(tree) {
                                detectHorizontalDragGestures { _, dx -> tree.turn += dx / 180.dp.toPx() }
                            },
                        ) {
                            Box(Modifier.onSizeChanged { wordsHeight = it.height }) { if (shown != null) StageWords(shown, now = state.month == YearMonth.now()) }
                        }
                    }
                    item(key = "edge") { Spacer(Modifier.height(Spacing.xs)) }
                    // While the form is open it says what went wrong itself.
                    state.problem?.takeIf { editing == null && !goalOpen }?.let { p -> item(key = "problem") { ProblemBanner(p, viewModel::refresh) } }
                    if (shown == null) {
                        if (state.problem == null) item { Box(Modifier.fillMaxWidth().padding(Spacing.xxxl), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
                        return@LazyColumn
                    }
                    // Only this month has something still to come, and only the user may see their loans (D-42).
                    if (shown.mine && state.month == YearMonth.now()) {
                        item(key = "tabs") { FinanceTabs(expectedOpen) { expectedOpen = it } }
                        if (expectedOpen) {
                            val expected = state.expected()
                            if (expected != null) {
                                items(expected.size, key = { "expected$it" }) { i -> ExpectedCard(expected[i], now = i == 0) }
                            } else if (!state.loansFailed) {
                                item(key = "expected") { Box(Modifier.fillMaxWidth().padding(Spacing.xxxl), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
                            } else if (state.problem == null) {
                                item(key = "expected") { ProblemBanner(FinanceProblem.NOT_READ, viewModel::refresh) }
                            }
                            item(key = "loans") { LoansLink(onLoans) }
                            item(key = "expectedNote") { Text(stringResource(R.string.finance_expected_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            return@LazyColumn
                        }
                    }
                    val income = shown.entries.filter { it.side == EntryKind.INCOME }
                    val spent = shown.entries.filter { it.side != EntryKind.INCOME }
                    // First on the sheet: below a long month nobody found it (owner 2026-12-23).
                    if (shown.mine) item(key = "loans") { LoansLink(onLoans) }
                    item(key = "sides") {
                        val aside = if (shown.month.putAside > 0) stringResource(R.string.finance_plus_aside, Money.text(shown.month.putAside)) else ""
                        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                            SideHeader(stringResource(R.string.finance_income), "+", shown.month.income, "", IncomeGreen, if (shown.mine) ({ editing = fresh(EntryKind.INCOME) }) else null)
                            SideHeader(stringResource(R.string.finance_expenses), "−", shown.month.expense, aside, ExpenseOrange, if (shown.mine) ({ editing = fresh(EntryKind.EXPENSE) }) else null)
                        }
                    }
                    items(maxOf(income.size, spent.size), key = { "row$it" }) { i ->
                        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                            EntryCell(income.getOrNull(i), shown.mine) { editing = it }
                            EntryCell(spent.getOrNull(i), shown.mine) { editing = it }
                        }
                    }
                    if (shown.entries.isEmpty()) {
                        item(key = "empty") {
                            Text(
                                stringResource(if (shown.mine) R.string.finance_empty else R.string.finance_empty_other),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth().padding(Spacing.md),
                            )
                        }
                    }
                    item(key = "balance") { BalanceCard(shown, now = state.month == YearMonth.now()) }
                    item(key = "score") { ScoreCard(shown.score) }
                    if (shown.mine || shown.goal != null) item(key = "goal") { GoalCard(shown, if (shown.mine) ({ goalOpen = true }) else null) }
                    if (shown.mine || shown.tips != null) item(key = "tips") { TipsCard(shown, state.data?.ai, state.asking, viewModel::askTips) }
                    if (shown.month.expense > 0) item(key = "spent") { SpentCard(shown) }
                    if (shown.history.any { it.income + it.expense > 0 }) item(key = "history") { HistoryCard(shown.history) { viewModel.show(YearMonth.parse(it.month)) } }
                    item(key = "shared") { Text(stringResource(R.string.finance_shared), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
            }
        }
    }

    val problem: @Composable () -> Unit = { state.problem?.let { ProblemBanner(it, null) } }
    editing?.let { entry ->
        val isNew = entry.amount == 0L
        EntrySheet(
            entry = entry,
            isNew = isNew,
            saving = state.saving,
            problem = problem,
            onSave = { saved ->
                viewModel.save(saved) {
                    editing = null
                    if (isNew) {
                        when (saved.side) {
                            EntryKind.INCOME -> answer(CoinFlight.IN)
                            EntryKind.EXPENSE -> answer(CoinFlight.OUT)
                            EntryKind.SAVING -> answer(CoinFlight.ASIDE)
                        }
                    }
                }
            },
            onDelete = {
                viewModel.remove(entry.id) {
                    editing = null
                    if (entry.side == EntryKind.INCOME) answer(CoinFlight.OUT) else answer(CoinFlight.IN)
                }
            },
            onDismiss = {
                editing = null
                viewModel.problemSeen()
            },
        )
    }
    if (goalOpen && shown != null) {
        GoalSheet(
            goal = shown.goal,
            saving = state.saving,
            problem = problem,
            onSave = { viewModel.setGoal(it) { goalOpen = false } },
            onDismiss = {
                goalOpen = false
                viewModel.problemSeen()
            },
        )
    }
}

@Composable
internal fun ProblemBanner(problem: FinanceProblem, onRetry: (() -> Unit)?) {
    StatusBanner(
        kind = BannerKind.ERROR,
        title = stringResource(
            when (problem) {
                FinanceProblem.OFFLINE -> R.string.login_error_network
                FinanceProblem.NOT_READ -> R.string.finance_not_read
                FinanceProblem.REFUSED -> R.string.finance_refused
                FinanceProblem.AI_FAILED -> R.string.finance_ai_failed
                FinanceProblem.AI_LIMIT -> R.string.finance_ai_limit
            },
        ),
        actionLabel = if (onRetry != null && (problem == FinanceProblem.OFFLINE || problem == FinanceProblem.NOT_READ)) stringResource(R.string.finance_retry) else null,
        onAction = onRetry,
    )
}

@Composable
private fun MonthRow(month: YearMonth, canGoTo: (YearMonth) -> Boolean, onShow: (YearMonth) -> Unit) {
    Row(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
        val before = month.minusMonths(1)
        val after = month.plusMonths(1)
        // An empty box keeps the name in the middle.
        Box(Modifier.size(48.dp)) { if (canGoTo(before)) VaultIconButton(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.finance_month_before), { onShow(before) }, tint = Color.White) }
        Text(
            month.format(DateTimeFormatter.ofPattern("LLLL yyyy", Locale.getDefault())),
            style = MaterialTheme.typography.titleLarge,
            color = Color.White,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f),
        )
        Box(Modifier.size(48.dp)) { if (canGoTo(after)) VaultIconButton(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(R.string.finance_month_after), { onShow(after) }, tint = Color.White) }
    }
}

@Composable
private fun PeopleRow(people: List<PersonFinanceDto>, shown: PersonFinanceDto, onLook: (PersonFinanceDto) -> Unit) {
    Row(Modifier.widthIn(max = 640.dp).fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Spacing.screen), horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        people.forEach { p ->
            FilterChip(
                selected = p.username == shown.username,
                onClick = { onLook(p) },
                label = { Text(if (p.mine) stringResource(R.string.finance_you) else p.name, maxLines = 1) },
                colors = FilterChipDefaults.filterChipColors(containerColor = Color.White.copy(alpha = 0.14f), labelColor = Color.White, selectedContainerColor = Color.White, selectedLabelColor = NightTeal),
                border = null,
                leadingIcon = { InitialsAvatar(p.name, size = 24.dp, avatar = p.avatar) },
            )
        }
    }
}

@Composable
internal fun Card(content: @Composable ColumnScope.() -> Unit) {
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(Spacing.xl), verticalArrangement = Arrangement.spacedBy(Spacing.sm), content = content)
    }
}

/** An amount on one line, made smaller where it does not fit: a cut-off number would be a wrong one. */
@Composable
internal fun AmountText(paise: Long, style: TextStyle, modifier: Modifier = Modifier) {
    val text = Money.text(paise)
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(modifier) {
        val wide = measurer.measure(text, style, maxLines = 1, softWrap = false).size.width
        val share = if (wide > constraints.maxWidth) constraints.maxWidth * 0.98f / wide else 1f
        Text(text, style = style.copy(fontSize = style.fontSize * share), maxLines = 1, softWrap = false)
    }
}

/** Over the tree: what the month left over, the balance and the score. */
@Composable
private fun StageWords(person: PersonFinanceDto, now: Boolean) {
    val m = person.month
    val shade = Shadow(Color.Black.copy(alpha = 0.5f), blurRadius = 14f)
    val small = MaterialTheme.typography.bodyMedium.copy(color = Color.White, shadow = shade)
    Row(Modifier.fillMaxWidth().padding(top = Spacing.sm), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(if (m.saved < 0) R.string.finance_overspent else R.string.finance_left), style = MaterialTheme.typography.titleMedium.copy(color = Color.White, shadow = shade))
            AmountText(kotlin.math.abs(m.saved), MaterialTheme.typography.displaySmall.copy(fontSize = 38.sp, color = Color.White, shadow = shade))
            if (m.putAside > 0) Text(stringResource(R.string.finance_put_aside, Money.text(m.putAside)), style = small)
            person.balance?.let { Text(stringResource(if (now) R.string.finance_balance_now else R.string.finance_balance_end) + ": " + Money.text(it), style = small) }
        }
        Spacer(Modifier.width(Spacing.md))
        ScoreRing(person.score?.total)
    }
}

@Composable
private fun ScoreCard(score: ScoreDto?) {
    Card {
        Text(stringResource(R.string.finance_score), style = MaterialTheme.typography.titleMedium)
        if (score == null) {
            Text(stringResource(R.string.finance_no_score), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            ScoreParts(score)
        }
    }
}

/** From last month's balance to this one's, line by line (owner 2026-12-23: "balance from last month bhi add kro"). */
@Composable
private fun BalanceCard(person: PersonFinanceDto, now: Boolean) {
    val opening = person.opening ?: return
    val balance = person.balance ?: return
    val m = person.month
    Card {
        BalanceLine(stringResource(R.string.finance_opening), Money.text(opening), strong = true)
        BalanceLine(stringResource(R.string.finance_income), "+ " + Money.text(m.income))
        BalanceLine(stringResource(R.string.finance_expenses), "− " + Money.text(m.expense))
        if (m.putAside > 0) BalanceLine(stringResource(R.string.finance_saving), "− " + Money.text(m.putAside))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        BalanceLine(stringResource(if (now) R.string.finance_balance_now else R.string.finance_balance_end), Money.text(balance), strong = true)
    }
}

@Composable
internal fun BalanceLine(label: String, amount: String, strong: Boolean = false) {
    val style = if (strong) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { }) {
        Text(label, style = style, color = if (strong) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f).padding(end = Spacing.sm))
        Text(amount, style = style, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun ScoreRing(total: Int?) {
    val share by animateFloatAsState((total ?: 0) / 100f, tween(900), label = "score")
    val track = Color.White.copy(alpha = 0.25f)
    val color = CoinGold
    val word = total?.let { stringResource(if (it >= 80) R.string.finance_score_great else if (it >= 60) R.string.finance_score_good else if (it >= 35) R.string.finance_score_fair else R.string.finance_score_low) }
    val spoken = if (total == null) stringResource(R.string.finance_no_score) else stringResource(R.string.finance_score_spoken, total, word.orEmpty())
    Box(Modifier.size(104.dp).clearAndSetSemantics { contentDescription = spoken }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize().padding(5.dp)) {
            val stroke = Stroke(9.dp.toPx(), cap = StrokeCap.Round)
            drawArc(track, 135f, 270f, false, style = stroke)
            if (share > 0f) drawArc(color, 135f, 270f * share, false, style = stroke)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(total?.toString() ?: "–", style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold), color = Color.White)
            Text(word ?: stringResource(R.string.finance_score), style = MaterialTheme.typography.bodySmall, color = Color.White)
        }
    }
}

/** Why the score is what it is. */
@Composable
private fun ScoreParts(s: ScoreDto) {
    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
        val better = s.better
        ScorePart(stringResource(R.string.finance_part_saving), s.saving, 50)
        ScorePart(stringResource(R.string.finance_part_goal), s.goal, 30)
        if (better != null) ScorePart(stringResource(R.string.finance_part_better), better, 20)
    }
}

@Composable
private fun RowScope.ScorePart(label: String, points: Int, of: Int) {
    Column(Modifier.weight(1f)) {
        Text("$points/$of", style = MaterialTheme.typography.labelLarge)
        Bar(points.toFloat() / of, MaterialTheme.colorScheme.primary)
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun Bar(share: Float, color: Color) {
    LinearProgressIndicator(
        progress = { share.coerceIn(0f, 1f) },
        color = color,
        trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        drawStopIndicator = {},
        modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.xs).height(6.dp),
    )
}

/** The head of one side: its name, sum, a line [under] it and, on the user's own month, the way to add to it. */
@Composable
private fun RowScope.SideHeader(title: String, sign: String, sum: Long, under: String, color: Color, onAdd: (() -> Unit)?) {
    val shape = RoundedCornerShape(20.dp)
    Column(Modifier.weight(1f).clip(shape).background(color.copy(alpha = 0.12f)).padding(Spacing.md)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(26.dp).clip(CircleShape).background(color), contentAlignment = Alignment.Center) {
                Text(sign, color = Color.White, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold))
            }
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).padding(start = Spacing.sm), maxLines = 1)
        }
        AmountText(sum, MaterialTheme.typography.titleLarge, Modifier.padding(top = Spacing.xs))
        // Also when empty, so both sides stay the same height.
        Text(under, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (onAdd != null) {
            Row(
                Modifier.fillMaxWidth().padding(top = Spacing.sm).height(44.dp).clip(RoundedCornerShape(14.dp)).background(color).clickable(role = Role.Button, onClick = onAdd),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Filled.Add, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                Text(stringResource(R.string.finance_add), color = Color.White, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = Spacing.xs))
            }
        }
    }
}

@Composable
private fun RowScope.EntryCell(entry: EntryDto?, mine: Boolean, onOpen: (EntryDto) -> Unit) {
    if (entry == null) {
        Spacer(Modifier.weight(1f))
        return
    }
    val day = LocalDate.parse(entry.day)
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest, modifier = Modifier.weight(1f)) {
        Row(
            (if (mine) Modifier.clickable(role = Role.Button) { onOpen(entry) } else Modifier).padding(horizontal = Spacing.sm, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(entry.side.color.copy(alpha = 0.12f)).clearAndSetSemantics { }, contentAlignment = Alignment.Center) { Text(categoryEmoji(entry.category), fontSize = 16.sp) }
            Column(Modifier.weight(1f).padding(start = Spacing.sm)) {
                AmountText(entry.amount, MaterialTheme.typography.titleMedium)
                Text(
                    entry.note.ifBlank { categoryName(entry.side, entry.category) },
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    (if (entry.side == EntryKind.SAVING) stringResource(R.string.finance_saving) + " · " else "") + "${day.dayOfMonth} " + day.month.getDisplayName(java.time.format.TextStyle.SHORT, Locale.getDefault()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun GoalCard(person: PersonFinanceDto, onEdit: (() -> Unit)?) {
    val goal = person.goal
    Card {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.finance_goal), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            if (onEdit != null) TextButton(onClick = onEdit) { Text(stringResource(if (goal == null) R.string.finance_goal_set else R.string.finance_goal_change)) }
        }
        if (goal == null) {
            Text(stringResource(R.string.finance_goal_none), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            val saved = person.month.saved.coerceAtLeast(0)
            Text(stringResource(if (saved >= goal) R.string.finance_goal_done else R.string.finance_goal_line, Money.text(saved), Money.text(goal)), style = MaterialTheme.typography.bodyMedium)
            Bar(saved.toFloat() / goal, MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun TipsCard(person: PersonFinanceDto, ai: AiDto?, asking: Boolean, onAsk: () -> Unit) {
    val tips = person.tips
    AdviceCard(stringResource(R.string.finance_tips), tips) {
        if (person.mine) {
            AskAi(
                stringResource(if (tips == null) R.string.finance_ask else R.string.finance_ask_again),
                ai,
                enabled = person.entries.isNotEmpty(),
                asking = asking,
                sends = R.string.finance_ask_note,
                onAsk = onAsk,
            )
        }
    }
}

/** What the AI wrote, with [ask] below it. */
@Composable
internal fun AdviceCard(title: String, tips: TipsDto?, ask: @Composable () -> Unit) {
    Card {
        Text(title, style = MaterialTheme.typography.titleMedium)
        if (tips != null) {
            Text(tips.summary, style = MaterialTheme.typography.bodyMedium)
            tips.tips.forEachIndexed { i, t ->
                Row(Modifier.padding(top = Spacing.xs)) {
                    Box(Modifier.size(26.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
                        Text("${i + 1}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                    Column(Modifier.weight(1f).padding(start = Spacing.md)) {
                        Text(t.title, style = MaterialTheme.typography.titleMedium)
                        Text(t.detail, style = MaterialTheme.typography.bodyMedium)
                        if (t.saves > 0) Text(stringResource(R.string.finance_tip_saves, Money.text(t.saves)), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                }
            }
            Text(stringResource(R.string.finance_tips_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        ask()
    }
}

/** The button that asks the AI, and [sends]: what goes to which company, with how many are left today. */
@Composable
internal fun AskAi(label: String, ai: AiDto?, enabled: Boolean, asking: Boolean, @StringRes sends: Int, onAsk: () -> Unit) {
    if (ai == null) {
        Text(stringResource(R.string.finance_ai_none), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    PrimaryButton(label, onClick = onAsk, enabled = enabled && ai.left > 0, loading = asking)
    Text(
        when {
            asking -> stringResource(R.string.finance_asking)
            ai.left == 0 -> stringResource(R.string.finance_ai_limit)
            else -> stringResource(sends, ai.company, ai.left)
        },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** The way to the loans (D-42): no amounts here, as this screen is also shown to others. */
@Composable
private fun LoansLink(onOpen: () -> Unit) {
    Surface(shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerLowest, onClick = onOpen, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = Spacing.xl, vertical = Spacing.lg), verticalAlignment = Alignment.CenterVertically) {
            Text("🏁", fontSize = 26.sp, modifier = Modifier.clearAndSetSemantics { })
            Column(Modifier.weight(1f).padding(start = Spacing.md)) {
                Text(stringResource(R.string.loans_title), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.loans_link), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Where the expenses went, largest first. */
@Composable
private fun SpentCard(person: PersonFinanceDto) {
    val sums = person.entries.filter { it.side == EntryKind.EXPENSE }.groupBy { it.category }.mapValues { (_, e) -> e.sumOf { it.amount } }.toList().sortedByDescending { it.second }
    val total = person.month.expense.coerceAtLeast(1)
    val most = sums.firstOrNull()?.second ?: return
    Card {
        Text(stringResource(R.string.finance_spent), style = MaterialTheme.typography.titleMedium)
        sums.forEach { (category, sum) ->
            Column(Modifier.semantics(mergeDescendants = true) { }) {
                Row {
                    Text("${categoryEmoji(category)}  ${categoryName(EntryKind.EXPENSE, category)}", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(stringResource(R.string.finance_spent_line, Money.text(sum), (sum * 100 / total).toInt()), style = MaterialTheme.typography.bodyMedium)
                }
                Bar(sum.toFloat() / most, ExpenseOrange)
            }
        }
    }
}

/** Income and expenses side by side for six months; a tap opens the month. */
@Composable
private fun HistoryCard(history: List<HistoryDto>, onShow: (HistoryDto) -> Unit) {
    val most = history.maxOf { maxOf(it.income, it.expense) }.coerceAtLeast(1)
    Card {
        Text(stringResource(R.string.finance_history), style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.lg)) {
            Legend(stringResource(R.string.finance_income), IncomeGreen)
            Legend(stringResource(R.string.finance_expense), ExpenseOrange)
        }
        Row(Modifier.fillMaxWidth().padding(top = Spacing.sm)) {
            history.forEachIndexed { i, m ->
                val name = YearMonth.parse(m.month).month.getDisplayName(java.time.format.TextStyle.SHORT, Locale.getDefault())
                val spoken = stringResource(R.string.finance_history_spoken, name, Money.text(m.income), Money.text(m.expense), Money.text(m.saved))
                val last = i == history.lastIndex
                Column(
                    Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable(enabled = !last, role = Role.Button) { onShow(m) }.padding(vertical = Spacing.xs)
                        .clearAndSetSemantics { contentDescription = spoken },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val line = MaterialTheme.colorScheme.outlineVariant
                    Canvas(Modifier.fillMaxWidth().height(110.dp)) {
                        val bar = 11.dp.toPx()
                        val gap = 2.dp.toPx()
                        listOf(m.income to IncomeGreen, m.expense to ExpenseOrange).forEachIndexed { side, (sum, color) ->
                            val h = size.height * sum / most
                            val x = size.width / 2 + if (side == 0) -gap / 2 - bar else gap / 2
                            val r = 4.dp.toPx().coerceAtMost(h)
                            if (h > 0f) {
                                // Rounded only at the top: the foot stands on the line.
                                drawRoundRect(color, Offset(x, size.height - h), Size(bar, h), CornerRadius(r, r))
                                drawRect(color, Offset(x, size.height - (h - r).coerceAtLeast(0f)), Size(bar, (h - r).coerceAtLeast(0f)))
                            }
                        }
                        drawLine(line, Offset(0f, size.height), Offset(size.width, size.height), 1.dp.toPx())
                    }
                    Text(name, style = MaterialTheme.typography.bodySmall.copy(fontWeight = if (last) FontWeight.Bold else FontWeight.Normal), modifier = Modifier.padding(top = Spacing.xs))
                    Text(if (m.income + m.expense == 0L) "–" else Money.short(m.saved), style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
            }
        }
        Text(stringResource(R.string.finance_history_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Legend(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(color))
        Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 6.dp))
    }
}

@Composable
internal fun categoryName(kind: EntryKind, category: String): String = stringResource(
    when (category) {
        "salary" -> R.string.finance_c_salary
        "business" -> R.string.finance_c_business
        "freelance" -> R.string.finance_c_freelance
        "interest" -> R.string.finance_c_interest
        "gift" -> R.string.finance_c_gift
        "refund" -> R.string.finance_c_refund
        "food" -> R.string.finance_c_food
        "eatingout" -> R.string.finance_c_eatingout
        "rent" -> R.string.finance_c_rent
        "bills" -> R.string.finance_c_bills
        "travel" -> R.string.finance_c_travel
        "shopping" -> R.string.finance_c_shopping
        "health" -> R.string.finance_c_health
        "education" -> R.string.finance_c_education
        "family" -> R.string.finance_c_family
        "fun" -> R.string.finance_c_fun
        "loan" -> R.string.finance_c_loan
        "bank" -> R.string.finance_c_bank
        "deposit" -> R.string.finance_c_deposit
        "investment" -> R.string.finance_c_investment
        "gold" -> R.string.finance_c_gold
        "emergency" -> R.string.finance_c_emergency
        else -> if (kind == EntryKind.INCOME) R.string.finance_c_other_income else R.string.finance_c_other
    },
)

internal fun categoryEmoji(category: String): String = when (category) {
    "salary" -> "💼"
    "business" -> "🏪"
    "freelance" -> "💻"
    "interest" -> "🏦"
    "gift" -> "🎁"
    "refund" -> "↩️"
    "food" -> "🥦"
    "eatingout" -> "🍽️"
    "rent" -> "🏠"
    "bills" -> "💡"
    "travel" -> "🚌"
    "shopping" -> "🛍️"
    "health" -> "🩺"
    "education" -> "📚"
    "family" -> "👪"
    "fun" -> "🎬"
    "loan" -> "🧾"
    "bank" -> "🏦"
    "deposit" -> "🔒"
    "investment" -> "📈"
    "gold" -> "🪙"
    "emergency" -> "🛟"
    else -> "✳️"
}
