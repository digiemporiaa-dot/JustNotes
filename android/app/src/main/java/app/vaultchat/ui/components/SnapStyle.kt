package app.vaultchat.ui.components

import androidx.compose.ui.graphics.Color

/**
 * Snapchat-like accents for the chat list, the bottom bar and the snap "Send to" screen (owner 2026-12-04, from
 * Snapchat screenshots: "essi UI chahiye"). Only the look follows Snapchat; the features stay those of D-21/D-27
 * (connected people only, no stories, no posting to the map, no user search).
 */
object SnapStyle {
    /** Chats, the send bar and a ticked person. */
    val Blue = Color(0xFF0FADFF)

    /** A waiting snap. */
    val Red = Color(0xFFF23C57)

    /** The "connect" button in the header. */
    val Yellow = Color(0xFFFFFC00)

    /** Text and icons on [Yellow]. */
    val OnYellow = Color(0xFF111111)
}
