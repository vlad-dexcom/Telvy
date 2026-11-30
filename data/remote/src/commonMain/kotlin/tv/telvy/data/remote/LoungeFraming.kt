package tv.telvy.data.remote

import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readByte
import io.ktor.utils.io.readFully
import kotlinx.io.EOFException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/** One incoming array entry `[id, [name, payload...]]` of the bind channel (§3.3). */
internal class LoungeMessage(val arrayId: Long, val name: String, val payload: List<JsonElement>) {
    override fun toString(): String = "LoungeMessage($arrayId, $name)"
}

/** A chunk or message violated a §3.3 limit; the poll ends and the channel reconnects with backoff. */
internal class LoungeProtocolException(message: String) : Exception(message)

/**
 * Parser of the bind response stream: chunks `<decimal byte length>\n<JSON array>`, where the length counts the bytes
 * after the length line (recorded fixture `bind-open.txt`). Limits: length line ≤ 8 digits and ≤ 65 536, JSON depth
 * ≤ 16, every entry a `[number, [string, ...]]` array.
 */
internal object LoungeFraming {
    const val MAX_LENGTH_DIGITS: Int = 8
    const val MAX_CHUNK_BYTES: Int = 65_536
    const val MAX_DEPTH: Int = 16
    private const val NEWLINE: Byte = 0x0A
    private const val CR: Byte = 0x0D
    private const val ENTRY_SIZE = 2

    private val json = Json { ignoreUnknownKeys = true }

    /** Reads the next chunk; null at a clean end of stream (between chunks). */
    suspend fun readChunk(channel: ByteReadChannel): List<LoungeMessage>? {
        val length = readLength(channel) ?: return null
        val bytes = ByteArray(length)
        try {
            channel.readFully(bytes)
        } catch (_: EOFException) {
            throw LoungeProtocolException("Chunk shorter than its length")
        }
        return parseChunk(bytes.decodeToString())
    }

    /** Parses a complete chunk body (also used for whole response bodies of `POST bc/bind`). */
    fun parseChunk(text: String): List<LoungeMessage> {
        checkDepth(text)
        val root = try {
            json.parseToJsonElement(text)
        } catch (_: SerializationException) {
            throw LoungeProtocolException("Chunk is not JSON")
        }
        val entries = root as? JsonArray ?: throw LoungeProtocolException("Chunk is not an array")
        return entries.map(::parseEntry)
    }

    /** Parses a complete body that may hold several chunks (the `POST bc/bind` session-open response). */
    fun parseBody(body: String): List<LoungeMessage> {
        val bytes = body.encodeToByteArray()
        val messages = mutableListOf<LoungeMessage>()
        var offset = 0
        while (offset < bytes.size) {
            var newline = offset
            while (newline < bytes.size && bytes[newline] != NEWLINE) newline++
            val line = bytes.decodeToString(offset, newline).trim()
            if (line.isEmpty() && newline >= bytes.size) break
            val length = parseLength(line)
            val start = newline + 1
            if (start + length > bytes.size) throw LoungeProtocolException("Chunk shorter than its length")
            messages += parseChunk(bytes.decodeToString(start, start + length))
            offset = start + length
        }
        return messages
    }

    private suspend fun readLength(channel: ByteReadChannel): Int? {
        val digits = StringBuilder()
        while (true) {
            val byte = try {
                channel.readByte()
            } catch (_: EOFException) {
                if (digits.isEmpty()) return null
                throw LoungeProtocolException("Stream ended inside a length line")
            }
            when (byte) {
                NEWLINE -> if (digits.isNotEmpty()) return parseLength(digits.toString())
                CR -> Unit
                else -> {
                    digits.append(byte.toInt().toChar())
                    if (digits.length > MAX_LENGTH_DIGITS) throw LoungeProtocolException("Length line too long")
                }
            }
        }
    }

    private fun parseLength(line: String): Int {
        if (line.isEmpty() || line.length > MAX_LENGTH_DIGITS || !line.all { it in '0'..'9' }) {
            throw LoungeProtocolException("Invalid length line")
        }
        val length = line.toInt()
        if (length > MAX_CHUNK_BYTES) throw LoungeProtocolException("Chunk too large")
        return length
    }

    private fun checkDepth(text: String) {
        var depth = 0
        var inString = false
        var escaped = false
        for (c in text) {
            when {
                escaped -> escaped = false
                inString && c == '\\' -> escaped = true
                c == '"' -> inString = !inString
                inString -> Unit
                c == '[' || c == '{' -> if (++depth > MAX_DEPTH) throw LoungeProtocolException("JSON too deep")
                c == ']' || c == '}' -> depth--
            }
        }
    }

    private fun parseEntry(element: JsonElement): LoungeMessage {
        val entry = element as? JsonArray
        val id = (entry?.getOrNull(0) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
        val body = entry?.getOrNull(1) as? JsonArray
        val name = (body?.getOrNull(0) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        val wellFormed = entry?.size == ENTRY_SIZE && id != null && id >= 0
        if (!wellFormed || name == null) throw LoungeProtocolException("Malformed entry")
        return LoungeMessage(id, name, body.drop(1))
    }
}
