package app.vaultchat.domain.game

enum class GameStatus { INVITED, PLAYING, OVER }

/** The two games (D-33): archery and guns with jetpacks; [wire] is the name the server uses. */
enum class GameKind(val wire: String) {
    ARROW("arrow"),
    JET("jet");

    companion object {
        /** Anything unknown is a Jet Duel, the only game of the app before 2026-12-06. */
        fun fromWire(value: String?): GameKind = entries.firstOrNull { it.wire == value } ?: JET
    }
}

/** A game as the server describes it to this user (docs/14 §13). */
data class GameInfo(
    val id: String,
    val connectionId: String,
    val status: GameStatus,
    val invitedByYou: Boolean,
    val seed: Int,
    val yourHp: Int,
    val peerHp: Int,
    val peerUsername: String,
    /** Lives each has left (10 at the start, owner 2026-12-04); health at 0 costs one and refills. */
    val yourLives: Int = LIVES,
    val peerLives: Int = LIVES,
    /** True: you won; false: they won; null: running, or ended without a winner (a draw too). */
    val youWon: Boolean?,
    /** Arrows each has left in an Arrow Duel (100 at the start); 0 in a Jet Duel. */
    val yourArrows: Int = 0,
    val peerArrows: Int = 0,
    /** "won", "time", "arrows", "left", "declined", "cancelled", "expired", "idle", or null. */
    val endReason: String?,
    /** What the loser owes the winner (D-34): "party", "date", "gift" or "empty"; null otherwise. */
    val treat: String? = null,
    /** Which of the two games this is (owner 2026-12-06: Arrow Duel and Jet Duel side by side). */
    val kind: GameKind = GameKind.JET,
) {
    companion object {
        /** Lives per player per game (the server's GAME.livesPerPlayer). */
        const val LIVES = 10

        /** Arrows per player in an Arrow Duel (the server's ARROW_GAME.arrowsPerPlayer). */
        const val ARROWS = 100
    }
}

sealed interface GameResult<out T> {
    data class Ok<T>(val value: T) : GameResult<T>
    /** [code]: the API error code, null for no connection. */
    data class Failed(val code: String?) : GameResult<Nothing>
}

/** The server side of the game (backend/src/routes/games.ts): inviting, accepting and leaving. */
interface GameRepository {
    suspend fun current(connectionId: String): GameResult<GameInfo?>
    suspend fun invite(connectionId: String, kind: GameKind): GameResult<GameInfo>
    suspend fun accept(gameId: String): GameResult<GameInfo>
    suspend fun leave(gameId: String): GameResult<GameInfo>
}

/** Sends this phone's game frames over the live connection (docs/14 §10); false when it is not connected. */
fun interface GameLink {
    fun send(type: String, data: Map<String, Any>): Boolean
}

enum class DuelPhase { LOADING, WAITING_FOR_PEER, INVITED, COUNTDOWN, PLAYING, OVER, FAILED }
