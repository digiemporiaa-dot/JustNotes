package app.vaultchat.domain.connection

import app.vaultchat.domain.treat.TreatCounts

/** A person this user is paired with (D-21: up to nine of them), with chat-list details. */
data class Connection(
    val id: String,
    val peerId: String,
    /** The name shown for the person: the user's nickname for them (D-32), else their username. */
    val peerUsername: String,
    val conversationId: String,
    val sinceEpochMs: Long,
    val unreadCount: Int = 0,
    val lastMessageAtEpochMs: Long? = null,
    /** Snap streak in days (D-27); 0 when none. */
    val streak: Int = 0,
    /** Snaps from this person waiting to be opened. */
    val pendingSnaps: Int = 0,
    /** The person's real username (D-32: [peerUsername] may be a nickname). */
    val username: String = peerUsername,
    /** The user's own name for this person (D-32), or null. */
    val nickname: String? = null,
    /** The person's built-in avatar key (D-32), or null. */
    val peerAvatar: String? = null,
    /** Party/Date/Gift buckets with this person (D-34): fulfilled and total in each. */
    val treats: TreatCounts = TreatCounts(),
)

enum class RequestDirection { INCOMING, OUTGOING }

enum class RequestStatus { PENDING, ACCEPTED, REJECTED, CANCELLED, EXPIRED }

data class ConnectionRequest(
    val id: String,
    val direction: RequestDirection,
    val peerUsername: String,
    val status: RequestStatus,
    val expiresAtEpochMs: Long,
)

data class QrCode(val token: String, val payload: String, val expiresAtEpochMs: Long)

enum class ConnectionFailure {
    ALREADY_CONNECTED,
    /** Unknown, expired, already used, replaced, or the user's own code — the server does not say which. */
    QR_INVALID,
    ALREADY_PENDING,
    NOT_PENDING,
    NOT_FOUND,
    RATE_LIMITED,
    SESSION_ENDED,
    NETWORK,
    UNEXPECTED,
}

sealed interface ConnResult<out T> {
    data class Ok<T>(val value: T) : ConnResult<T>
    data class Failure(val reason: ConnectionFailure) : ConnResult<Nothing>
}

interface ConnectionRepository {
    /** Every connection, oldest first: the chat list. */
    suspend fun connections(): ConnResult<List<Connection>>
    suspend fun generateQr(): ConnResult<QrCode>
    suspend fun redeem(token: String): ConnResult<ConnectionRequest>
    suspend fun requests(direction: RequestDirection? = null, status: RequestStatus? = null): ConnResult<List<ConnectionRequest>>
    suspend fun accept(requestId: String): ConnResult<Connection>
    suspend fun reject(requestId: String): ConnResult<Unit>
    suspend fun cancel(requestId: String): ConnResult<Unit>
}

/** Parses scanned QR text. Only this app's own format is accepted; anything else is ignored, never opened. */
object QrPayload {
    private val pattern = Regex("^vaultchat://connect\\?v=1&t=(vcq_[A-Za-z0-9_-]{43})$")

    fun tokenFrom(raw: String): String? = pattern.matchEntire(raw.trim())?.groupValues?.get(1)
}
