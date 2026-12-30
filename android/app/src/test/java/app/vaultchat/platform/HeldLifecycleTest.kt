package app.vaultchat.platform

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import org.junit.Assert.assertEquals
import org.junit.Test

class HeldLifecycleTest {
    private class Owner : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle get() = registry
    }

    private val activity = Owner()
    private val screens = HeldLifecycle(activity.registry) { LifecycleRegistry.createUnsafe(it) }
    private val seen = mutableListOf<Lifecycle.Event>().also { list -> screens.lifecycle.addObserver(LifecycleEventObserver { _, e -> list += e }) }

    @Test
    fun `the small call window counts as leaving the app, and enlarging it as coming back`() {
        activity.registry.currentState = Lifecycle.State.RESUMED
        assertEquals(Lifecycle.State.RESUMED, screens.lifecycle.currentState)
        seen.clear()
        // Android only pauses the activity for picture-in-picture.
        activity.registry.currentState = Lifecycle.State.STARTED
        screens.held = true
        assertEquals(listOf(Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP), seen)
        // The screen goes off and on: still away.
        activity.registry.currentState = Lifecycle.State.CREATED
        activity.registry.currentState = Lifecycle.State.STARTED
        assertEquals(Lifecycle.State.CREATED, screens.lifecycle.currentState)
        seen.clear()
        screens.held = false
        activity.registry.currentState = Lifecycle.State.RESUMED
        assertEquals(listOf(Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME), seen)
    }

    @Test
    fun `closing the window never looks like a return`() {
        activity.registry.currentState = Lifecycle.State.STARTED
        screens.held = true
        seen.clear()
        activity.registry.currentState = Lifecycle.State.CREATED
        screens.held = false
        assertEquals(emptyList<Lifecycle.Event>(), seen)
        activity.registry.currentState = Lifecycle.State.DESTROYED
        assertEquals(Lifecycle.State.DESTROYED, screens.lifecycle.currentState)
    }
}
