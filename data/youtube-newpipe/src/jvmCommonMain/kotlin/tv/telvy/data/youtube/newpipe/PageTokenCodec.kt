package tv.telvy.data.youtube.newpipe

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.schabi.newpipe.extractor.Page
import tv.telvy.data.youtube.api.PageToken
import java.util.Base64

/** NewPipe [Page] ⇄ opaque [PageToken]: `p1.` + Base64url(JSON of url, id, ids, body, cookies) (§3.4). */
internal object PageTokenCodec {
    private const val PREFIX = "p1."
    private const val MAX_TOKEN_LENGTH = 256 * 1024
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()

    fun encode(page: Page?): PageToken? {
        if (page == null) return null
        val json = buildJsonObject {
            put("url", page.url)
            put("id", page.id)
            page.ids?.let { ids -> put("ids", buildJsonArray { ids.forEach { add(JsonPrimitive(it)) } }) }
            page.body?.let { put("body", encoder.encodeToString(it)) }
            page.cookies?.let { cookies ->
                put("cookies", JsonObject(cookies.mapValues { (_, value) -> JsonPrimitive(value) }))
            }
        }
        return PageToken(PREFIX + encoder.encodeToString(json.toString().encodeToByteArray()))
    }

    /** Throws [MalformedPageTokenException] for anything this codec did not produce. */
    @Suppress("ThrowsCount")
    fun decode(token: PageToken): Page {
        val value = token.value
        if (!value.startsWith(PREFIX) || value.length > MAX_TOKEN_LENGTH) throw MalformedPageTokenException()
        return try {
            val json = Json.parseToJsonElement(decoder.decode(value.removePrefix(PREFIX)).decodeToString()).jsonObject
            val url = json["url"].stringOrNull()
            val id = json["id"].stringOrNull()
            val ids = json["ids"]?.jsonArray?.map { it.jsonPrimitive.content }
            val body = json["body"].stringOrNull()?.let(decoder::decode)
            val cookies = json["cookies"]?.jsonObject?.mapValues { (_, v) -> v.jsonPrimitive.content }
            if (url == null && ids == null) throw MalformedPageTokenException()
            Page(url, id, ids, cookies, body)
        } catch (e: MalformedPageTokenException) {
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
            throw MalformedPageTokenException(e)
        }
    }

    private fun JsonElement?.stringOrNull(): String? = when (this) {
        null, JsonNull -> null
        is JsonPrimitive -> if (isString) content else throw MalformedPageTokenException()
        is JsonArray, is JsonObject -> throw MalformedPageTokenException()
    }
}

/** Mapped to `AppError.Parsing` without any request. */
internal class MalformedPageTokenException(cause: Throwable? = null) : IllegalArgumentException(
    "Malformed page token",
    cause
)
