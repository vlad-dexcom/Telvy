@file:Suppress("MagicNumber")
@file:OptIn(ExperimentalTestApi::class)

package tv.telvy.player.mpv

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import com.sun.jna.Pointer
import tv.telvy.player.api.PlaybackPreferences
import tv.telvy.player.api.PlaybackStatus
import tv.telvy.player.api.ui.ScaleMode
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Software render path inside Compose (AC-27), GL→software fallback (AC-28), render context lifetime (AC-29). */
@Suppress("TooManyFunctions") // one function per AC case
class MpvVideoSurfaceTest {
    private val server = FixtureServer()
    private val controllers = mutableListOf<MpvPlayerController>()
    private val prefs = PlaybackPreferences(allowSoftwareDecoding = true)

    @AfterTest
    fun tearDown() {
        controllers.forEach { it.release() }
        controllers.forEach { it.awaitReleased() }
    }

    private fun controller(
        mode: RenderMode,
        gl: GlContextFactory = GlContextFactory.Default,
    ): MpvPlayerController = requireRuntime().createController(
        httpClient = server.client(),
        dispatchers = TestDispatchers,
        renderMode = mode,
        userAgent = "Telvy/Test",
        profile = MpvOptions.Profile.Test,
        glContextFactory = gl,
    ).also { controllers += it }

    private fun near(actual: Int, expected: Int, tolerance: Int = 14): Boolean {
        val channels = listOf(16, 8, 0).map { shift ->
            abs(((actual shr shift) and 0xff) - ((expected shr shift) and 0xff))
        }
        return channels.all { it <= tolerance }
    }

    private fun renderSolid(scaleMode: ScaleMode): Triple<Int, Int, Int> {
        var result = Triple(0, 0, 0)
        runComposeUiTest {
            val c = controller(RenderMode.Software)
            setContent { MpvVideoSurface(c.renderHost, Modifier.size(320.dp, 320.dp), scaleMode) }
            c.load(FixtureServer.singleVideoItem("solid-180p.webm"), prefs, playWhenReady = false)
            waitUntil(timeoutMillis = 15_000) {
                c.state.value.status == PlaybackStatus.Ready && c.diagnostics.value.renderPath == RenderPath.Software &&
                    sampleCenter(this) != 0
            }
            Thread.sleep(500)
            mainClock.advanceTimeByFrame()
            val pixels = onRoot().captureToImage().toPixelMap()
            fun argb(x: Int, y: Int) = pixels[x, y].let {
                ((it.red * 255).toInt() shl 16) or ((it.green * 255).toInt() shl 8) or (it.blue * 255).toInt()
            }
            val center = argb(pixels.width / 2, pixels.height / 2)
            result = Triple(center, argb(pixels.width / 2, 5), argb(5, pixels.height - 5))
        }
        return result
    }

    private fun sampleCenter(test: androidx.compose.ui.test.ComposeUiTest): Int {
        val map = test.onRoot().captureToImage().toPixelMap()
        val c = map[map.width / 2, map.height / 2]
        return ((c.red * 255).toInt() shl 16) or ((c.green * 255).toInt() shl 8) or (c.blue * 255).toInt()
    }

    @Test
    fun ac27SoftwarePathShowsTheFrameWithLetterboxForFit() {
        requireRuntime()
        val (center, top, _) = renderSolid(ScaleMode.Fit)
        assertTrue(near(center, 0x3366CC), "center ${center.toString(16)}")
        assertTrue(near(top, 0x000000, tolerance = 16), "letterbox ${top.toString(16)}")
    }

    @Test
    fun ac27ZoomFillsTheSurfaceWithoutLetterbox() {
        requireRuntime()
        val (center, top, corner) = renderSolid(ScaleMode.Zoom)
        assertTrue(near(center, 0x3366CC), "center ${center.toString(16)}")
        assertTrue(near(top, 0x3366CC), "top ${top.toString(16)}")
        assertTrue(near(corner, 0x3366CC), "corner ${corner.toString(16)}")
    }

    @Test
    fun ac28AutoFallsBackToSoftwareWhenGlFails() {
        for (failing in listOf(GlContextFactory { null }, GlContextFactory { error("driver error") })) {
            val c = controller(RenderMode.Auto, failing)
            val renderer = c.attachRenderer()
            val deadline = System.currentTimeMillis() + 5_000
            while (renderer.path == null && System.currentTimeMillis() < deadline) Thread.sleep(20)
            assertEquals(RenderPath.Software, renderer.path)
            assertEquals(RenderPath.Software, c.diagnostics.value.renderPath)
        }
    }

    /** Counts create/free around the real render API (AC-29). */
    private class SpyRenderApi(private val real: RenderApi) : RenderApi by real {
        val created = AtomicInteger()
        val freed = AtomicInteger()

        override fun create(mpv: Pointer, apiType: String, glInit: MpvOpenGlInitParams?): Pointer? =
            real.create(mpv, apiType, glInit)?.also { created.incrementAndGet() }

        override fun free(ctx: Pointer) {
            freed.incrementAndGet()
            real.free(ctx)
        }
    }

    @Test
    fun ac29LeavingCompositionFreesTheContextOnceAndReenteringCreatesANewOne() = runComposeUiTest {
        val c = controller(RenderMode.Software)
        val spy = SpyRenderApi(LibRenderApi(c.handle.lib))
        val host = object : RenderHost by c.renderHost {
            override fun createRenderer(onFrame: () -> Unit): MpvRenderer {
                lateinit var created: MpvRenderer
                created = MpvRenderer(
                    handle = handle, mode = renderMode, glFactory = glContextFactory,
                    onPath = { path -> onRendererChanged(created.takeIf { path != null }, path) },
                    onFrame = onFrame, renderApi = spy, videoSize = { videoSize },
                )
                return created
            }
        }
        var shown by mutableStateOf(true)
        setContent { if (shown) MpvVideoSurface(host, Modifier.size(160.dp, 90.dp), ScaleMode.Fit) }
        c.load(FixtureServer.item(), prefs, playWhenReady = true)
        waitUntil(timeoutMillis = 15_000) { c.state.value.status == PlaybackStatus.Ready && spy.created.get() == 1 }
        shown = false
        waitForIdle()
        waitUntil(timeoutMillis = 5_000) { spy.freed.get() == 1 }
        val position = c.progress.value.position
        Thread.sleep(1_000)
        assertTrue(c.progress.value.position > position, "playback continues without a surface")
        assertEquals(PlaybackStatus.Ready, c.state.value.status)
        shown = true
        waitForIdle()
        waitUntil(timeoutMillis = 5_000) { spy.created.get() == 2 }
        assertEquals(1, spy.freed.get())
        assertTrue(c.state.value.isPlaying)
    }

    @Test
    fun rendererOfAnotherEngineIsANoOpBox() = runComposeUiTest {
        val other = tv.telvy.player.testing.FakePlayerController()
        setContent { MpvVideoSurfaceRenderer.VideoSurface(other, Modifier.size(10.dp, 10.dp), ScaleMode.Fit) }
        waitForIdle()
        onRoot().assertExists()
    }

    /** GL works at creation but fails while rendering (driver error / lost context): continue on software (§3.5). */
    @Test
    fun ac28GlFailureAfterCreationFallsBackToSoftware() {
        val c = controller(RenderMode.Auto)
        val failing = object : RenderApi by LibRenderApi(c.handle.lib) {
            override fun renderGl(ctx: Pointer, fbo: Int, width: Int, height: Int): Int =
                error("simulated GL driver error")
        }
        // Loaded first: the untracked renderer then enables video when it attaches (vid=auto).
        c.load(FixtureServer.item(), prefs, playWhenReady = true)
        val paths = java.util.concurrent.CopyOnWriteArrayList<RenderPath?>()
        lateinit var renderer: MpvRenderer
        renderer = MpvRenderer(
            handle = c.handle,
            mode = RenderMode.Auto,
            onPath = { path ->
                paths += path
                c.renderHost.onRendererChanged(renderer.takeIf { path != null }, path)
            },
            onFrame = {},
            renderApi = failing,
            videoSize = { null },
        )
        try {
            renderer.setViewport(320, 180, fit = true)
            val deadline = System.currentTimeMillis() + 5_000
            while (paths.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(20)
            org.junit.Assume.assumeTrue("no OpenGL context here", paths.firstOrNull() == RenderPath.OpenGlReadback)
            val until = System.currentTimeMillis() + 15_000
            while (renderer.frames.acquireFront() == null && System.currentTimeMillis() < until) Thread.sleep(20)
            assertEquals(listOf(RenderPath.OpenGlReadback, RenderPath.Software), paths.toList())
            assertEquals(RenderPath.Software, renderer.path)
            assertTrue(renderer.frames.acquireFront() != null, "software frames after the GL failure")
        } finally {
            renderer.close()
        }
    }
}
