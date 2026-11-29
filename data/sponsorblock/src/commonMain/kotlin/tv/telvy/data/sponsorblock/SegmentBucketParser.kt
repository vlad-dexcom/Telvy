package tv.telvy.data.sponsorblock

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import tv.telvy.core.model.Segment
import kotlin.time.Duration.Companion.seconds

/** A segment as fetched; the UUID is kept only for the "viewed" ping and never leaves this module. */
internal class FetchedSegment(val uuid: String, val segment: Segment)

/** Malformed `/api/skipSegments` body (not a JSON array of videos). */
internal class SegmentsFormatException : IllegalStateException("Malformed SponsorBlock response")

/**
 * Parses a `/api/skipSegments/{prefix}` body into `videoID → segments` for every video of the bucket (spec §3.3.1).
 * Keeps a segment only if `actionType == "skip"`, the category is known, both bounds are finite and
 * `0 ≤ start < end`. Throws [SegmentsFormatException] (or a serialization exception) for malformed JSON.
 */
internal fun parseSegmentBucket(body: String): Map<String, List<FetchedSegment>> {
    val root = Json.parseToJsonElement(body) as? JsonArray ?: throw SegmentsFormatException()
    val result = LinkedHashMap<String, List<FetchedSegment>>()
    root.forEach { video ->
        val obj = video as? JsonObject
        val id = obj?.string("videoID")
        if (obj != null && id != null) {
            val segments = (obj["segments"] as? JsonArray).orEmpty().mapNotNull { parseSegment(it as? JsonObject) }
            result[id] = result[id].orEmpty() + segments
        }
    }
    return result
}

@Suppress("ReturnCount")
private fun parseSegment(obj: JsonObject?): FetchedSegment? {
    if (obj == null || obj.string("actionType") != "skip") return null
    val category = obj.string("category")?.let(::categoryOfApiName) ?: return null
    val uuid = obj.string("UUID") ?: return null
    val bounds = obj["segment"] as? JsonArray ?: return null
    if (bounds.size != 2) return null
    val start = (bounds[0] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull ?: return null
    val end = (bounds[1] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull ?: return null
    val valid = start.isFinite() && end.isFinite() && start in 0.0..<end
    if (!valid) return null
    return FetchedSegment(uuid, Segment(start.seconds, end.seconds, category))
}

private fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
