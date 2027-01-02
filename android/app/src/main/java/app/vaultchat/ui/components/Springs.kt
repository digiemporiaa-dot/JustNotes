package app.vaultchat.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * Motion of the UI (owner 2026-11-22: "ultra level ke animation … jaise apple mein … slide ho glass effect
 * ke sath"). Every animation here is a spring, so it can be interrupted and feels physical, and it runs in the
 * layout or draw phase only: nothing recomposes per frame, which keeps it smooth (owner 2026-11-21: no lag).
 */
object Springs {
    /** Letting go of a pressed element: a soft bounce back. */
    val release = spring<Float>(dampingRatio = 0.45f, stiffness = 520f)

    /** Pressing down: fast and without bounce. */
    val press = spring<Float>(dampingRatio = 1f, stiffness = Spring.StiffnessHigh)

    /** Things appearing on screen. */
    val appear = spring<Float>(dampingRatio = 0.78f, stiffness = 260f)
}

/**
 * Fades, lifts and grows an element into place when it first appears, [index] steps after the first, so a list
 * cascades in like on iOS.
 */
@Composable
fun Modifier.staggeredAppear(index: Int): Modifier {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        delay((index * 45L).coerceAtMost(360L))
        progress.animateTo(1f, Springs.appear)
    }
    return graphicsLayer {
        val v = progress.value
        alpha = v.coerceIn(0f, 1f)
        translationY = (1f - v) * 22.dp.toPx()
        val scale = 0.95f + 0.05f * v
        scaleX = scale
        scaleY = scale
    }
}

/** A short spring "pop" each time [key] changes after the first time, for counts and badges. */
@Composable
fun Modifier.popOnChange(key: Any?): Modifier {
    val scale = remember { Animatable(1f) }
    var first by remember { mutableStateOf(true) }
    LaunchedEffect(key) {
        if (first) {
            first = false
        } else {
            scale.snapTo(1.28f)
            scale.animateTo(1f, Springs.release)
        }
    }
    return graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
}
