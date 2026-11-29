package tv.telvy.data.youtube.api

import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.model.VideoId
import kotlin.jvm.JvmInline
import kotlin.time.Instant

// Contract adopted verbatim from the potoken spec §3.1 (youtube-newpipe spec §3.3).

public enum class PoTokenClient { Web, WebEmbedded }

public interface PoTokenProvider {
    /**
     * Tokens for an InnerTube player request of [videoId] made by [client].
     * Never throws (except CancellationException); Failure when BotGuard is disabled or unavailable.
     */
    public suspend fun poToken(videoId: VideoId, client: PoTokenClient = PoTokenClient.Web): AppResult<PoTokenResult>

    /** Drops all cached tokens, e.g. after HTTP 403 on a streaming URL that carried a token. */
    public suspend fun invalidate()
}

public data class PoTokenResult(
    /** Visitor ID the tokens are bound to; the caller must send the same value in its InnerTube context. */
    val visitorData: String,
    val playerRequestPoToken: PoToken,
    /** Session-bound token appended as `pot=` to streaming URLs. */
    val streamingDataPoToken: PoToken,
    val expiresAt: Instant,
) {
    /** Redacts [visitorData] and both tokens (potoken spec §3.1, §7 decision 12 of youtube-newpipe). */
    override fun toString(): String = "PoTokenResult(visitorData=$Redacted, playerRequestPoToken=$Redacted, " +
        "streamingDataPoToken=$Redacted, expiresAt=$expiresAt)"
}

/** Base64url token; toString() is "[REDACTED]" so it cannot leak through logs or string templates. */
@JvmInline
public value class PoToken(public val value: String) {
    override fun toString(): String = Redacted

    public companion object {
        private val FORMAT = Regex("[A-Za-z0-9_-]+={0,2}")
        private const val MIN_LENGTH = 16
        private const val MAX_LENGTH = 512

        /** Accepts base64url (`[A-Za-z0-9_-]`, optional `=` padding) of 16–512 characters (potoken AC-9). */
        public fun parseOrNull(value: String): PoToken? =
            if (value.length in MIN_LENGTH..MAX_LENGTH && FORMAT.matches(value)) PoToken(value) else null
    }
}

/** Used when BotGuard is unsupported/disabled; always Failure(AppError.Unknown("PoToken unavailable")). */
public object UnavailablePoTokenProvider : PoTokenProvider {
    override suspend fun poToken(videoId: VideoId, client: PoTokenClient): AppResult<PoTokenResult> =
        AppResult.Failure(AppError.Unknown("PoToken unavailable"))

    override suspend fun invalidate() {
        // Nothing is cached.
    }
}

private const val Redacted = "[REDACTED]"
