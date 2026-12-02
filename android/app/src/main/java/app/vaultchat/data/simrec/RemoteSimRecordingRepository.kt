package app.vaultchat.data.simrec

import app.vaultchat.data.auth.AuthorizedCaller
import app.vaultchat.data.network.ApiClient
import app.vaultchat.data.network.ApiErrorBody
import app.vaultchat.data.network.ApiResult
import app.vaultchat.domain.simrec.RecordingCandidate
import app.vaultchat.domain.simrec.SimCall
import app.vaultchat.domain.simrec.SimRecordingUploader
import app.vaultchat.domain.simrec.SimUploadResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

@Serializable
private data class StoredSimRecordingDto(val id: String)

/**
 * SIM call recordings API (docs/14-api-contracts.md §5b): streams the file the phone's recorder made to the
 * backend. Uses the shared token-refreshing caller. The audio bytes are never logged.
 */
class RemoteSimRecordingRepository(baseUrl: String, http: OkHttpClient, private val caller: AuthorizedCaller) : SimRecordingUploader {
    private val base: HttpUrl = baseUrl.toHttpUrl()
    // A recording of a long call can be large; give it generous timeouts.
    private val client = http.newBuilder().callTimeout(5, TimeUnit.MINUTES).readTimeout(60, TimeUnit.SECONDS).writeTimeout(2, TimeUnit.MINUTES).build()
    private val json = ApiClient.defaultJson

    override suspend fun upload(call: SimCall, candidate: RecordingCandidate, contentType: String): SimUploadResult = withContext(Dispatchers.IO) {
        val file = File(candidate.path)
        if (!file.isFile) return@withContext SimUploadResult.Rejected(0, "FILE_GONE")
        val durationSec = ((call.endedAtMs - call.startedAtMs) / 1000).coerceAtLeast(0)
        val url = base.newBuilder()
            .addPathSegments("api/v1/sim-recordings")
            .addQueryParameter("number", call.number)
            .addQueryParameter("ref", call.clientRef)
            .addQueryParameter("startedAt", call.startedAtMs.toString())
            .addQueryParameter("durationSec", durationSec.toString())
            .build()
        val result = caller.call { token ->
            val body = file.asRequestBody(contentType.toMediaType())
            execute(Request.Builder().url(url).header("Authorization", "Bearer $token").post(body)) { r ->
                json.decodeFromString(StoredSimRecordingDto.serializer(), r.body!!.string()).id
            }
        }
        when (result) {
            is ApiResult.Ok -> SimUploadResult.Ok(result.value)
            is ApiResult.HttpError -> SimUploadResult.Rejected(result.status, result.code)
            ApiResult.NetworkError -> SimUploadResult.Retry
        }
    }

    private fun <T> execute(builder: Request.Builder, read: (Response) -> T): ApiResult<T> = try {
        client.newCall(builder.build()).execute().use { response ->
            if (response.isSuccessful) {
                ApiResult.Ok(read(response))
            } else {
                val code = runCatching { json.decodeFromString(ApiErrorBody.serializer(), response.body?.string().orEmpty()).error.code }.getOrNull()
                ApiResult.HttpError(response.code, code, null)
            }
        }
    } catch (_: IOException) {
        ApiResult.NetworkError
    }
}
