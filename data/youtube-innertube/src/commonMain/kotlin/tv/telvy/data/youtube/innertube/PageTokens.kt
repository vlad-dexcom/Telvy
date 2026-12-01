package tv.telvy.data.youtube.innertube

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import tv.telvy.core.model.VideoId
import tv.telvy.core.security.Crypto
import tv.telvy.data.youtube.api.HistoryRemoval
import tv.telvy.data.youtube.api.PageToken
import kotlin.io.encoding.Base64

/** The method that produced a page token; a token is only accepted by the same method. */
internal enum class TokenKind {
    Subscriptions,
    Recommendations,
    Section,
    History,
    Channels,
    Playlists,
    PlaylistEntries,

    /** Vertical continuation of a home or topic feed; the token also stores the topic. */
    HomeFeed,

    /** Reload continuation of a home chip. */
    HomeChip,
}

/**
 * §3.3 "Page tokens": `v1.` + Base64url(JSON `{acct, kind, continuation[, topic]}`), where `acct` is the first 16 hex
 * characters of SHA-256(`"pt:" + accountId`). The continuation string is never logged.
 */
internal object PageTokens {
    private const val PREFIX = "v1."
    private const val ACCOUNT_HEX_CHARS = 16
    private const val MAX_TOKEN_LENGTH = 64 * 1024
    private val base64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)
    private val json = Json { ignoreUnknownKeys = false }

    @Serializable
    private data class Payload(
        @SerialName("acct") val account: String,
        @SerialName("kind") val kind: String,
        @SerialName("continuation") val continuation: String,
        @SerialName("topic") val topic: String? = null,
    )

    sealed interface Decoded {
        data class Ok(val continuation: String, val kind: TokenKind, val topic: String? = null) : Decoded

        /** Malformed, unknown version, or produced by another method → `Parsing`. */
        data object Malformed : Decoded

        /** Produced for another account → `AuthRequired(NotSignedIn)`. */
        data object OtherAccount : Decoded
    }

    fun encode(accountId: String, kind: TokenKind, continuation: String?, topic: String? = null): PageToken? {
        if (continuation.isNullOrEmpty()) return null
        val payload = json.encodeToString(
            Payload.serializer(),
            Payload(accountTag(accountId), kind.name, continuation, topic),
        )
        return PageToken(PREFIX + base64.encode(payload.encodeToByteArray()))
    }

    fun decode(token: PageToken, accountId: String, kind: TokenKind): Decoded = decode(token, accountId, setOf(kind))

    /** Accepts a token produced by any of [kinds]. */
    @Suppress("ReturnCount")
    fun decode(token: PageToken, accountId: String, kinds: Set<TokenKind>): Decoded {
        val value = token.value
        if (!value.startsWith(PREFIX) || value.length > MAX_TOKEN_LENGTH) return Decoded.Malformed
        val payload = try {
            json.decodeFromString(Payload.serializer(), base64.decode(value.removePrefix(PREFIX)).decodeToString())
        } catch (_: SerializationException) {
            return Decoded.Malformed
        } catch (_: IllegalArgumentException) {
            return Decoded.Malformed
        }
        if (payload.continuation.isEmpty() || TokenKind.entries.none { it.name == payload.kind }) {
            return Decoded.Malformed
        }
        if (payload.account != accountTag(accountId)) return Decoded.OtherAccount
        val kind = kinds.firstOrNull { it.name == payload.kind } ?: return Decoded.Malformed
        return Decoded.Ok(payload.continuation, kind, payload.topic)
    }

    internal fun accountTag(accountId: String): String =
        Crypto.sha256("pt:$accountId".encodeToByteArray()).joinToString("") { byte ->
            (byte.toInt() and BYTE_MASK).toString(HEX_RADIX).padStart(2, '0')
        }.take(ACCOUNT_HEX_CHARS)

    private const val BYTE_MASK = 0xFF
    private const val HEX_RADIX = 16
}

/**
 * continue-watching §3.2: the remove-from-history feedback token of one `history()` item, wrapped like page tokens:
 * `v1.` + Base64url(JSON `{acct, kind: "historyRemoval", video, token}`) with the same `acct` hash. Never logged.
 */
internal object HistoryRemovals {
    private const val PREFIX = "v1."
    private const val KIND = "historyRemoval"
    private const val MAX_WRAPPER_LENGTH = 16 * 1024
    private const val MAX_TOKEN_LENGTH = 4096
    private val TokenChars = Regex("[A-Za-z0-9_%=.-]+")
    private val base64 = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL)
    private val json = Json { ignoreUnknownKeys = false }

    @Serializable
    private data class Payload(
        @SerialName("acct") val account: String,
        @SerialName("kind") val kind: String,
        @SerialName("video") val video: String,
        @SerialName("token") val token: String,
    )

    sealed interface Decoded {
        class Ok(val token: String) : Decoded {
            override fun toString(): String = "Ok(***)"
        }

        /** Malformed, unknown version or another kind → `Parsing`. */
        data object Malformed : Decoded

        /** Produced for another account → `AuthRequired(NotSignedIn)`. */
        data object OtherAccount : Decoded

        /** Produced for another video → `Parsing`. */
        data object OtherVideo : Decoded

        /** The inner token fails the character/length check → `Security`. */
        data object InvalidToken : Decoded
    }

    /** Characters and length a feedback token must have (1…4096 of `[A-Za-z0-9_%=.-]`). */
    fun isValidToken(token: String): Boolean = token.length <= MAX_TOKEN_LENGTH && TokenChars.matches(token)

    fun encode(accountId: String, video: VideoId, token: String): HistoryRemoval {
        val payload = json.encodeToString(
            Payload.serializer(),
            Payload(PageTokens.accountTag(accountId), KIND, video.value, token),
        )
        return HistoryRemoval(PREFIX + base64.encode(payload.encodeToByteArray()))
    }

    @Suppress("ReturnCount")
    fun decode(removal: HistoryRemoval, accountId: String, video: VideoId): Decoded {
        val value = removal.value
        if (!value.startsWith(PREFIX) || value.length > MAX_WRAPPER_LENGTH) return Decoded.Malformed
        val payload = try {
            json.decodeFromString(Payload.serializer(), base64.decode(value.removePrefix(PREFIX)).decodeToString())
        } catch (_: SerializationException) {
            return Decoded.Malformed
        } catch (_: IllegalArgumentException) {
            return Decoded.Malformed
        }
        if (payload.kind != KIND) return Decoded.Malformed
        if (payload.account != PageTokens.accountTag(accountId)) return Decoded.OtherAccount
        if (payload.video != video.value) return Decoded.OtherVideo
        if (!isValidToken(payload.token)) return Decoded.InvalidToken
        return Decoded.Ok(payload.token)
    }
}
