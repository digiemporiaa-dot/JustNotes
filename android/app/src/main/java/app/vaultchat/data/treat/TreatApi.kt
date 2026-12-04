package app.vaultchat.data.treat

import app.vaultchat.data.auth.AuthorizedCaller
import app.vaultchat.data.network.ApiClient
import app.vaultchat.data.network.ApiErrorBody
import app.vaultchat.data.network.ApiResult
import app.vaultchat.domain.treat.Bucket
import app.vaultchat.domain.treat.Treat
import app.vaultchat.domain.treat.TreatCounts
import app.vaultchat.domain.treat.TreatKind
import app.vaultchat.domain.treat.TreatRepository
import app.vaultchat.domain.treat.TreatResult
import app.vaultchat.domain.treat.TreatStatus
import app.vaultchat.domain.treat.Treats
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit

@Serializable
data class BucketDto(val done: Int = 0, val total: Int = 0)

@Serializable
data class TreatCountsDto(val party: BucketDto = BucketDto(), val date: BucketDto = BucketDto(), val gift: BucketDto = BucketDto()) {
    fun toDomain() = TreatCounts(Bucket(party.done, party.total), Bucket(date.done, date.total), Bucket(gift.done, gift.total))
}

@Serializable
private data class TreatDto(val id: String, val kind: String, val owedByYou: Boolean, val status: String, val hasPhoto: Boolean, val createdAt: String)

@Serializable
private data class TreatListDto(val counts: TreatCountsDto, val items: List<TreatDto>)

/** Party/Date/Gift buckets (D-34, docs/14 §14). The photo bytes stay in memory. */
class TreatApi(baseUrl: String, http: OkHttpClient, private val caller: AuthorizedCaller) : TreatRepository {
    private val base: HttpUrl = baseUrl.toHttpUrl()
    private val client = http.newBuilder().callTimeout(2, TimeUnit.MINUTES).readTimeout(60, TimeUnit.SECONDS).writeTimeout(60, TimeUnit.SECONDS).build()
    private val json = ApiClient.defaultJson

    override suspend fun list(connectionId: String): TreatResult<Treats> = call("api/v1/connections/$connectionId/treats", null) { r ->
        val dto = json.decodeFromString(TreatListDto.serializer(), r.body!!.string())
        Treats(dto.counts.toDomain(), dto.items.mapNotNull { it.toDomain() })
    }

    override suspend fun submit(treatId: String, jpeg: ByteArray): TreatResult<Treat> =
        call("api/v1/treats/$treatId/photo", jpeg to "image/jpeg") { r -> treat(r) }

    override suspend fun approve(treatId: String): TreatResult<Treat> =
        call("api/v1/treats/$treatId/approve", "{}".toByteArray() to "application/json") { r -> treat(r) }

    override suspend fun reject(treatId: String): TreatResult<Treat> =
        call("api/v1/treats/$treatId/reject", "{}".toByteArray() to "application/json") { r -> treat(r) }

    override suspend fun photo(treatId: String): TreatResult<ByteArray> = call("api/v1/treats/$treatId/photo", null) { r -> r.body!!.bytes() }

    private fun treat(r: Response): Treat = json.decodeFromString(TreatDto.serializer(), r.body!!.string()).toDomain()
        ?: throw IOException("unknown treat")

    private suspend fun <T> call(path: String, post: Pair<ByteArray, String>?, read: (Response) -> T): TreatResult<T> = withContext(Dispatchers.IO) {
        val result = caller.call { token ->
            val builder = Request.Builder().url(base.resolve(path)!!).header("Authorization", "Bearer $token")
            if (post != null) builder.post(post.first.toRequestBody(post.second.toMediaType())) else builder.get()
            execute(builder, read)
        }
        when (result) {
            is ApiResult.Ok -> TreatResult.Ok(result.value)
            is ApiResult.HttpError -> TreatResult.Failed(result.status)
            ApiResult.NetworkError -> TreatResult.Failed(null)
        }
    }

    private fun <T> execute(builder: Request.Builder, read: (Response) -> T): ApiResult<T> = try {
        client.newCall(builder.build()).execute().use { response ->
            if (response.isSuccessful) {
                ApiResult.Ok(read(response))
            } else {
                // TOKEN_EXPIRED makes the caller refresh and retry.
                val code = runCatching { json.decodeFromString(ApiErrorBody.serializer(), response.body?.string().orEmpty()).error.code }.getOrNull()
                ApiResult.HttpError(response.code, code, null)
            }
        }
    } catch (_: IOException) {
        ApiResult.NetworkError
    }
}

private fun TreatDto.toDomain(): Treat? {
    val kind = TreatKind.fromWire(kind) ?: return null
    return Treat(
        id = id,
        kind = kind,
        owedByYou = owedByYou,
        status = when (status) {
            "submitted" -> TreatStatus.SUBMITTED
            "done" -> TreatStatus.DONE
            else -> TreatStatus.OWED
        },
        hasPhoto = hasPhoto,
        createdAtEpochMs = Instant.parse(createdAt).toEpochMilli(),
    )
}
