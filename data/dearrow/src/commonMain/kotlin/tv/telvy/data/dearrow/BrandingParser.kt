package tv.telvy.data.dearrow

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import tv.telvy.core.model.VideoId
import tv.telvy.data.thirdparty.api.BrandingThumbnail
import tv.telvy.data.thirdparty.api.VideoBrandingData
import kotlin.time.Duration.Companion.seconds

/** Malformed `/api/branding` body (not a JSON object keyed by video ID). */
internal class BrandingFormatException : IllegalStateException("Malformed DeArrow response")

/** DeArrow `/api/branding` parsing and title cleaning (spec §3.5.1). */
internal object BrandingParser {
    const val MAX_TITLE_LENGTH: Int = 200
    private val MARKER = Regex("""(^|\s)>(?=\S)""")
    private val SPACES = Regex("""\s+""")

    /**
     * Parses a `/api/branding/{prefix}` body into the trusted branding of every video of the bucket (spec §3.5.1);
     * videos without a trusted title or thumbnail are left out.
     */
    fun parseBucket(body: String): Map<String, VideoBrandingData> {
        val root = Json.parseToJsonElement(body) as? JsonObject ?: throw BrandingFormatException()
        return root.mapNotNull { (key, value) ->
            val id = VideoId.parseOrNull(key) ?: return@mapNotNull null
            val obj = value as? JsonObject ?: return@mapNotNull null
            val title = obj.firstTrusted("titles")
                ?.takeIf { it.flag("original") == false }
                ?.string("title")
                ?.let(::cleanTitle)
            val thumbnail = obj.firstTrusted("thumbnails")?.let(::thumbnailOf)
            if (title == null && thumbnail == null) null else key to VideoBrandingData(id, title, thumbnail)
        }.toMap()
    }

    /** The first element of [name], only if it is trusted: `locked == true || votes >= 0` (DeArrow API rule). */
    private fun JsonObject.firstTrusted(name: String): JsonObject? {
        val first = (this[name] as? JsonArray)?.firstOrNull() as? JsonObject ?: return null
        val votes = (first["votes"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
        return first.takeIf { it.flag("locked") == true || (votes != null && votes >= 0) }
    }

    @Suppress("ReturnCount")
    private fun thumbnailOf(entry: JsonObject): BrandingThumbnail? {
        if (entry.flag("original") == true) return BrandingThumbnail.Original
        val timestamp = (entry["timestamp"] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull ?: return null
        return if (timestamp.isFinite() && timestamp >= 0) BrandingThumbnail.Frame(timestamp.seconds) else null
    }

    private fun JsonObject.flag(name: String): Boolean? = (this[name] as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.string(name: String): String? =
        (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content

    /**
     * Untrusted community text (spec §3.5.1, plan §3 item 7): removes control characters (whitespace controls become
     * spaces) and bidi overrides/isolates, then DeArrow's `>` markers (a `>` that starts a word), collapses whitespace,
     * trims and truncates to [MAX_TITLE_LENGTH] characters. Blank → null.
     */
    @Suppress("ReturnCount")
    fun cleanTitle(raw: String): String? {
        val cleaned = StringBuilder(raw.length)
        raw.forEach { c ->
            when {
                c.isWhitespace() -> cleaned.append(' ')
                c.category == CharCategory.CONTROL || c.isBidiControl() -> Unit
                else -> cleaned.append(c)
            }
        }
        // Markers last, so a control or bidi character cannot hide a marker (e.g. "\u202E>word").
        val collapsed = cleaned.toString().replace(MARKER, "$1").replace(SPACES, " ").trim()
        if (collapsed.isEmpty()) return null
        if (collapsed.length <= MAX_TITLE_LENGTH) return collapsed
        val end = if (collapsed[MAX_TITLE_LENGTH - 1].isHighSurrogate()) MAX_TITLE_LENGTH - 1 else MAX_TITLE_LENGTH
        return collapsed.substring(0, end).trimEnd()
    }

    private fun Char.isBidiControl(): Boolean = this in '\u202A'..'\u202E' || this in '\u2066'..'\u2069'
}
