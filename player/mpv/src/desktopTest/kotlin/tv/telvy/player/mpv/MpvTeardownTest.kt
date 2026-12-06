@file:Suppress("MagicNumber")

package tv.telvy.player.mpv

import com.sun.jna.Memory
import com.sun.jna.Pointer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import tv.telvy.player.api.PlaybackPreferences
import tv.telvy.player.api.PlaybackStatus
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * Teardown order (spec §3.5 "Lifecycle"): no render context may outlive the core. libmpv aborts the whole process in
 * `mpv_terminate_destroy` → `mp_clients_destroy` ("Broken API use: mpv_render_context_free() not called.") otherwise.
 */
class MpvTeardownTest {
    /** A libmpv stand-in recording the calls that matter for the teardown order; no natives needed. */
    private class FakeMpv {
        val calls = CopyOnWriteArrayList<String>()
        private val wakeups = Semaphore(0)

        val lib = Proxy.newProxyInstance(MpvLib::class.java.classLoader, arrayOf(MpvLib::class.java)) { proxy, m, a ->
            when (m.name) {
                "mpv_create" -> Memory(8)
                // EVENT_NONE once woken: the event loop then sees `destroyed` and exits.
                "mpv_wait_event" -> {
                    wakeups.acquire()
                    Memory(EVENT_SIZE).apply { clear() }
                }
                "mpv_wakeup" -> wakeups.release().let { null }
                "mpv_terminate_destroy" -> calls.add("terminate").let { null }
                "mpv_error_string" -> ""
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === a?.firstOrNull()
                "toString" -> "FakeMpv"
                else -> when (m.returnType) {
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    else -> null
                }
            }
        } as MpvLib

        fun handle() = MpvHandle(lib, MpvOptions.Profile.Test, "Telvy/Test", caFile = null) {}
    }

    /** A software render context whose render call blocks until [unblock], like a render waiting on the core. */
    private class BlockingRenderApi(private val calls: MutableList<String>) : RenderApi {
        val rendering = CountDownLatch(1)
        val unblock = CountDownLatch(1)

        override fun create(mpv: Pointer, apiType: String, glInit: MpvOpenGlInitParams?): Pointer =
            Memory(8).also { calls += "create" }

        override fun setUpdateCallback(ctx: Pointer, callback: MpvLib.UpdateCallback?) = Unit

        override fun update(ctx: Pointer): Long = MpvLib.RENDER_UPDATE_FRAME

        override fun renderSoftware(ctx: Pointer, frame: Frame): Int {
            rendering.countDown()
            unblock.await()
            return 0
        }

        override fun renderGl(ctx: Pointer, fbo: Int, width: Int, height: Int): Int = error("software only")

        override fun reportSwap(ctx: Pointer) = Unit

        override fun free(ctx: Pointer) {
            calls += "free"
        }
    }

    private fun renderer(handle: MpvHandle, api: RenderApi) =
        MpvRenderer(handle, RenderMode.Software, onPath = { _, _ -> }, onFrame = {}, renderApi = api)
            .apply { setViewport(16, 16, fit = true) }

    @Test
    fun destroyFreesARenderContextNobodyClosedBeforeTerminating() {
        val mpv = FakeMpv()
        val handle = mpv.handle()
        val api = BlockingRenderApi(mpv.calls)
        renderer(handle, api) // never closed by its owner, like an untracked surface renderer
        api.rendering.await()

        val destroyer = thread { handle.destroy() }
        destroyer.join(BLOCKED_CHECK_MS)
        assertTrue(destroyer.isAlive, "destroy must wait while the render context is in use")
        assertFalse("terminate" in mpv.calls, "mpv_terminate_destroy before mpv_render_context_free aborts libmpv")

        api.unblock.countDown()
        destroyer.join()
        assertEquals(listOf("create", "free", "terminate"), mpv.calls.toList())
        assertEquals(0, handle.liveRenderContexts)
        assertFalse(handle.eventThreadAlive)
    }

    @Test
    fun everyCloseCallerWaitsForTheFreeNotOnlyTheFirst() {
        val mpv = FakeMpv()
        val handle = mpv.handle()
        val api = BlockingRenderApi(mpv.calls)
        val r = renderer(handle, api)
        api.rendering.await()

        // E.g. a surface leaving composition and release() closing the same renderer concurrently.
        val closers = List(2) { i -> thread { r.close().also { mpv.calls += "closed$i" } } }
        closers.forEach { it.join(BLOCKED_CHECK_MS) }
        assertTrue(closers.all { it.isAlive }, "close() returned before the render context was freed")

        api.unblock.countDown()
        closers.forEach { it.join() }
        handle.destroy()
        assertEquals(listOf("create", "free"), mpv.calls.take(2))
        assertEquals(setOf("closed0", "closed1"), mpv.calls.subList(2, 4).toSet())
        assertEquals("terminate", mpv.calls.last())
    }

    /**
     * The render thread starts in the constructor, so its first callback can run before the owner has the instance
     * (the old `lateinit` capture threw there). A throwing callback must still free the context, or destroy waits
     * forever.
     */
    @Test
    fun aThrowingPathCallbackStillFreesTheContext() {
        val mpv = FakeMpv()
        val handle = mpv.handle()
        val api = BlockingRenderApi(mpv.calls).apply { unblock.countDown() }
        val created = CountDownLatch(1)
        val renderer = MpvRenderer(
            handle,
            RenderMode.Software,
            onPath = { _, path -> if (path != null) created.countDown().also { error("owner not ready") } },
            onFrame = {},
            renderApi = api,
        )
        created.await()
        val destroyer = thread { handle.destroy() }
        destroyer.join(DESTROY_TIMEOUT_MS)
        assertFalse(destroyer.isAlive, "destroy waits for a context the dead render thread never freed")
        assertEquals(listOf("create", "free", "terminate"), mpv.calls.toList())
        renderer.close()
    }

    @Test
    fun noRenderContextIsCreatedOnceDestroyStarted() {
        val mpv = FakeMpv()
        val handle = mpv.handle()
        handle.destroy()
        val api = BlockingRenderApi(mpv.calls)
        val r = renderer(handle, api)
        r.close()
        assertNull(r.path)
        assertEquals(listOf("terminate"), mpv.calls.toList())
    }

    /**
     * Real libmpv: create/load/release cycles where release races a surface detach (which sets `vid=no`, i.e. a VO
     * uninit while the render thread renders), alternating with a renderer the controller does not track. Before the
     * fix this aborted the test JVM (SIGABRT in mp_clients_destroy) within a few cycles under load.
     */
    @Test
    fun releaseRacingDetachAndUntrackedRenderersNeverOutlivesTheCore() = runBlocking {
        requireRuntime()
        val server = FixtureServer()
        val prefs = PlaybackPreferences(allowSoftwareDecoding = true)
        repeat(STRESS_CYCLES) { cycle ->
            val c = testController(server)
            val untracked = cycle % 2 == 1
            val r = if (untracked) {
                MpvRenderer(
                    handle = c.handle,
                    mode = RenderMode.Software,
                    onPath = { renderer, path ->
                        c.renderHost.onRendererChanged(renderer.takeIf { path != null }, path)
                    },
                    onFrame = {},
                ).apply { setViewport(320, 180, fit = true) }
            } else {
                c.attachRenderer().apply { setViewport(320, 180, fit = true) }
            }
            c.load(FixtureServer.item(), prefs, playWhenReady = true)
            withTimeout(15.seconds) {
                c.state.first { it.status == PlaybackStatus.Ready || it.status == PlaybackStatus.Error }
            }
            val go = CountDownLatch(1)
            val racer = thread {
                go.await()
                if (untracked) c.handle.commandAsync("set", "vid", "no") else c.renderHost.detachRenderer(r)
            }
            val releaser = thread {
                go.await()
                c.release()
            }
            go.countDown()
            racer.join()
            releaser.join()
            c.awaitReleased()
            assertTrue(c.handle.isDestroyed)
            assertEquals(0, c.handle.liveRenderContexts, "cycle $cycle")
            r.close()
            assertNull(r.path)
        }
    }

    private companion object {
        const val EVENT_SIZE = 64L
        const val BLOCKED_CHECK_MS = 300L
        const val DESTROY_TIMEOUT_MS = 30_000L
        const val STRESS_CYCLES = 20
    }
}
