package app.vaultchat.ui.game

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import app.vaultchat.R
import app.vaultchat.data.game.GameApi
import app.vaultchat.domain.game.GameInfo
import app.vaultchat.domain.game.GameKind
import app.vaultchat.domain.game.GameResult
import app.vaultchat.domain.game.GameStatus
import app.vaultchat.domain.realtime.RealtimeSignal
import app.vaultchat.domain.realtime.RealtimeSignals
import app.vaultchat.domain.realtime.pollWithSignals
import kotlinx.coroutines.launch

/**
 * A game invite (D-33, Arrow Duel or Jet Duel) while the chats are open: "X challenges you" with Play or Not now. Only on the chat
 * screens, never over the notes, so the game stays as hidden as the chats.
 */
@Composable
fun GameInviteWatcher(api: GameApi, signals: RealtimeSignals, enabled: Boolean, onPlay: (GameInfo) -> Unit) {
    var invite by remember { mutableStateOf<GameInfo?>(null) }
    val answered = remember { mutableSetOf<String>() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(enabled) {
        if (!enabled) {
            invite = null
            return@LaunchedEffect
        }
        pollWithSignals(signals, { it is RealtimeSignal.GameChanged }, pollMs = 5_000, signalledPollMs = 30_000) {
            (api.mine() as? GameResult.Ok)?.value?.let { games ->
                invite = games.firstOrNull { it.status == GameStatus.INVITED && !it.invitedByYou && it.id !in answered }
            }
            true
        }
    }
    val shown = invite ?: return
    AlertDialog(
        onDismissRequest = { },
        title = { Text(stringResource(if (shown.kind == GameKind.ARROW) R.string.arrow_duel_title else R.string.game_title)) },
        text = { Text(stringResource(if (shown.kind == GameKind.ARROW) R.string.arrow_duel_invited else R.string.game_invited, shown.peerUsername)) },
        confirmButton = {
            TextButton(onClick = {
                answered += shown.id
                invite = null
                onPlay(shown)
            }) { Text(stringResource(R.string.game_play)) }
        },
        dismissButton = {
            TextButton(onClick = {
                answered += shown.id
                invite = null
                scope.launch { api.leave(shown.id) }
            }) { Text(stringResource(R.string.game_not_now)) }
        },
    )
}
