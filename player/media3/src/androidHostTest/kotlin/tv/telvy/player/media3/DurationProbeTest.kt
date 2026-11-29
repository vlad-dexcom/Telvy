package tv.telvy.player.media3

import org.junit.Test
import kotlin.random.Random
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Spec §3.1/§8 duration probe (part of AC-1/AC-3): parses the fixtures, and malformed or hostile input ends with
 * null (progressive fallback) instead of looping, over-reading or ignoring cancellation. Plain JVM: pure parsing.
 */
class DurationProbeTest {
    // Plain JVM (no Robolectric), so fixtures are read directly rather than through Media3Fixtures.
    private fun resource(name: String): ByteArray =
        checkNotNull(javaClass.classLoader?.getResourceAsStream("fixtures/$name")).use { it.readBytes() }

    private val json = String(resource("fixtures.json"))

    private fun segment(file: String, key: String): ByteArray {
        val match = Regex("\"$file\": \\{[^}]*\"$key\": \\[\\s*(\\d+),\\s*(\\d+)").find(json)!!
        val (first, last) = match.destructured
        return resource(file).copyOfRange(first.toInt(), last.toInt() + 1)
    }

    @Test
    fun ac3ParsesTheFixtureIndexes() {
        val sidx = assertNotNull(parseDuration(segment("audio_en.m4a", "index"), isWebm = false))
        assertTrue((sidx - 12.seconds).absoluteValue < 100.milliseconds, "$sidx")
        val webm = assertNotNull(parseDuration(segment("vp9_240.webm", "init"), isWebm = true))
        assertTrue((webm - 12.seconds).absoluteValue < 100.milliseconds, "$webm")
    }

    @Test(timeout = 5_000)
    fun ac3MalformedWebmSizesEndInsteadOfLooping() {
        val header = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x80.toByte())
        val segment = byteArrayOf(
            0x18, 0x53, 0x80.toByte(), 0x67,
            0x01, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
            0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
        )
        // Info (size 12) whose child claims 0xFFFFFFF7 bytes: truncated to Int this used to be -9 (skip backwards).
        val info = byteArrayOf(
            0x15, 0x49, 0xA9.toByte(), 0x66, 0x8C.toByte(),
            0xEC.toByte(), 0x01, 0, 0, 0, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xF7.toByte(), 0, 0,
        )
        assertNull(parseDuration(header + segment + info, isWebm = true))
        // Element sizes beyond the data, negative-after-truncation sizes and unknown sizes at the top level.
        val huge = byteArrayOf(
            0x1F, 0x43, 0xB6.toByte(), 0x75, 0x08, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xF7.toByte(),
        )
        assertNull(parseDuration(header + segment + huge, isWebm = true))
        assertNull(parseDuration(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x00), isWebm = true))
    }

    @Test(timeout = 10_000)
    fun ac3TruncatedAndRandomInputNeverThrowsOrHangs() {
        val webm = segment("vp9_240.webm", "init")
        val sidx = segment("audio_en.m4a", "index")
        for (length in webm.indices) parseDuration(webm.copyOf(length), isWebm = true)
        for (length in sidx.indices) parseDuration(sidx.copyOf(length), isWebm = false)
        val random = Random(7)
        repeat(2_000) {
            val bytes = random.nextBytes(random.nextInt(1, 512))
            parseDuration(bytes, isWebm = true)
            parseDuration(bytes, isWebm = false)
        }
    }

    @Test
    fun ac3ProbeHonoursInterruption() {
        Thread.currentThread().interrupt()
        try {
            assertNull(parseDuration(segment("vp9_240.webm", "init"), isWebm = true))
        } finally {
            Thread.interrupted()
        }
    }
}
