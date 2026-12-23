package app.vaultchat.domain.realtime

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** "Something changed" signals from the server (docs/14 §10). IDs only: details are re-read over the API. */
sealed interface RealtimeSignal {
    data class ChatChanged(val conversationId: String) : RealtimeSignal
    /** The other person is typing in this conversation right now. */
    data class ChatTyping(val conversationId: String) : RealtimeSignal
    data class CallChanged(val callId: String) : RealtimeSignal
    /** A snap was sent to or opened by this user (D-27). */
    data class SnapChanged(val connectionId: String) : RealtimeSignal
    /** A pairing request was made, answered, withdrawn or superseded. */
    data class ConnectionChanged(val requestId: String) : RealtimeSignal
    /** A note this user can see was written, changed, deleted or got a line (live notes, owner 2026-11-26). */
    data class NotesChanged(val noteId: String) : RealtimeSignal
    /** Water or medicine reminders (D-37) of this user or a connected person changed. */
    data object WellnessChanged : RealtimeSignal

    /** Someone's month changed (D-39): the user's own on another phone, or a connected person's. */
    data object FinanceChanged : RealtimeSignal
    /** A game (Arrow Duel or Jet Duel, D-33) on this connection was offered, accepted, declined, left or finished. */
    data class GameChanged(val connectionId: String) : RealtimeSignal

    /** Party/Date/Gift buckets (D-34) on this connection changed: re-read them. */
    data class TreatChanged(val connectionId: String) : RealtimeSignal
    /** Jet Duel (D-33): the other player's place, speed, aim and flags (flying, rifle, on the ground). */
    data class GameMove(val gameId: String, val x: Double, val y: Double, val vx: Double, val vy: Double, val aim: Double, val f: Int) : RealtimeSignal
    /** Jet Duel: the other player fired a [weapon] from ([x], [y]) at [angle] radians. */
    data class GameFire(val gameId: String, val seq: Int, val x: Double, val y: Double, val angle: Double, val weapon: String) : RealtimeSignal
    /**
     * Arrow Duel: the other archer shot arrow [seq] with launch velocity ([vx], [vy]) from ([x], [y]) (null from an
     * older phone, whose archer never moves); [kind] is the arrow.
     */
    data class GameShot(
        val gameId: String,
        val seq: Int,
        val vx: Double,
        val vy: Double,
        val kind: String = "normal",
        val x: Double? = null,
        val y: Double? = null,
    ) : RealtimeSignal
    /**
     * Shot [seq] hit [target] ("you": this user; "peer": the other person, by this user's shot) in [part]; [hp] and
     * [lives] are what the hit player has left. Jet Duel tells both phones ([weapon] "pistol" or "rifle"); Arrow Duel
     * tells only the one hit ([weapon] "bow", [kind] the arrow, an ice arrow freezes the bow).
     */
    data class GameHit(
        val gameId: String,
        val seq: Int,
        val part: String,
        val hp: Int,
        val lives: Int,
        val weapon: String,
        val target: String,
        val kind: String = "normal",
    ) : RealtimeSignal
}

interface RealtimeSignals {
    val signals: Flow<RealtimeSignal>

    /** While true, screens can poll slowly: changes arrive as signals. */
    val connected: StateFlow<Boolean>
}

/**
 * Runs [check] now, then again at once on each signal that [matches], or after [pollMs] — or the
 * slower [signalledPollMs] while signals are connected, since polling is then only a fallback.
 * Stops when [check] returns false or the caller's coroutine is cancelled.
 */
suspend fun pollWithSignals(
    signals: RealtimeSignals?,
    matches: (RealtimeSignal) -> Boolean,
    pollMs: Long,
    signalledPollMs: Long,
    check: suspend () -> Boolean,
) = coroutineScope {
    val wake = Channel<Unit>(Channel.CONFLATED)
    val listener = signals?.let { live -> launch { live.signals.collect { if (matches(it)) wake.trySend(Unit) } } }
    while (check()) {
        val waitMs = if (signals?.connected?.value == true) signalledPollMs else pollMs
        withTimeoutOrNull(waitMs) { wake.receive() }
    }
    listener?.cancel()
}
