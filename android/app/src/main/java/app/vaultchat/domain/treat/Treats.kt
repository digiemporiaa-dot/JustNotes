package app.vaultchat.domain.treat

/**
 * Party, Date and Gift buckets (D-34, owner 2026-12-04): each Arrow Duel with a winner puts one of them, picked at
 * random, into the pair's bucket of that name, owed by the loser. The loser fulfils it with a camera photo; the winner
 * approves it (done, the photo is kept) or rejects it (the photo is deleted, owed again).
 */
enum class TreatKind(val wire: String) {
    PARTY("party"),
    DATE("date"),
    GIFT("gift");

    companion object {
        fun fromWire(wire: String?): TreatKind? = entries.firstOrNull { it.wire == wire }
    }
}

enum class TreatStatus { OWED, SUBMITTED, DONE }

/** One bucket: fulfilled ([done]) out of all ([total]). */
data class Bucket(val done: Int = 0, val total: Int = 0)

data class TreatCounts(val party: Bucket = Bucket(), val date: Bucket = Bucket(), val gift: Bucket = Bucket()) {
    fun of(kind: TreatKind): Bucket = when (kind) {
        TreatKind.PARTY -> party
        TreatKind.DATE -> date
        TreatKind.GIFT -> gift
    }

    val any: Boolean get() = party.total + date.total + gift.total > 0
}

data class Treat(
    val id: String,
    val kind: TreatKind,
    /** True: this user lost and owes it. False: this user won it. */
    val owedByYou: Boolean,
    val status: TreatStatus,
    val hasPhoto: Boolean,
    val createdAtEpochMs: Long,
)

data class Treats(val counts: TreatCounts, val items: List<Treat>)

sealed interface TreatResult<out T> {
    data class Ok<T>(val value: T) : TreatResult<T>
    /** [status]: the HTTP status, null for no connection. */
    data class Failed(val status: Int?) : TreatResult<Nothing>
}

interface TreatRepository {
    suspend fun list(connectionId: String): TreatResult<Treats>
    /** Sends the celebration photo (a JPEG taken with the camera). */
    suspend fun submit(treatId: String, jpeg: ByteArray): TreatResult<Treat>
    suspend fun approve(treatId: String): TreatResult<Treat>
    suspend fun reject(treatId: String): TreatResult<Treat>
    suspend fun photo(treatId: String): TreatResult<ByteArray>
}
