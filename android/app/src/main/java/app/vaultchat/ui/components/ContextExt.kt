package app.vaultchat.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper

/** The activity behind a Compose context (window flags, brightness, permissions); null if there is none. */
tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
