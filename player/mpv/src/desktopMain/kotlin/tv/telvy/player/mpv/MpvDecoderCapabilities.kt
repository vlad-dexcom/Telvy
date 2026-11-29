// detekt 1.23 resolves types with its Kotlin 2.0 frontend and misreads `?: return`, `synchronized` and
// inline suspend calls (false UnreachableCode/RedundantSuspendModifier).
@file:Suppress("UnreachableCode")

package tv.telvy.player.mpv

import tv.telvy.core.common.Log
import tv.telvy.core.model.VideoCodec
import tv.telvy.player.api.DecoderCapabilities
import tv.telvy.player.api.DecoderSupport
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Result of probing mpv once (§3.4). */
internal data class ProbeResult(
    /** ffmpeg decoder names (`decoder-list`), e.g. "h264", "libdav1d", "opus". */
    val decoders: Set<String>,
    /** `hwdec-current` per codec while playing the bundled 1080p fixture; "no"/null = software. */
    val hwdec: Map<VideoCodec, String?>,
)

internal fun interface DecoderProbe {
    fun probe(): ProbeResult
}

/**
 * `DecoderCapabilities` from mpv (spec §3.4, AC-22): probed lazily once per process on a background thread; until the
 * probe finishes, codecs whose decoder exists in `decoder-list` (or all three, before even that is known) answer
 * `Software`, which Desktop allows (`allowSoftwareDecoding = true`).
 */
internal class MpvDecoderCapabilities(
    private val probe: DecoderProbe,
    private val start: (() -> Unit) -> Unit = { body ->
        thread(
            name = "mpv-decoder-probe",
            isDaemon = true
        ) { body() }
    },
) : DecoderCapabilities {
    @Volatile
    private var result: ProbeResult? = null
    private val started = AtomicBoolean(false)

    private fun ensureStarted() {
        if (started.compareAndSet(false, true)) {
            start {
                result = runCatching { probe.probe() }
                    .onFailure { Log.w(LogTag, it) { "decoder probe failed" } }
                    .getOrDefault(ProbeResult(DEFAULT_DECODERS, emptyMap()))
            }
        }
    }

    @Suppress("ReturnCount") // guard clauses
    override fun video(codec: VideoCodec, width: Int, height: Int, fps: Int, hdr: Boolean): DecoderSupport {
        ensureStarted()
        val probed = result ?: return DecoderSupport.Software
        if (VIDEO_DECODERS.getValue(codec).none { it in probed.decoders }) return DecoderSupport.Unsupported
        val hw = probed.hwdec[codec]?.takeIf { it != "no" && it.isNotEmpty() }
        return if (hw != null && height <= MAX_HW_HEIGHT) DecoderSupport.Hardware else DecoderSupport.Software
    }

    @Suppress("ReturnCount") // guard clauses
    override fun audio(codecName: String): DecoderSupport {
        ensureStarted()
        val name = codecName.lowercase()
        val decoder = when {
            name == "opus" -> "opus"
            name.startsWith("mp4a") || name == "aac" -> "aac"
            name == "vorbis" -> "vorbis"
            else -> return DecoderSupport.Unsupported
        }
        val decoders = result?.decoders ?: return DecoderSupport.Software
        return if (decoder in decoders) DecoderSupport.Software else DecoderSupport.Unsupported
    }

    companion object {
        const val MAX_HW_HEIGHT: Int = 2160
        val VIDEO_DECODERS: Map<VideoCodec, List<String>> = mapOf(
            VideoCodec.AV1 to listOf("libdav1d", "av1"),
            VideoCodec.VP9 to listOf("vp9"),
            VideoCodec.H264 to listOf("h264"),
        )
        private val DEFAULT_DECODERS = setOf("h264", "vp9", "libdav1d", "opus", "aac", "vorbis")
    }
}

/** Real probe: plays a bundled 1-second 1080p fixture per codec with vo=null/ao=null/hwdec=auto-safe. */
internal class MpvProbe(private val runtime: MpvRuntime) : DecoderProbe {
    override fun probe(): ProbeResult {
        val hwdec = mutableMapOf<VideoCodec, String?>()
        var decoders = emptySet<String>()
        for (codec in VideoCodec.entries) {
            val resource = "/tv/telvy/player/mpv/probe/${codec.name.lowercase()}-1080p.mkv"
            val bytes = MpvProbe::class.java.getResourceAsStream(resource)?.use { it.readBytes() } ?: continue
            val file = Files.createTempFile("telvy-probe", ".mkv")
            try {
                Files.write(file, bytes)
                val result = probeFile(file.toString())
                decoders = result.first
                hwdec[codec] = result.second
            } finally {
                Files.deleteIfExists(file)
            }
        }
        return ProbeResult(decoders, hwdec)
    }

    private fun probeFile(path: String): Pair<Set<String>, String?> {
        val loaded = java.util.concurrent.CountDownLatch(1)
        val handle = MpvHandle(
            lib = runtime.lib,
            profile = MpvOptions.Profile.Production,
            userAgent = "Telvy",
            extraOptions = listOf("vo" to "null", "ao" to "null", "pause" to "no"),
        ) { event -> if (event.eventId == MpvLib.EVENT_PLAYBACK_RESTART) loaded.countDown() }
        return try {
            handle.command("loadfile", path)
            loaded.await(PROBE_TIMEOUT_S, java.util.concurrent.TimeUnit.SECONDS)
            val decoders = handle.getString("decoder-list")?.let(::decoderNames).orEmpty()
            decoders to handle.getString("hwdec-current")
        } finally {
            handle.destroy()
        }
    }

    private companion object {
        const val PROBE_TIMEOUT_S = 5L

        /** `decoder-list` printed as a string is a list of `{codec, driver, description}`; extract drivers. */
        fun decoderNames(raw: String): Set<String> =
            Regex("\"driver\":\"([^\"]+)\"").findAll(raw).map { it.groupValues[1] }.toSet()
                .ifEmpty { raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet() }
    }
}
