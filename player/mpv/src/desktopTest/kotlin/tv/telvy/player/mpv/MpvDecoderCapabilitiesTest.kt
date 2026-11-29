package tv.telvy.player.mpv

import tv.telvy.core.model.VideoCodec
import tv.telvy.player.api.DecoderSupport
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** AC-22: probe → DecoderSupport (§3.4); Software before the probe; probed once per process, off the caller thread. */
class MpvDecoderCapabilitiesTest {
    private val decoders = setOf("h264", "vp9", "libdav1d", "av1", "opus", "aac")

    @Test
    fun ac22MapsProbeResults() {
        val caps = MpvDecoderCapabilities(
            probe = {
                ProbeResult(
                    decoders,
                    mapOf(VideoCodec.H264 to "videotoolbox", VideoCodec.VP9 to "no", VideoCodec.AV1 to null),
                )
            },
            start = { it() },
        )
        assertEquals(DecoderSupport.Hardware, caps.video(VideoCodec.H264, 1920, 1080, 30, false))
        assertEquals(DecoderSupport.Software, caps.video(VideoCodec.H264, 7680, 4320, 30, false))
        assertEquals(DecoderSupport.Software, caps.video(VideoCodec.VP9, 1920, 1080, 60, false))
        assertEquals(DecoderSupport.Software, caps.video(VideoCodec.AV1, 1920, 1080, 30, false))
        assertEquals(DecoderSupport.Software, caps.audio("opus"))
        assertEquals(DecoderSupport.Software, caps.audio("mp4a.40.2"))
        assertEquals(DecoderSupport.Unsupported, caps.audio("vorbis")) // not in this decoder-list
        assertEquals(DecoderSupport.Unsupported, caps.audio("ac-3"))
    }

    @Test
    fun ac22MissingDecoderIsUnsupported() {
        val caps = MpvDecoderCapabilities(probe = { ProbeResult(setOf("h264", "opus"), emptyMap()) }, start = { it() })
        assertEquals(DecoderSupport.Unsupported, caps.video(VideoCodec.AV1, 1280, 720, 30, false))
        assertEquals(DecoderSupport.Unsupported, caps.video(VideoCodec.VP9, 1280, 720, 30, false))
        assertEquals(DecoderSupport.Software, caps.video(VideoCodec.H264, 1280, 720, 30, false))
    }

    @Test
    fun ac22SoftwareBeforeProbeCompletesProbedOnceOffTheCallerThread() {
        val calls = AtomicInteger()
        val release = CountDownLatch(1)
        val done = CountDownLatch(1)
        var probeThread: Thread? = null
        val caps = MpvDecoderCapabilities(
            probe = {
                calls.incrementAndGet()
                probeThread = Thread.currentThread()
                release.await(5, TimeUnit.SECONDS)
                ProbeResult(decoders, mapOf(VideoCodec.VP9 to "videotoolbox")).also { done.countDown() }
            },
        )
        repeat(10) { assertEquals(DecoderSupport.Software, caps.video(VideoCodec.VP9, 1920, 1080, 30, false)) }
        release.countDown()
        assertTrue(done.await(5, TimeUnit.SECONDS))
        Thread.sleep(50)
        assertEquals(DecoderSupport.Hardware, caps.video(VideoCodec.VP9, 1920, 1080, 30, false))
        caps.audio("opus")
        assertEquals(1, calls.get())
        assertNotEquals(Thread.currentThread(), probeThread)
        assertEquals("mpv-decoder-probe", probeThread?.name)
    }
}
