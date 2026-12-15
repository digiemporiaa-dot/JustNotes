package app.vaultchat.ui.components

import androidx.compose.ui.graphics.Color
import app.vaultchat.ui.theme.VaultGreen

/**
 * Accents for the Snapchat-like chat list, bottom bar and snap "Send to" screen (owner 2026-12-04, from Snapchat
 * screenshots: "essi UI chahiye"). The layout follows Snapchat; the colours stay the owner's green palette (owner
 * 2026-12-04: "green palate ... vhi rakho"). Features stay those of D-21/D-27 (connected people only, no stories, no
 * posting to the map, no user search).
 */
object SnapStyle {
    /** Chats, the send bar and a ticked person. */
    val Accent = VaultGreen.Pine

    /** A waiting snap and the red count on the Chat tab: deep enough that white text on it reads at 4.9:1 (UI/UX audit). */
    val Red = Color(0xFFD32F45)

    /** The "connect" button in the header. */
    val Connect = VaultGreen.Sage

    /** Text and icons on [Connect]. */
    val OnConnect = VaultGreen.Deepest
}
