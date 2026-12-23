package app.vaultchat.ui.finance

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.vaultchat.R
import app.vaultchat.domain.finance.Expected
import app.vaultchat.domain.finance.Money
import app.vaultchat.ui.theme.Spacing
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The month as noted, or what is still expected (owner 2026-12-23). */
@Composable
internal fun FinanceTabs(expected: Boolean, onExpected: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().clip(CircleShape).background(colors.surfaceContainerHigh).padding(Spacing.xs).selectableGroup()) {
        listOf(false to R.string.finance_tab_month, true to R.string.finance_tab_expected).forEach { (value, name) ->
            val selected = value == expected
            Box(
                Modifier.weight(1f).clip(CircleShape).background(if (selected) colors.primary else Color.Transparent)
                    .selectable(selected = selected, role = Role.Tab, onClick = { onExpected(value) }).heightIn(min = 48.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(name), style = MaterialTheme.typography.labelLarge, color = if (selected) colors.onPrimary else colors.onSurfaceVariant)
            }
        }
    }
}

/** The EMIs of a month and their sum first (owner 2026-12-23), then what it will probably cost in all; [now] is the month in progress. */
@Composable
internal fun ExpectedCard(e: Expected, now: Boolean) {
    val soft = MaterialTheme.colorScheme.onSurfaceVariant
    Card {
        Text(e.month.format(DateTimeFormatter.ofPattern("LLLL yyyy", Locale.getDefault())), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(if (now) R.string.finance_expected_emis_now else R.string.finance_expected_emis), style = MaterialTheme.typography.bodyMedium, color = soft)
        AmountText(e.emiTotal, MaterialTheme.typography.headlineMedium)
        e.emis.forEach { BalanceLine(stringResource(R.string.finance_expected_emi, it.name, dayText(it.day)), Money.text(it.amount)) }
        if (e.emis.isEmpty()) Text(stringResource(if (now) R.string.finance_expected_no_emi_now else R.string.finance_expected_no_emi), style = MaterialTheme.typography.bodyMedium, color = soft)
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        BalanceLine(stringResource(if (now) R.string.finance_expected_spent else R.string.finance_expected_usual), Money.text(e.other))
        BalanceLine(stringResource(R.string.finance_expected_total), Money.text(e.total), strong = true)
        val income = e.income ?: return@Card
        val left = e.left ?: return@Card
        BalanceLine(stringResource(R.string.finance_income), Money.text(income))
        BalanceLine(stringResource(if (left < 0) R.string.loans_short else R.string.loans_left_over), Money.text(kotlin.math.abs(left)), strong = true)
    }
}
