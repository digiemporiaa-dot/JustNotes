package app.vaultchat.ui.home

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vaultchat.R
import app.vaultchat.ui.components.AppIcons
import app.vaultchat.ui.components.SnapStyle
import app.vaultchat.ui.components.pressScale

/** The tabs of the bottom menu (owner, 2026-11-19): Chat (the default), Camera, Map. */
enum class BottomTab { CHAT, CAMERA, MAP }

/**
 * The bottom menu in Snapchat's style (owner 2026-12-04, from a Snapchat screenshot; was a Google Messages-like bar):
 * icons only, Map · Chat · Camera, the open tab darker and a little larger, a red count on Chat for the chats with
 * something new. The camera is also reached by swiping right on the chat list.
 */
@Composable
fun VaultBottomBar(selected: BottomTab, onChat: () -> Unit, onCamera: () -> Unit, onMap: () -> Unit, chatBadge: Int = 0) {
    val colors = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    fun go(tab: BottomTab, action: () -> Unit) {
        if (tab == selected) return
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        action()
    }
    Column(modifier = Modifier.fillMaxWidth().background(colors.surface)) {
        HorizontalDivider(thickness = 0.5.dp, color = colors.outlineVariant)
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 24.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Tab(AppIcons.Map, stringResource(R.string.tab_map), selected == BottomTab.MAP) { go(BottomTab.MAP, onMap) }
            Tab(AppIcons.Chat, stringResource(R.string.tab_chat), selected == BottomTab.CHAT, badge = chatBadge) { go(BottomTab.CHAT, onChat) }
            Tab(AppIcons.PhotoCamera, stringResource(R.string.tab_camera), selected == BottomTab.CAMERA) { go(BottomTab.CAMERA, onCamera) }
        }
    }
}

/** One icon of the bar, with an optional red count at its top right. */
@Composable
private fun Tab(icon: ImageVector, label: String, isSelected: Boolean, badge: Int = 0, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tint by animateColorAsState(if (isSelected) colors.onSurface else colors.onSurfaceVariant.copy(alpha = 0.8f), label = "tabIcon")
    val interaction = remember { MutableInteractionSource() }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(56.dp)
            .pressScale(interaction, 0.88f)
            .clip(CircleShape)
            .semantics { selected = isSelected }
            .clickable(interactionSource = interaction, indication = ripple(bounded = true), role = Role.Tab, onClickLabel = label, onClick = onClick),
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(if (isSelected) 30.dp else 27.dp))
        if (badge > 0) {
            Text(
                if (badge > 99) "99+" else badge.toString(),
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = (-2).dp, y = 6.dp)
                    .clip(RoundedCornerShape(50))
                    .background(SnapStyle.Red)
                    .padding(horizontal = 6.dp, vertical = 1.dp),
            )
        }
    }
}
