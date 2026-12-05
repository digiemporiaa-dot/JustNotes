package app.vaultchat.data.game

import app.vaultchat.data.auth.AuthorizedCaller
import app.vaultchat.data.auth.EmptyBody
import app.vaultchat.data.network.ApiResult
import app.vaultchat.data.network.HttpJson
import app.vaultchat.domain.game.GameInfo
import app.vaultchat.domain.game.GameRepository
import app.vaultchat.domain.game.GameResult
import app.vaultchat.domain.game.GameStatus
import kotlinx.serialization.Serializable

@Serializable
data class GameDto(
    val id: String,
    val connectionId: String,
    val state: String,
    val invitedByYou: Boolean,
    val seed: Int,
    val yourHp: Int,
    val peerHp: Int,
    /** A server from before lives (owner 2026-12-04) sends none: one life, as it was then. */
    val yourLives: Int = 1,
    val peerLives: Int = 1,
    val peerUsername: String,
    val winner: String? = null,
    val endReason: String? = null,
    val treat: String? = null,
    val startsAt: String? = null,
    val endsAt: String? = null,
)

@Serializable
data class CurrentGameDto(val game: GameDto? = null)

@Serializable
data class GamesDto(val games: List<GameDto>)

/** Jet Duel (Arrow Duel, D-33) over the API, docs/14 §13: invites and results; play itself goes over the socket. */
class GameApi(private val http: HttpJson, private val caller: AuthorizedCaller) : GameRepository {
    /** Offered or running games on any connection (checked when the app opens, to show an invite). */
    suspend fun mine(): GameResult<List<GameInfo>> =
        caller.call { http.get("api/v1/games", GamesDto.serializer(), it) }.map { dto -> dto.games.map { it.toInfo() } }

    override suspend fun current(connectionId: String): GameResult<GameInfo?> =
        caller.call { http.get("api/v1/connections/$connectionId/game", CurrentGameDto.serializer(), it) }.map { it.game?.toInfo() }

    override suspend fun invite(connectionId: String): GameResult<GameInfo> =
        caller.call { http.post("api/v1/connections/$connectionId/game", EmptyBody(), EmptyBody.serializer(), GameDto.serializer(), it) }.map { it.toInfo() }

    override suspend fun accept(gameId: String): GameResult<GameInfo> =
        caller.call { http.post("api/v1/games/$gameId/accept", EmptyBody(), EmptyBody.serializer(), GameDto.serializer(), it) }.map { it.toInfo() }

    override suspend fun leave(gameId: String): GameResult<GameInfo> =
        caller.call { http.post("api/v1/games/$gameId/leave", EmptyBody(), EmptyBody.serializer(), GameDto.serializer(), it) }.map { it.toInfo() }
}

private fun GameDto.toInfo() = GameInfo(
    id = id,
    connectionId = connectionId,
    status = when (state) {
        "invited" -> GameStatus.INVITED
        "playing" -> GameStatus.PLAYING
        else -> GameStatus.OVER
    },
    invitedByYou = invitedByYou,
    seed = seed,
    yourHp = yourHp,
    peerHp = peerHp,
    peerUsername = peerUsername,
    yourLives = yourLives,
    peerLives = peerLives,
    youWon = when (winner) {
        "you" -> true
        "peer" -> false
        else -> null
    },
    endReason = endReason,
    treat = treat,
)

private inline fun <T, R> ApiResult<T>.map(transform: (T) -> R): GameResult<R> = when (this) {
    is ApiResult.Ok -> GameResult.Ok(transform(value))
    is ApiResult.HttpError -> GameResult.Failed(code)
    ApiResult.NetworkError -> GameResult.Failed(null)
}
