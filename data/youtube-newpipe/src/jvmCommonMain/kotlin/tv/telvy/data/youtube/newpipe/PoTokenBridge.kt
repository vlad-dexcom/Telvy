package tv.telvy.data.youtube.newpipe

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.model.VideoId
import tv.telvy.data.youtube.api.PoTokenClient
import tv.telvy.data.youtube.api.PoTokenProvider
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Duration
import kotlin.time.Instant
import org.schabi.newpipe.extractor.services.youtube.PoTokenProvider as NewPipePoTokenProvider
import org.schabi.newpipe.extractor.services.youtube.PoTokenResult as NewPipePoTokenResult

/**
 * Adapts [PoTokenProvider] to NewPipe's provider (§3.4). Always requests [PoTokenClient.Web]; any failure, timeout or
 * exception becomes `null` so NewPipe falls back to clients that need no token. Never logs token or visitorData values.
 *
 * With NewPipeExtractor v0.27.1 NewPipe never calls it (§3.3 note, AC-31 canary).
 */
internal class PoTokenBridge(
    private val provider: PoTokenProvider,
    private val timeout: Duration,
) : NewPipePoTokenProvider {
    private val expiries = ConcurrentHashMap<String, Instant>()

    @Suppress("ReturnCount")
    override fun getWebClientPoToken(videoId: String): NewPipePoTokenResult? {
        val id = VideoId.parseOrNull(videoId) ?: return null
        val result = try {
            runBlocking { withTimeoutOrNull(timeout) { provider.poToken(id, PoTokenClient.Web) } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: InterruptedException) {
            // The extraction was cancelled (runInterruptible): keep the thread interrupted so it stops.
            Thread.currentThread().interrupt()
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            Log.w(TAG) { "PoToken provider failed: ${e::class.simpleName}" }
            return null
        }
        return when (result) {
            is AppResult.Success -> {
                val tokens = result.value
                expiries[id.value] = tokens.expiresAt
                NewPipePoTokenResult(
                    tokens.visitorData,
                    tokens.playerRequestPoToken.value,
                    tokens.streamingDataPoToken.value,
                )
            }
            is AppResult.Failure -> {
                Log.w(TAG) { "PoToken unavailable: ${result.error::class.simpleName}" }
                null
            }
            null -> {
                Log.w(TAG) { "PoToken provider timed out after $timeout" }
                null
            }
        }
    }

    /** `expiresAt` of the last token handed to NewPipe for [id] (M3), removing it. */
    fun takeExpiry(id: VideoId): Instant? = expiries.remove(id.value)

    private companion object {
        const val TAG = "YouTube"
    }
}
