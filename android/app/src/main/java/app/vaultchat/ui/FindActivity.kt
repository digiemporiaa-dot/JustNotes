package app.vaultchat.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper

/** The activity a composable is shown in, through the wrappers Android and Compose put around it; null outside one. */
internal tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
