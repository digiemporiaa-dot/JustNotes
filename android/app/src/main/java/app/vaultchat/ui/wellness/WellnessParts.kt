package app.vaultchat.ui.wellness

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.format.DateFormat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import app.vaultchat.R
import app.vaultchat.VaultChatApplication
import app.vaultchat.data.wellness.PersonWellnessDto
import app.vaultchat.domain.permissions.AppPermission
import app.vaultchat.domain.permissions.PermissionStatus
import app.vaultchat.domain.wellness.ClockTimes
import app.vaultchat.domain.wellness.OwnWellness
import app.vaultchat.domain.wellness.ReminderTimes
import app.vaultchat.platform.push.Push
import app.vaultchat.ui.components.BannerKind
import app.vaultchat.ui.components.InitialsAvatar
import app.vaultchat.ui.components.StatusBanner
import app.vaultchat.ui.components.VaultIconButton
import app.vaultchat.ui.permissions.openAppSettings
import app.vaultchat.ui.permissions.rememberPermissionRequest
import app.vaultchat.ui.theme.Spacing
import kotlinx.coroutines.delay
import java.time.LocalDateTime
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.sin

internal val WaterBlue = Color(0xFF1677C8)
internal val HealGreen = Color(0xFF1F8A5B)
internal val SunOrange = Color(0xFFE07A1F)
internal val MoneyPurple = Color(0xFF6A4FB3)

/** Minutes after midnight as the phone writes times (12 or 24 hours). */
internal fun minuteText(context: Context, minute: Int): String {
    val c = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, minute / 60)
        set(Calendar.MINUTE, minute % 60)
    }
    return DateFormat.getTimeFormat(context).format(c.time)
}

/** The time now, read again every 20 s, so "next" and "missed" stay true while a screen is open. */
@Composable
internal fun rememberNow(): LocalDateTime {
    val now by produceState(LocalDateTime.now()) {
        while (true) {
            delay(20_000)
            value = LocalDateTime.now()
        }
    }
    return now
}

/**
 * The cards over the notes (D-37, owner 2026-12-22: on the notes screen): water, filled like a glass to today's share, medicine
 * with its next time, the clock (D-38) with its next alarm, and finance (D-39), which shows no amounts here. They open the modules.
 */
@Composable
fun WellnessCards(own: OwnWellness, onWater: () -> Unit, onMedicine: () -> Unit, onClock: () -> Unit, onFinance: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val now = rememberNow()
    val today = now.toLocalDate()
    val drinks = own.drinksOn(today)
    val slots = own.slots(today)
    val left = slots.count { it.status == null }
    val next = ReminderTimes.nextDose(own, now)
    val late = slots.firstOrNull { it.status == null && it.minute <= now.hour * 60 + now.minute }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            ModuleCard(
                title = stringResource(R.string.water_title),
                line = if (own.waterPlans.isNotEmpty() || drinks > 0) stringResource(R.string.water_short, drinks, own.waterGoal) else stringResource(R.string.wellness_set_up),
                icon = painterResource(R.drawable.ic_water),
                color = WaterBlue,
                fill = (drinks.toFloat() / own.waterGoal).coerceIn(0f, 1f),
                onClick = onWater,
                modifier = Modifier.weight(1f),
            )
            ModuleCard(
                title = stringResource(R.string.medicine_title),
                line = when {
                    own.medicines.isEmpty() -> stringResource(R.string.wellness_set_up)
                    late != null -> stringResource(R.string.medicine_due_short, minuteText(context, late.minute))
                    left == 0 -> stringResource(R.string.medicine_all_done)
                    next != null -> stringResource(R.string.medicine_next_short, minuteText(context, next.minute))
                    else -> stringResource(R.string.medicine_all_done)
                },
                icon = painterResource(R.drawable.ic_medicine),
                color = HealGreen,
                fill = if (slots.isEmpty()) 0f else (slots.size - left).toFloat() / slots.size,
                onClick = onMedicine,
                modifier = Modifier.weight(1f),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            val ring = ClockTimes.next(own.alarms, now)?.at
            ModuleCard(
                title = stringResource(R.string.clock_title),
                line = when {
                    own.alarms.isEmpty() -> stringResource(R.string.wellness_set_up)
                    ring == null -> stringResource(R.string.clock_none_on)
                    else -> minuteText(context, ring.hour * 60 + ring.minute)
                },
                icon = painterResource(R.drawable.ic_alarm),
                color = SunOrange,
                fill = if (ring == null) 0f else 0.34f,
                onClick = onClock,
                modifier = Modifier.weight(1f),
            )
            ModuleCard(
                title = stringResource(R.string.finance_title),
                line = stringResource(R.string.finance_card),
                icon = painterResource(R.drawable.ic_finance),
                color = MoneyPurple,
                fill = 0f,
                onClick = onFinance,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun ModuleCard(title: String, line: String, icon: Painter, color: Color, fill: Float, onClick: () -> Unit, modifier: Modifier) {
    val shape = RoundedCornerShape(20.dp)
    Box(modifier.height(72.dp).clip(shape).background(color.copy(alpha = 0.10f)).clickable(role = Role.Button, onClick = onClick)) {
        // Today's share, rising from the bottom with a still wave on top.
        Canvas(Modifier.fillMaxSize()) {
            if (fill <= 0f) return@Canvas
            val top = size.height * (1f - fill)
            val wave = if (fill >= 1f) 0f else 3.dp.toPx()
            val path = Path().apply {
                moveTo(0f, size.height)
                for (i in 0..24) lineTo(size.width * i / 24f, top + wave * sin(i / 24f * 3f * PI.toFloat()))
                lineTo(size.width, size.height)
                close()
            }
            drawPath(path, Brush.verticalGradient(listOf(color.copy(alpha = 0.22f), color.copy(alpha = 0.34f)), startY = top))
        }
        Row(Modifier.fillMaxSize().padding(horizontal = Spacing.md), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(color), contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(22.dp))
            }
            Spacer(Modifier.width(Spacing.md))
            Column {
                Text(title, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold), color = MaterialTheme.colorScheme.onSurface, maxLines = 1)
                Text(line, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** A module with the 3D body in its dark room. */
@Composable
internal fun BodyStage(body: BodyState, title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}, sheet: @Composable ColumnScope.() -> Unit) {
    ModuleStage(title, onBack, onHeader = { body.header = it }, onCovered = { body.covered = it }, scene = { BodyView(body, it) }, actions = actions, sheet = sheet)
}

/** A module's screen: [scene] filling it, the title over it and [sheet] with the controls at the bottom. */
@Composable
internal fun ModuleStage(
    title: String,
    onBack: () -> Unit,
    /** The shares of the screen under the title and under the sheet, for the scene to keep clear of. */
    onHeader: (Float) -> Unit,
    onCovered: (Float) -> Unit,
    scene: @Composable (Modifier) -> Unit,
    actions: @Composable () -> Unit = {},
    over: @Composable () -> Unit = {},
    sheet: @Composable ColumnScope.() -> Unit,
) {
    LightStatusBarText()
    BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xFF06131C))) {
        val density = LocalDensity.current
        val total = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        onHeader(with(density) { WindowInsets.statusBars.getTop(this) + 44.dp.toPx() } / total)
        scene(Modifier.fillMaxSize())
        Box(Modifier.fillMaxWidth().statusBarsPadding().padding(top = 56.dp)) { over() }
        Row(Modifier.fillMaxWidth().statusBarsPadding().height(56.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            VaultIconButton(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back), onBack, tint = Color.White)
            Spacer(Modifier.width(4.dp))
            Text(title, style = MaterialTheme.typography.titleLarge, color = Color.White, modifier = Modifier.weight(1f).semantics { heading() })
            actions()
        }
        Surface(
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            color = MaterialTheme.colorScheme.background,
            modifier = Modifier.align(Alignment.BottomCenter).widthIn(max = 640.dp).fillMaxWidth().heightIn(max = maxHeight * 0.45f)
                .onSizeChanged { onCovered(it.height / total) },
        ) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = Spacing.xl, vertical = Spacing.xl),
                verticalArrangement = Arrangement.spacedBy(Spacing.md),
                content = sheet,
            )
        }
    }
}

/** White status bar icons over the dark room; dark ones again afterwards. */
@Composable
internal fun LightStatusBarText() {
    val context = LocalContext.current
    DisposableEffect(context) {
        val window = context.findActivity()?.window
        val bars = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        bars?.isAppearanceLightStatusBars = false
        onDispose { bars?.isAppearanceLightStatusBars = true }
    }
}

/** Says so when reminders are on but Android keeps them from showing, with the way to allow them. */
@Composable
internal fun ReminderPermissions(fullScreen: Boolean) {
    val context = LocalContext.current
    val container = remember(context) { (context.applicationContext as VaultChatApplication).container }
    val request = rememberPermissionRequest(AppPermission.NOTIFICATIONS, container.permissionPreferences)
    if (request.status != PermissionStatus.Granted) {
        StatusBanner(
            kind = BannerKind.WARNING,
            title = stringResource(R.string.wellness_notifications_off),
            actionLabel = stringResource(R.string.wellness_allow),
            onAction = { if (request.status == PermissionStatus.PermanentlyDenied) openAppSettings(context) else request.request() },
        )
    } else if (fullScreen && !Push.canUseFullScreenCalls(context)) {
        StatusBanner(
            kind = BannerKind.WARNING,
            title = stringResource(R.string.wellness_full_screen_off),
            actionLabel = stringResource(R.string.wellness_allow),
            onAction = {
                try {
                    context.startActivity(Intent(FULL_SCREEN_SETTINGS, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: ActivityNotFoundException) {
                    context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            },
        )
    }
}

/** Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT (Android 14+). */
private const val FULL_SCREEN_SETTINGS = "android.settings.MANAGE_APP_USE_FULL_SCREEN_INTENT"

internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
internal fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = Spacing.sm).semantics { heading() },
    )
}

/** Who a reminder is for (D-40, owner 2026-12-23): the user, where [me], or one of the people they are connected with. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ForWhom(people: List<PersonWellnessDto>, chosen: String?, me: Boolean, onChoose: (String?) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Text(stringResource(R.string.given_for), style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
            if (me) FilterChip(selected = chosen == null, onClick = { onChoose(null) }, label = { Text(stringResource(R.string.given_me)) })
            people.forEach { p ->
                FilterChip(
                    selected = chosen == p.username,
                    onClick = { onChoose(p.username) },
                    label = { Text(p.name, maxLines = 1) },
                    leadingIcon = { InitialsAvatar(p.name, size = 24.dp, avatar = p.avatar) },
                )
            }
        }
        people.firstOrNull { it.username == chosen }?.let {
            Text(stringResource(R.string.given_private, it.name), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** What was meant for someone else did not reach the server. */
@Composable
internal fun NotGiven() {
    Text(stringResource(R.string.given_failed), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
}
