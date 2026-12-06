package tv.telvy.data.youtube.newpipe

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.readAvailable
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.common.appResultOf

/** `StreamDeobfuscator.verify` (signed-in-streams §3.3 step 7). */
internal fun interface StreamChecker {
    suspend fun check(url: String): AppResult<Unit>
}

/**
 * One streaming `GET` with `Range: bytes=0-0` and [userAgent] on [client], the cookie-less client behind
 * [KtorDownloader] (https only, [HostAllowList] on every hop, never `Authorization`/`Cookie`). Reads the status and
 * at most [MAX_BODY_BYTES] of the body, then closes the response, so a server ignoring `Range` costs no more (AC-15).
 * Messages never contain the URL.
 */
internal class HttpStreamChecker(private val client: HttpClient, private val userAgent: String) : StreamChecker {
    override suspend fun check(url: String): AppResult<Unit> {
        val status = appResultOf(ErrorMapper::map) {
            val parsed = parseUrl(url)
            checkAllowed(parsed)
            client.prepareGet(parsed) {
                attributes.put(UserAgentOverride, userAgent)
                header(HttpHeaders.Range, "bytes=0-0")
            }.execute { response ->
                val channel = response.bodyAsChannel()
                val buffer = ByteArray(MAX_BODY_BYTES)
                var read = 0
                while (read < MAX_BODY_BYTES) {
                    val n = channel.readAvailable(buffer, read, MAX_BODY_BYTES - read)
                    if (n < 0) break
                    read += n
                }
                response.status.value
            }
        }
        return when (status) {
            is AppResult.Failure -> status
            is AppResult.Success -> when (status.value) {
                HTTP_OK, HTTP_PARTIAL -> AppResult.Success(Unit)
                HTTP_FORBIDDEN -> AppResult.Failure(
                    AppError.Unavailable(UnavailableReason.Unsupported, "streams rejected: 403"),
                )
                else -> AppResult.Failure(AppError.Http(status.value, "streams check"))
            }
        }
    }

    companion object {
        const val MAX_BODY_BYTES = 1024
        private const val HTTP_OK = 200
        private const val HTTP_PARTIAL = 206
        private const val HTTP_FORBIDDEN = 403
    }
}
