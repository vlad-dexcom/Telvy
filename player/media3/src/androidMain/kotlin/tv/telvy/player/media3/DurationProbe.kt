@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class) // Telvy pins one Media3 version

package tv.telvy.player.media3

import androidx.core.net.toUri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceUtil
import androidx.media3.datasource.DataSpec
import tv.telvy.core.model.AudioStream
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Media duration for the MPD's `mediaPresentationDuration` (spec §3.1): Media3's DashManifestParser rejects a static
 * MPD without one, and `StreamInfo` has no duration yet. Reads the audio stream's index through [StreamDataSource]
 * (same headers/redirect rules as playback): the fMP4 `sidx` (sum of subsegment durations) or, for WebM, the
 * `Segment/Info` duration in the init range. Returns null if the index cannot be parsed.
 */
internal fun probeDuration(dataSources: DataSource.Factory, audio: AudioStream): Duration? {
    val isWebm = baseMimeType(audio.mimeType).endsWith("webm", ignoreCase = true)
    val range = (if (isWebm) audio.initRange else audio.indexRange)
        ?.takeIf { it.first >= 0 && it.last >= it.first && it.last - it.first < MaxProbeBytes }
        ?: return null
    val bytes = read(dataSources.createDataSource(), audio.url, range)
    return parseDuration(bytes, isWebm)
}

/** Parses an fMP4 `sidx` or a WebM init segment; null for anything malformed (never loops or over-reads). */
internal fun parseDuration(bytes: ByteArray, isWebm: Boolean): Duration? =
    runCatching { if (isWebm) webmDuration(bytes) else sidxDuration(bytes) }.getOrNull()
        ?.takeIf { it.isPositive() && it.isFinite() }

/** Index/init segments are a few KiB; a larger (server-provided) range is not read. */
internal const val MaxProbeBytes: Long = 512L * 1024

private fun read(source: DataSource, url: String, range: LongRange): ByteArray = try {
    val length = range.last - range.first + 1
    source.open(DataSpec.Builder().setUri(url.toUri()).setPosition(range.first).setLength(length).build())
    DataSourceUtil.readToEnd(source)
} finally {
    source.close()
}

private const val BoxTypeSidx = 0x73696478 // "sidx"
private const val FlagsAndReferenceIdSize = 7
private const val Version0TimesSize = 8
private const val Version1TimesSize = 16
private const val UInt32Mask = 0xffffffffL
private const val UInt16Mask = 0xffff

/** ISO/IEC 14496-12 §8.16.3: sum of `subsegment_duration` / `timescale`. */
internal fun sidxDuration(bytes: ByteArray): Duration? {
    val buffer = ByteBuffer.wrap(bytes)
    buffer.int // box size
    if (buffer.int != BoxTypeSidx) return null
    val version = buffer.get().toInt()
    buffer.position(buffer.position() + FlagsAndReferenceIdSize)
    val timescale = buffer.int.toLong() and UInt32Mask
    buffer.position(buffer.position() + if (version == 0) Version0TimesSize else Version1TimesSize)
    buffer.short // reserved
    val count = buffer.short.toInt() and UInt16Mask
    var total = 0L
    repeat(count) {
        buffer.int // reference type + size
        total += buffer.int.toLong() and UInt32Mask
        buffer.int // SAP
    }
    return if (timescale == 0L || count == 0) null else (total.toDouble() / timescale).seconds
}

private const val EbmlSegment = 0x18538067L
private const val EbmlInfo = 0x1549A966L
private const val EbmlTimecodeScale = 0x2AD7B1L
private const val EbmlDuration = 0x4489L
private const val DefaultTimecodeScale = 1_000_000L
private const val FloatSize = 4
private const val MaxVintLength = 8
private const val ByteMask = 0xff
private const val VintMarker = 0x80
private const val BitsPerByte = 8

/** Matroska `Segment/Info/Duration` × `TimecodeScale` (ns). */
internal fun webmDuration(bytes: ByteArray): Duration? {
    val reader = EbmlReader(bytes)
    reader.skipElement() // EBML header
    if (reader.id() != EbmlSegment) return null
    reader.size()
    var duration: Duration? = null
    while (duration == null && reader.hasMore()) {
        val id = reader.id()
        val size = reader.size()
        if (id == EbmlInfo) duration = reader.infoDuration(reader.position + size) else reader.skip(size)
    }
    return duration
}

private fun EbmlReader.infoDuration(end: Long): Duration? {
    require(end <= size) { "Info element exceeds the segment" }
    var scale = DefaultTimecodeScale
    var ticks: Double? = null
    while (position < end) {
        val child = id()
        val childSize = size()
        require(position + childSize <= end) { "Child element exceeds Info" }
        when (child) {
            EbmlTimecodeScale -> scale = uint(childSize)
            EbmlDuration -> ticks = float(childSize)
            else -> skip(childSize)
        }
    }
    return ticks?.let { (it * scale).toLong().nanoseconds }
}

/**
 * Bounds-checked EBML reader: every read and skip stays inside [bytes] and moves forward, and the probe thread's
 * interruption is honoured, so malformed or hostile input ends with an exception instead of a loop.
 */
private class EbmlReader(private val bytes: ByteArray) {
    var position: Long = 0
        private set

    val size: Long get() = bytes.size.toLong()

    fun hasMore(): Boolean = position < bytes.size

    private fun byte(): Int {
        require(position < bytes.size) { "Truncated EBML" }
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Duration probe cancelled")
        return bytes[position.toInt()].toInt().also { position++ } and ByteMask
    }

    private fun vint(keepMarker: Boolean): Long {
        val first = byte()
        var length = 1
        while (length <= MaxVintLength && first and (VintMarker shr (length - 1)) == 0) length++
        require(length <= MaxVintLength) { "Invalid EBML vint" }
        var value = if (keepMarker) first.toLong() else (first and (ByteMask shr length)).toLong()
        repeat(length - 1) { value = (value shl BitsPerByte) or byte().toLong() }
        return value
    }

    fun id(): Long = vint(keepMarker = true)

    fun size(): Long = vint(keepMarker = false)

    fun skip(count: Long) {
        require(count >= 0 && position + count <= bytes.size) { "EBML element exceeds the data" }
        position += count
    }

    fun skipElement() {
        id()
        skip(size())
    }

    fun uint(size: Long): Long {
        require(size in 1..MaxVintLength) { "Invalid EBML integer size" }
        var value = 0L
        repeat(size.toInt()) { value = (value shl BitsPerByte) or byte().toLong() }
        return value
    }

    fun float(size: Long): Double {
        require(size == FloatSize.toLong() || size == MaxVintLength.toLong()) { "Invalid EBML float size" }
        val raw = uint(size)
        return if (size == FloatSize.toLong()) Float.fromBits(raw.toInt()).toDouble() else Double.fromBits(raw)
    }
}
