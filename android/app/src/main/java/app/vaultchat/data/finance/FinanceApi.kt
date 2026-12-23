package app.vaultchat.data.finance

import app.vaultchat.data.auth.AuthorizedCaller
import app.vaultchat.data.network.ApiResult
import app.vaultchat.data.network.HttpJson
import app.vaultchat.domain.finance.EntryKind
import kotlinx.serialization.Serializable

/** One line of a month. [amount] is in paise. */
@Serializable
data class EntryDto(val id: String, val day: String, val kind: String, val amount: Long, val category: String, val note: String = "") {
    val side: EntryKind get() = EntryKind.of(kind)
}

@Serializable
data class HistoryDto(val month: String, val income: Long, val expense: Long, val putAside: Long) {
    /** What the month left over; money put aside is part of it. */
    val saved: Long get() = income - expense
}

/** Out of 50, 30 and 20; [better] is null when there was no month to compare with. */
@Serializable
data class ScoreDto(val total: Int, val saving: Int, val goal: Int, val better: Int? = null)

@Serializable
data class TipDto(val title: String, val detail: String, val saves: Long = 0)

@Serializable
data class TipsDto(val summary: String, val tips: List<TipDto> = emptyList(), val at: String)

/** One person's month (docs/14 §finance, D-39): the user's own ([mine]) or a connected person's. */
@Serializable
data class PersonFinanceDto(
    val mine: Boolean,
    val username: String,
    val nickname: String? = null,
    val avatar: String? = null,
    val goal: Long? = null,
    val score: ScoreDto? = null,
    /** In hand from all the months before; null from a server that does not send it yet. */
    val opening: Long? = null,
    /** Oldest first; the last one is the asked month. */
    val history: List<HistoryDto>,
    val entries: List<EntryDto> = emptyList(),
    val tips: TipsDto? = null,
) {
    val name: String get() = nickname?.takeIf { it.isNotBlank() } ?: username
    val month: HistoryDto get() = history.last()

    /** In hand at the end of the month (or by now). Money put aside is saved but no longer in hand. */
    val balance: Long? get() = opening?.let { it + month.income - month.expense - month.putAside }
}

/** The AI company tips come from and how many can still be asked for today. */
@Serializable
data class AiDto(val company: String, val left: Int)

@Serializable
data class MonthDto(val ai: AiDto? = null, val people: List<PersonFinanceDto>)

@Serializable
private data class EntryBody(val day: String, val kind: String, val amount: Long, val category: String, val note: String)

@Serializable
private data class GoalBody(val goal: Long?)

@Serializable
private class NoBody

/** What the screen needs of the server (a test stands in for it). Months are written YYYY-MM. */
interface FinanceRemote {
    suspend fun load(month: String): ApiResult<MonthDto>
    suspend fun save(entry: EntryDto): ApiResult<Unit>
    suspend fun remove(id: String): ApiResult<Unit>
    suspend fun setGoal(goal: Long?): ApiResult<Unit>
    suspend fun askTips(month: String): ApiResult<Unit>
}

/** [slow] waits long enough for an AI answer. */
class FinanceApi(private val http: HttpJson, private val slow: HttpJson, private val caller: AuthorizedCaller) : FinanceRemote {
    override suspend fun load(month: String): ApiResult<MonthDto> = caller.call { http.get("$ROOT/$month", MonthDto.serializer(), it) }

    override suspend fun save(entry: EntryDto): ApiResult<Unit> = caller.call { token ->
        http.put("$ROOT/entries/${entry.id}", EntryBody(entry.day, entry.kind, entry.amount, entry.category, entry.note), EntryBody.serializer(), null, token)
    }

    override suspend fun remove(id: String): ApiResult<Unit> = caller.call { http.delete("$ROOT/entries/$id", it) }

    override suspend fun setGoal(goal: Long?): ApiResult<Unit> = caller.call { http.put("$ROOT/goal", GoalBody(goal), GoalBody.serializer(), null, it) }

    override suspend fun askTips(month: String): ApiResult<Unit> = caller.call { slow.post("$ROOT/$month/tips", NoBody(), NoBody.serializer(), null, it) }

    private companion object {
        const val ROOT = "api/v1/finance"
    }
}
