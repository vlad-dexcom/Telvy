package tv.telvy.data.youtube.innertube

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import tv.telvy.core.security.Crypto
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
}

/**
 * §3.3 "Page tokens": `v1.` + Base64url(JSON `{acct, kind, continuation}`), where `acct` is the first 16 hex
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
    )

    sealed interface Decoded {
        data class Ok(val continuation: String) : Decoded

        /** Malformed, unknown version, or produced by another method → `Parsing`. */
        data object Malformed : Decoded

        /** Produced for another account → `AuthRequired(NotSignedIn)`. */
        data object OtherAccount : Decoded
    }

    fun encode(accountId: String, kind: TokenKind, continuation: String?): PageToken? {
        if (continuation.isNullOrEmpty()) return null
        val payload = json.encodeToString(Payload.serializer(), Payload(accountTag(accountId), kind.name, continuation))
        return PageToken(PREFIX + base64.encode(payload.encodeToByteArray()))
    }

    @Suppress("ReturnCount")
    fun decode(token: PageToken, accountId: String, kind: TokenKind): Decoded {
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
        if (payload.kind != kind.name) return Decoded.Malformed
        return Decoded.Ok(payload.continuation)
    }

    private fun accountTag(accountId: String): String =
        Crypto.sha256("pt:$accountId".encodeToByteArray()).joinToString("") { byte ->
            (byte.toInt() and BYTE_MASK).toString(HEX_RADIX).padStart(2, '0')
        }.take(ACCOUNT_HEX_CHARS)

    private const val BYTE_MASK = 0xFF
    private const val HEX_RADIX = 16
}
