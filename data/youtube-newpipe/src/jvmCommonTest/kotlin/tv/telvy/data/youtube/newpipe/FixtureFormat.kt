package tv.telvy.data.youtube.newpipe

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.File
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Recorded HTTP exchanges: `<scenario>/NNNN.json.gz` per exchange (method, url, request body hash, status, response
 * headers, body). Bodies above [SHARED_BODY_THRESHOLD] bytes (player JS) are stored once, content-addressed, in
 * `_shared/<sha256>.txt.gz` next to the scenario directories (§7 decision 10) and referenced by `bodyRef`.
 */
internal data class Exchange(
    val method: String,
    val url: String,
    val requestBodySha256: String?,
    val status: Int,
    val message: String,
    val headers: Map<String, List<String>>,
    val body: String,
    val latestUrl: String,
)

internal object FixtureFormat {
    const val SHARED_DIR = "_shared"
    private const val SHARED_BODY_THRESHOLD = 256 * 1024
    private val json = Json { prettyPrint = false }

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun exchangeFiles(dir: File): List<File> =
        dir.listFiles { file -> file.name.endsWith(".json.gz") }.orEmpty().sortedBy { it.name }

    fun read(file: File): Exchange {
        val obj = json.parseToJsonElement(gunzip(file)).jsonObject
        val body = obj["body"]?.jsonPrimitive?.content
            ?: gunzip(File(sharedDir(checkNotNull(file.absoluteFile.parentFile)), "${obj.string("bodyRef")}.txt.gz"))
        return Exchange(
            method = obj.string("method"),
            url = obj.string("url"),
            requestBodySha256 = obj["requestBodySha256"]?.jsonPrimitive?.takeIf { it.isString }?.content,
            status = obj["status"]!!.jsonPrimitive.int,
            message = obj["message"]?.jsonPrimitive?.content.orEmpty(),
            headers = obj["headers"]?.jsonObject.orEmpty()
                .mapValues { (_, v) -> v.jsonArray.map { it.jsonPrimitive.content } },
            body = body,
            latestUrl = obj.string("latestUrl"),
        )
    }

    fun write(dir: File, index: Int, exchange: Exchange) {
        dir.mkdirs()
        val bodyBytes = exchange.body.encodeToByteArray()
        val shared = bodyBytes.size > SHARED_BODY_THRESHOLD
        val bodyRef = if (shared) sha256(bodyBytes) else null
        if (bodyRef != null) {
            val sharedFile = File(sharedDir(dir.absoluteFile).apply { mkdirs() }, "$bodyRef.txt.gz")
            if (!sharedFile.exists()) gzip(sharedFile, exchange.body)
        }
        val obj = buildJsonObject {
            put("method", exchange.method)
            put("url", exchange.url)
            put("requestBodySha256", exchange.requestBodySha256)
            put("status", exchange.status)
            put("message", exchange.message)
            putJsonObject("headers") {
                exchange.headers.forEach { (name, values) ->
                    putJsonArray(name) { values.forEach { add(JsonPrimitive(it)) } }
                }
            }
            if (bodyRef != null) put("bodyRef", bodyRef) else put("body", exchange.body)
            put("latestUrl", exchange.latestUrl)
        }
        gzip(File(dir, "%04d.json.gz".format(index)), obj.toString())
    }

    private fun sharedDir(scenarioDir: File): File = File(checkNotNull(scenarioDir.parentFile), SHARED_DIR)

    private fun JsonObject.string(key: String): String = this[key]!!.jsonPrimitive.content

    private fun gunzip(file: File): String = GZIPInputStream(file.inputStream()).use { it.readBytes().decodeToString() }

    private fun gzip(file: File, text: String) {
        GZIPOutputStream(file.outputStream()).use { it.write(text.encodeToByteArray()) }
    }
}
