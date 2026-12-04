package app.vaultchat.ui.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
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
import app.vaultchat.ui.theme.VaultGreen

/** The tabs of the bottom menu (owner, 2026-11-19): Chat (the default), Camera, Map. */
enum class BottomTab { CHAT, CAMERA, MAP }

/**
 * The bottom menu (owner 2026-12-04, after a reference screenshot): a floating dark-green pill with Map · Chat ·
 * Camera as icon + label; the open tab is a raised light-green circle holding its icon (the reference's orange circle,
 * in the app's greens). A red count on Chat shows the chats with something new. The camera is also reached by swiping
 * right on the chat list.
 */
@Composable
fun VaultBottomBar(selected: BottomTab, onChat: () -> Unit, onCamera: () -> Unit, onMap: () -> Unit, chatBadge: Int = 0) {
    val haptics = LocalHapticFeedback.current
    fun go(tab: BottomTab, action: () -> Unit) {
        if (tab == selected) return
        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        action()
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 10.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(68.dp)
                .shadow(10.dp, RoundedCornerShape(50), clip = false)
                .clip(RoundedCornerShape(50))
                .background(VaultGreen.Deep)
                .padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Tab(AppIcons.Map, stringResource(R.string.tab_map), selected == BottomTab.MAP, Modifier.weight(1f)) { go(BottomTab.MAP, onMap) }
            Tab(AppIcons.Chat, stringResource(R.string.tab_chat), selected == BottomTab.CHAT, Modifier.weight(1f), badge = chatBadge) { go(BottomTab.CHAT, onChat) }
            Tab(AppIcons.PhotoCamera, stringResource(R.string.tab_camera), selected == BottomTab.CAMERA, Modifier.weight(1f)) { go(BottomTab.CAMERA, onCamera) }
        }
    }
}

/** One tab: icon over label, or, when open, a light-green circle with the icon. Optional red count at its top right. */
@Composable
private fun Tab(icon: ImageVector, label: String, isSelected: Boolean, modifier: Modifier, badge: Int = 0, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val circle by animateDpAsState(if (isSelected) 58.dp else 0.dp, spring(dampingRatio = 0.6f, stiffness = 500f), label = "tabCircle")
    val tint by animateColorAsState(if (isSelected) VaultGreen.Deepest else VaultGreen.Mint.copy(alpha = 0.72f), label = "tabIcon")
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxHeight()
            .pressScale(interaction, 0.9f)
            .semantics { selected = isSelected }
            .clickable(interactionSource = interaction, indication = null, role = Role.Tab, onClickLabel = label, onClick = onClick),
    ) {
        if (circle > 0.dp) {
            Box(
                Modifier
                    .size(circle)
                    .shadow(12.dp, CircleShape, ambientColor = VaultGreen.Sage, spotColor = VaultGreen.Sage)
                    .clip(CircleShape)
                    .background(VaultGreen.Sage),
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(if (isSelected) 28.dp else 24.dp))
            AnimatedVisibility(visible = !isSelected, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                Text(
                    label,
                    color = VaultGreen.Mint.copy(alpha = 0.72f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
        }
        if (badge > 0) {
            Text(
                if (badge > 99) "99+" else badge.toString(),
                color = Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .offset(x = 16.dp, y = 6.dp)
                    .clip(RoundedCornerShape(50))
                    .background(SnapStyle.Red)
                    .padding(horizontal = 6.dp, vertical = 1.dp),
            )
        }
    }
}
