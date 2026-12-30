package app.vaultchat.platform

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry

/**
 * The lifecycle the app's screens follow. It is the activity's own, except while the small call window is all that is shown
 * ([held]): Android calls the activity started then, but nobody sees the screens. They are told that the app was left, so the
 * chats lock, messages do not count as seen and the chat is not kept open.
 */
class HeldLifecycle(private val parent: Lifecycle, private val registryFor: (LifecycleOwner) -> LifecycleRegistry = { LifecycleRegistry(it) }) : LifecycleOwner {
    private val registry by lazy { registryFor(this) }
    override val lifecycle: Lifecycle get() = registry

    var held: Boolean = false
        set(value) {
            field = value
            follow()
        }

    init {
        parent.addObserver(LifecycleEventObserver { _, _ -> follow() })
    }

    private fun follow() {
        val state = if (held) minOf(parent.currentState, Lifecycle.State.CREATED) else parent.currentState
        // A registry that never started cannot be destroyed.
        if (state == registry.currentState || (state == Lifecycle.State.DESTROYED && registry.currentState == Lifecycle.State.INITIALIZED)) return
        registry.currentState = state
    }
}
