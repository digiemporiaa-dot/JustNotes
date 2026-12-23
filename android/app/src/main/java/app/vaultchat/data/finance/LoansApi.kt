package app.vaultchat.data.finance

import app.vaultchat.data.auth.AuthorizedCaller
import app.vaultchat.data.network.ApiResult
import app.vaultchat.data.network.HttpJson
import app.vaultchat.domain.finance.EmiPlan
import kotlinx.serialization.Serializable

/** An EMI marked as paid ("emi", with the day it was due) or an extra payment ("extra"). */
@Serializable
data class LoanPaymentDto(val id: String, val kind: String, val due: String? = null, val day: String, val amount: Long)

@Serializable
data class LoanDto(
    val id: String,
    val name: String,
    val kind: String,
    val emi: Long,
    /** Hundredths of a percent a year; null when it is not known. */
    val rate: Int? = null,
    val tenure: Int,
    val paid: Int,
    val left: Int,
    val balance: Long,
    /** Both null once the loan is finished. */
    val nextAmount: Long? = null,
    val nextDue: String? = null,
    val dueDay: Int,
    /** Each EMI is marked as paid and added to the expenses on its day; null from a server that cannot do that yet. */
    val auto: Boolean? = null,
    /** Newest first. */
    val payments: List<LoanPaymentDto> = emptyList(),
)

@Serializable
data class PayoffDto(val months: Int, val freeBy: String, val interest: Long)

/** The user's loans and the plan to be debt free (docs/14 §loans, D-42). Nobody else sees them. */
@Serializable
data class LoansDto(
    val ai: AiDto? = null,
    val loans: List<LoanDto> = emptyList(),
    val income: Long? = null,
    val financeIncome: Long? = null,
    val expenses: Long? = null,
    val emis: Long = 0,
    val extra: Long = 0,
    val pace: PayoffDto? = null,
    val faster: PayoffDto? = null,
    val first: String? = null,
    val advice: TipsDto? = null,
) {
    val monthIncome: Long? get() = income ?: financeIncome

    /** Left of a usual month after expenses and EMIs; null while the income is not known. */
    val leftOver: Long? get() = monthIncome?.let { it - (expenses ?: 0) - emis }

    fun reminders(): List<EmiPlan> = loans.mapNotNull { l -> l.nextDue?.let { EmiPlan(l.id, l.name, l.emi, l.nextAmount ?: l.emi, it, l.dueDay, l.left) } }
}

@Serializable
data class LoanBody(
    val name: String,
    val kind: String,
    val emi: Long,
    val rate: Int?,
    val tenure: Int,
    val paid: Int,
    val nextDue: String,
    /** Null (left out) keeps it as it was; for a new loan that is on. */
    val auto: Boolean? = null,
)

/** [finance]: also note it as an expense in the finance module, which connected people see. */
@Serializable
data class PaymentBody(val id: String, val kind: String, val due: String? = null, val amount: Long? = null, val day: String, val finance: Boolean)

@Serializable
private data class PlanBody(val income: Long?, val extra: Long)

@Serializable
private class NoLoanBody

/** What the app needs of the server (a test stands in for it). */
interface LoansRemote {
    suspend fun load(): ApiResult<LoansDto>
    suspend fun save(id: String, loan: LoanBody): ApiResult<Unit>
    suspend fun remove(id: String): ApiResult<Unit>
    suspend fun pay(id: String, payment: PaymentBody): ApiResult<Unit>
    suspend fun undo(id: String, paymentId: String): ApiResult<Unit>
    suspend fun setPlan(income: Long?, extra: Long): ApiResult<Unit>
    suspend fun askAdvice(): ApiResult<Unit>
}

/** [slow] waits long enough for an AI answer. */
class LoansApi(private val http: HttpJson, private val slow: HttpJson, private val caller: AuthorizedCaller) : LoansRemote {
    override suspend fun load(): ApiResult<LoansDto> = caller.call { http.get(LOANS, LoansDto.serializer(), it) }
    override suspend fun save(id: String, loan: LoanBody): ApiResult<Unit> = caller.call { http.put("$LOANS/$id", loan, LoanBody.serializer(), null, it) }
    override suspend fun remove(id: String): ApiResult<Unit> = caller.call { http.delete("$LOANS/$id", it) }
    override suspend fun pay(id: String, payment: PaymentBody): ApiResult<Unit> = caller.call { http.post("$LOANS/$id/payments", payment, PaymentBody.serializer(), null, it) }
    override suspend fun undo(id: String, paymentId: String): ApiResult<Unit> = caller.call { http.delete("$LOANS/$id/payments/$paymentId", it) }
    override suspend fun setPlan(income: Long?, extra: Long): ApiResult<Unit> = caller.call { http.put(PLAN, PlanBody(income, extra), PlanBody.serializer(), null, it) }
    override suspend fun askAdvice(): ApiResult<Unit> = caller.call { slow.post("$PLAN/advice", NoLoanBody(), NoLoanBody.serializer(), null, it) }

    private companion object {
        const val LOANS = "api/v1/loans"
        const val PLAN = "api/v1/loan-plan"
    }
}
