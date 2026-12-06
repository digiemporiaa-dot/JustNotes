package app.vaultchat.data.game

import app.vaultchat.data.auth.AuthorizedCaller
import app.vaultchat.data.auth.EmptyBody
import app.vaultchat.data.network.ApiResult
import app.vaultchat.data.network.HttpJson
import app.vaultchat.domain.game.GameInfo
import app.vaultchat.domain.game.GameKind
import app.vaultchat.domain.game.GameResult
import app.vaultchat.domain.game.GameStatus
import app.vaultchat.domain.game.arrow.ArrowGameRepository
import app.vaultchat.domain.game.arrow.ArrowKind
import app.vaultchat.domain.game.arrow.HitPart
import app.vaultchat.domain.game.arrow.Vec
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
    /** "arrow" or "jet"; a server from before 2026-12-06 sends none: a Jet Duel. */
    val kind: String = "jet",
    val yourArrows: Int = 0,
    val peerArrows: Int = 0,
    val winner: String? = null,
    val endReason: String? = null,
    val treat: String? = null,
    val startsAt: String? = null,
    val endsAt: String? = null,
)

@Serializable
data class InviteDto(val kind: String)

@Serializable
data class ShotDto(val seq: Int, val vx: Double, val vy: Double, val kind: String, val x: Double, val y: Double)

@Serializable
data class HitDto(val seq: Int, val part: String, val by: String)

@Serializable
data class CurrentGameDto(val game: GameDto? = null)

@Serializable
data class GamesDto(val games: List<GameDto>)

/**
 * Arrow Duel and Jet Duel (D-33) over the API, docs/14 §13: invites and results, and Arrow Duel's shots and landings;
 * Jet Duel's play itself goes over the socket.
 */
class GameApi(private val http: HttpJson, private val caller: AuthorizedCaller) : ArrowGameRepository {
    /** Offered or running games on any connection (checked when the app opens, to show an invite). */
    suspend fun mine(): GameResult<List<GameInfo>> =
        caller.call { http.get("api/v1/games", GamesDto.serializer(), it) }.map { dto -> dto.games.map { it.toInfo() } }

    override suspend fun current(connectionId: String): GameResult<GameInfo?> =
        caller.call { http.get("api/v1/connections/$connectionId/game", CurrentGameDto.serializer(), it) }.map { it.game?.toInfo() }

    override suspend fun invite(connectionId: String, kind: GameKind): GameResult<GameInfo> =
        caller.call { http.post("api/v1/connections/$connectionId/game", InviteDto(kind.wire), InviteDto.serializer(), GameDto.serializer(), it) }.map { it.toInfo() }

    override suspend fun accept(gameId: String): GameResult<GameInfo> =
        caller.call { http.post("api/v1/games/$gameId/accept", EmptyBody(), EmptyBody.serializer(), GameDto.serializer(), it) }.map { it.toInfo() }

    override suspend fun leave(gameId: String): GameResult<GameInfo> =
        caller.call { http.post("api/v1/games/$gameId/leave", EmptyBody(), EmptyBody.serializer(), GameDto.serializer(), it) }.map { it.toInfo() }

    override suspend fun shot(gameId: String, seq: Int, vx: Double, vy: Double, kind: ArrowKind, from: Vec): GameResult<Unit> =
        caller.call {
            http.post<ShotDto, Unit>("api/v1/games/$gameId/shots", ShotDto(seq, vx, vy, kind.wire, from.x, from.y), ShotDto.serializer(), null, it)
        }.map { }

    override suspend fun struck(gameId: String, seq: Int, part: HitPart): GameResult<GameInfo> =
        caller.call { http.post("api/v1/games/$gameId/hits", HitDto(seq, part.wire, by = "peer"), HitDto.serializer(), GameDto.serializer(), it) }.map { it.toInfo() }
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
    yourArrows = yourArrows,
    peerArrows = peerArrows,
    youWon = when (winner) {
        "you" -> true
        "peer" -> false
        else -> null
    },
    endReason = endReason,
    treat = treat,
    kind = GameKind.fromWire(kind),
)

private inline fun <T, R> ApiResult<T>.map(transform: (T) -> R): GameResult<R> = when (this) {
    is ApiResult.Ok -> GameResult.Ok(transform(value))
    is ApiResult.HttpError -> GameResult.Failed(code)
    ApiResult.NetworkError -> GameResult.Failed(null)
}
