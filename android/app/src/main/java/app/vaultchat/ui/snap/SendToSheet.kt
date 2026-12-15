package app.vaultchat.ui.snap

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.platform.LocalView
import androidx.compose.runtime.SideEffect
import androidx.core.view.WindowCompat
import app.vaultchat.R
import app.vaultchat.domain.connection.Connection
import app.vaultchat.ui.components.InitialsAvatar
import app.vaultchat.ui.components.SnapStyle

/**
 * "Send to…" after taking a snap, full screen in Snapchat's layout (owner 2026-12-04, from a Snapchat screenshot):
 * a search box that filters this user's own people, "Best Friends" (people with a snap streak, two per row, with
 * Select All), "Recents" (everyone else, most recent chat first), and a green send bar once someone is ticked.
 * Only the people this user is paired with appear; there are no stories, no posting to the map and no user search
 * (D-21, D-27).
 */
@Composable
internal fun SendToSheet(people: List<Connection>, preselect: String?, onSend: (List<Connection>) -> Unit, onDismiss: () -> Unit) {
    var chosen by remember { mutableStateOf(setOfNotNull(preselect)) }
    var query by remember { mutableStateOf("") }
    fun toggle(p: Connection) {
        chosen = if (p.id in chosen) chosen - p.id else chosen + p.id
    }
    fun toggleAll(group: List<Connection>) {
        val ids = group.map { it.id }.toSet()
        chosen = if (chosen.containsAll(ids)) chosen - ids else chosen + ids
    }

    // The app's own window knows its bars even where the dialog window is not told about them; the larger of the two
    // is used below, so the list and the send bar stay clear of the status bar and the navigation buttons either way.
    val appTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val appBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    // Edge to edge (owner 2026-12-04: the send bar went under the phone's navigation buttons): the dialog window then
    // reports the status and navigation bars to Compose, and the padding below keeps the list and the send bar clear of
    // them. With the window fitting itself, some phones still drew it under the buttons but reported no bars.
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        // Dark status-bar and navigation-bar icons on this light screen.
        val view = LocalView.current
        SideEffect {
            (view.parent as? DialogWindowProvider)?.window?.let { window ->
                WindowCompat.getInsetsController(window, view).apply {
                    isAppearanceLightStatusBars = true
                    isAppearanceLightNavigationBars = true
                }
            }
        }
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(modifier = Modifier.fillMaxSize()) {
                val top = maxOf(appTop, WindowInsets.statusBars.asPaddingValues().calculateTopPadding())
                val bottom = maxOf(appBottom, WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding())
                Column(modifier = Modifier.fillMaxSize().padding(top = top)) {
                    TopBar(query = query, onQuery = { query = it }, onClose = onDismiss)
                    if (people.isEmpty()) {
                        Text(
                            stringResource(R.string.snap_no_people),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(24.dp),
                        )
                    } else {
                        val best = people.filter { it.streak > 0 }.sortedByDescending { it.streak }
                        val recent = (people - best.toSet()).sortedByDescending { it.lastMessageAtEpochMs ?: it.sinceEpochMs }
                        val matches = if (query.isBlank()) {
                            emptyList()
                        } else {
                            people.filter { it.peerUsername.contains(query.trim(), ignoreCase = true) || it.username.contains(query.trim(), ignoreCase = true) }
                        }
                        LazyColumn(
                            modifier = Modifier.weight(1f),
                            // Room under the last row for the send bar.
                            contentPadding = PaddingValues(bottom = 96.dp + bottom),
                        ) {
                            if (query.isNotBlank()) {
                                if (matches.isEmpty()) {
                                    item {
                                        Text(
                                            stringResource(R.string.home_no_matches),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(24.dp),
                                        )
                                    }
                                }
                                items(matches, key = { it.id }) { p -> PersonRow(p, p.id in chosen) { toggle(p) } }
                            } else {
                                if (best.isNotEmpty()) {
                                    item { SectionHeader(stringResource(R.string.snap_best_friends), stringResource(R.string.snap_select_all)) { toggleAll(best) } }
                                    items(best.chunked(2), key = { pair -> pair.first().id }) { pair ->
                                        GridRow(pair, chosen, ::toggle)
                                    }
                                }
                                if (recent.isNotEmpty()) {
                                    item {
                                        // Select All sits on the first section, as in Snapchat.
                                        if (best.isEmpty()) {
                                            SectionHeader(stringResource(R.string.snap_recents), stringResource(R.string.snap_select_all)) { toggleAll(recent) }
                                        } else {
                                            SectionHeader(stringResource(R.string.snap_recents), null) {}
                                        }
                                    }
                                    items(recent, key = { it.id }) { p -> PersonRow(p, p.id in chosen) { toggle(p) } }
                                }
                            }
                        }
                    }
                }
                AnimatedVisibility(
                    visible = chosen.isNotEmpty(),
                    enter = slideInVertically { it } + fadeIn(),
                    exit = slideOutVertically { it } + fadeOut(),
                    modifier = Modifier.align(Alignment.BottomCenter),
                ) {
                    val picked = people.filter { it.id in chosen }
                    SendBar(names = picked.joinToString(", ") { it.peerUsername }, count = picked.size, bottomInset = bottom) { onSend(picked) }
                }
            }
        }
    }
}

/** The down arrow that closes the screen and the grey search pill. */
@Composable
private fun TopBar(query: String, onQuery: (String) -> Unit, onClose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
    ) {
        IconButton(onClick = onClose) {
            Icon(Icons.Filled.KeyboardArrowDown, contentDescription = stringResource(R.string.action_close), modifier = Modifier.size(34.dp))
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .weight(1f)
                .height(46.dp)
                .clip(RoundedCornerShape(50))
                .background(colors.surfaceVariant)
                .padding(horizontal = 14.dp),
        ) {
            Icon(Icons.Filled.Search, contentDescription = null, tint = colors.onSurface, modifier = Modifier.size(24.dp))
            Box(modifier = Modifier.weight(1f).padding(start = 10.dp), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) {
                    Text(stringResource(R.string.snap_send_to), color = colors.onSurfaceVariant, fontSize = 17.sp, maxLines = 1)
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQuery,
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface, fontSize = 17.sp),
                    cursorBrush = SolidColor(SnapStyle.Accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/** A bold section title with an optional grey pill button on the right ("Select All"). */
@Composable
private fun SectionHeader(title: String, action: String?, onAction: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 6.dp),
    ) {
        Text(title, fontWeight = FontWeight.Bold, fontSize = 16.sp, modifier = Modifier.weight(1f))
        if (action != null) {
            Text(
                action,
                fontWeight = FontWeight.SemiBold,
                fontSize = 15.sp,
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable(role = Role.Button, onClick = onAction)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
    }
}

/** Two "Best Friends" side by side, with a thin line between them and under them. */
@Composable
private fun GridRow(pair: List<Connection>, chosen: Set<String>, onToggle: (Connection) -> Unit) {
    val line = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
    Column {
        Row(modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(horizontal = 8.dp)) {
            val first = pair[0]
            GridCell(first, first.id in chosen, Modifier.weight(1f)) { onToggle(first) }
            Box(modifier = Modifier.width(1.dp).fillMaxHeight().background(line))
            val second = pair.getOrNull(1)
            if (second != null) {
                GridCell(second, second.id in chosen, Modifier.weight(1f)) { onToggle(second) }
            } else {
                Spacer(modifier = Modifier.weight(1f))
            }
        }
        HorizontalDivider(thickness = 1.dp, color = line, modifier = Modifier.padding(horizontal = 16.dp))
    }
}

@Composable
private fun GridCell(person: Connection, picked: Boolean, modifier: Modifier, onToggle: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .toggleable(value = picked, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(horizontal = 8.dp, vertical = 12.dp),
    ) {
        InitialsAvatar(person.peerUsername, size = 46.dp, avatar = person.peerAvatar)
        Column(modifier = Modifier.weight(1f).padding(start = 10.dp, end = 6.dp)) {
            Text(person.peerUsername, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            StreakText(person.streak)
        }
        TickCircle(picked)
    }
}

/** One person on a full-width row (Recents and search results). */
@Composable
private fun PersonRow(person: Connection, picked: Boolean, onToggle: () -> Unit) {
    Column {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(value = picked, role = Role.Checkbox, onValueChange = { onToggle() })
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            InitialsAvatar(person.peerUsername, size = 46.dp, avatar = person.peerAvatar)
            Text(
                person.peerUsername,
                fontSize = 18.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 14.dp),
            )
            if (person.streak > 0) StreakText(person.streak, Modifier.padding(end = 10.dp))
            TickCircle(picked)
        }
        HorizontalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    }
}

/** Snapchat's round tick: an empty grey ring, or a green disc with a white check. */
@Composable
private fun TickCircle(picked: Boolean) {
    val fill by animateColorAsState(if (picked) SnapStyle.Accent else Color.Transparent, label = "tick")
    val ring = if (picked) Modifier else Modifier.border(1.5.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f), CircleShape)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(28.dp).clip(CircleShape).background(fill).then(ring),
    ) {
        if (picked) Icon(Icons.Filled.Check, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
    }
}

/** The green bar with the chosen names and the round send button. */
@Composable
private fun SendBar(names: String, count: Int, bottomInset: Dp, onSend: () -> Unit) {
    val label = stringResource(R.string.snap_send_count, count)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .background(SnapStyle.Accent)
            // Above the phone's own navigation buttons (owner 2026-12-04: the send button went under them).
            .padding(bottom = bottomInset)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onSend)
            .padding(start = 18.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
    ) {
        Text(
            names,
            color = Color.White,
            fontWeight = FontWeight.Bold,
            fontSize = 16.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(end = 12.dp),
        )
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(48.dp).clip(CircleShape).background(Color.White)) {
            Icon(Icons.AutoMirrored.Filled.Send, contentDescription = label, tint = SnapStyle.Accent, modifier = Modifier.size(24.dp))
        }
    }
}

/** "🔥 12", read by TalkBack as "12 day streak" rather than "fire 12" (UI/UX audit 2026-12-13). */
@Composable
private fun StreakText(days: Int, modifier: Modifier = Modifier) {
    val label = pluralStringResource(R.plurals.snap_streak_days, days, days)
    Text("🔥 $days", fontSize = 13.sp, maxLines = 1, modifier = modifier.semantics { contentDescription = label })
}
