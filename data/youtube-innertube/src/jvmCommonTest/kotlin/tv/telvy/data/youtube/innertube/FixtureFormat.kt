package tv.telvy.data.youtube.innertube

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.File
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * One recorded exchange (spec §3.4): `fixtures/<scenario>/NNNN.json.gz` with method, URL without query, endpoint,
 * the request key replay matches on, the scrubbed request-body digest, status and body. Synthetic fixtures (built
 * from documented TV response shapes, see the README of this directory) have no digest.
 */
internal data class Exchange(
    val method: String,
    val url: String,
    val endpoint: String,
    val key: String,
    val requestBodySha256: String?,
    val status: Int,
    val body: String,
)

internal object FixtureFormat {
    val root = File("src/jvmCommonTest/resources/fixtures")
    private val json = Json { prettyPrint = false }

    fun scenario(name: String): List<Exchange> {
        val dir = File(root, name)
        val files = dir.listFiles { file -> file.name.endsWith(".json.gz") }.orEmpty().sortedBy { it.name }
        check(files.isNotEmpty()) { "No fixtures for scenario $name" }
        return files.map(::read)
    }

    fun read(file: File): Exchange {
        val obj = json.parseToJsonElement(gunzip(file)).jsonObject
        return Exchange(
            method = obj.string("method"),
            url = obj.string("url"),
            endpoint = obj.string("endpoint"),
            key = obj.string("key"),
            requestBodySha256 = (obj["requestBodySha256"] as? JsonPrimitive)?.takeIf { it.isString }?.content,
            status = obj["status"]!!.jsonPrimitive.int,
            body = obj.string("body"),
        )
    }

    fun write(dir: File, index: Int, exchange: Exchange) {
        dir.mkdirs()
        val obj = buildJsonObject {
            put("method", exchange.method)
            put("url", exchange.url)
            put("endpoint", exchange.endpoint)
            put("key", exchange.key)
            put("requestBodySha256", exchange.requestBodySha256)
            put("status", exchange.status)
            put("body", exchange.body)
        }
        GZIPOutputStream(File(dir, "%04d.json.gz".format(index)).outputStream()).use {
            it.write(obj.toString().encodeToByteArray())
        }
    }

    fun gunzip(file: File): String = GZIPInputStream(file.inputStream()).use { it.readBytes().decodeToString() }

    fun sha256(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString("") { "%02x".format(it) }

    /**
     * What replay matches on, besides the endpoint: `browseId`, `continuation`, `videoId`, the first `videoIds` /
     * `channelIds` entry, `target.videoId`, or `playlistId/action/videoId` of an `edit_playlist` action.
     */
    fun requestKey(body: String?): String {
        val obj = body?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() } ?: return ""
        fun str(o: JsonObject?, k: String) = (o?.get(k) as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
        fun first(k: String) = ((obj[k] as? JsonArray)?.firstOrNull() as? JsonPrimitive)?.content
        val action = (obj["actions"] as? JsonArray)?.firstOrNull() as? JsonObject
        return str(obj, "browseId") ?: str(obj, "continuation") ?: str(obj, "videoId") ?: first("videoIds")
            ?: first("channelIds") ?: str(obj["target"] as? JsonObject, "videoId")
            ?: action?.let {
                val video = str(it, "addedVideoId") ?: str(it, "removedVideoId")
                "${str(obj, "playlistId")}/${str(it, "action")}/$video"
            } ?: ""
    }

    private fun JsonObject.string(key: String): String = this[key]!!.jsonPrimitive.content
}
