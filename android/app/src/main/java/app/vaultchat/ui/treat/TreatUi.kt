package app.vaultchat.ui.treat

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.vaultchat.R
import app.vaultchat.domain.treat.TreatCounts
import app.vaultchat.domain.treat.TreatKind
import app.vaultchat.ui.components.AppIcons

/** Each bucket's colour and icon (D-34). */
object TreatStyle {
    fun color(kind: TreatKind): Color = when (kind) {
        TreatKind.PARTY -> Color(0xFFFF8A3D)
        TreatKind.DATE -> Color(0xFFFF4F8B)
        TreatKind.GIFT -> Color(0xFF9B6BFF)
    }

    fun icon(kind: TreatKind): ImageVector = when (kind) {
        TreatKind.PARTY -> AppIcons.Celebration
        TreatKind.DATE -> AppIcons.Heart
        TreatKind.GIFT -> AppIcons.Gift
    }

    fun name(kind: TreatKind): Int = when (kind) {
        TreatKind.PARTY -> R.string.treat_party
        TreatKind.DATE -> R.string.treat_date
        TreatKind.GIFT -> R.string.treat_gift
    }
}

/**
 * The three buckets as small coloured pills, "done/total" each: on the chat list next to the streak and under the
 * chat's header.
 */
@Composable
fun TreatBadges(counts: TreatCounts, modifier: Modifier = Modifier, large: Boolean = false) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(if (large) 8.dp else 5.dp), verticalAlignment = Alignment.CenterVertically) {
        for (kind in TreatKind.entries) {
            val bucket = counts.of(kind)
            val color = TreatStyle.color(kind)
            val name = stringResource(TreatStyle.name(kind))
            val label = stringResource(R.string.treat_badge_description, name, bucket.done, bucket.total)
            Row(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .background(color.copy(alpha = 0.16f))
                    .padding(horizontal = if (large) 10.dp else 6.dp, vertical = if (large) 5.dp else 2.dp)
                    .semantics { contentDescription = label },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (large) 5.dp else 3.dp),
            ) {
                Icon(TreatStyle.icon(kind), contentDescription = null, tint = color, modifier = Modifier.size(if (large) 16.dp else 12.dp))
                Text(
                    "${bucket.done}/${bucket.total}",
                    color = color,
                    fontSize = if (large) 13.sp else 11.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                )
            }
        }
    }
}
