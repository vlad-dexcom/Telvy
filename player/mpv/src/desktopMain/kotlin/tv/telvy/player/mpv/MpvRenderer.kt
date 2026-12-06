package tv.telvy.player.mpv

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import tv.telvy.core.common.Log
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Owns one `mpv_render_context` on a dedicated render thread (spec §3.5): path A (OpenGL into an offscreen FBO, PBO
 * readback) or path B (software renderer), both producing BGRA frames in [frames]. Compose only picks up the latest
 * completed frame; the UI thread never waits for mpv. The render context is freed once (AC-29), on this thread, by
 * [close] / [requestClose] or when [MpvHandle.destroy] asks for it; the handle is never destroyed before that.
 *
 * The render thread never calls the client API (`mpv_get_property` etc.): mpv's core may wait for this thread during
 * video reconfiguration, so doing so can deadlock.
 */
@Suppress("LongParameterList", "TooManyFunctions") // seams for tests (AC-28/AC-29) + one render loop
internal class MpvRenderer(
    private val handle: MpvHandle,
    private val mode: RenderMode,
    private val glFactory: GlContextFactory = GlContextFactory.Default,
    /**
     * Render thread: a context was created (its path) or freed (null). Gets the renderer itself, because the thread
     * starts in the constructor and may call this before the caller has the constructed instance.
     */
    private val onPath: (renderer: MpvRenderer, path: RenderPath?) -> Unit,
    private val onFrame: () -> Unit,
    private val renderApi: RenderApi = LibRenderApi(handle.lib),
    /** Display size of the video (`dwidth`×`dheight`), observed on the event thread; never queried here. */
    private val videoSize: () -> Pair<Int, Int>? = { null },
) : AutoCloseable {
    val frames = FrameExchange()

    private val lock = ReentrantLock()
    private val wake = lock.newCondition()
    private var pendingUpdate = false
    private var closed = false
    private var targetWidth = 0
    private var targetHeight = 0
    private var fitInside = true

    // Strong references: JNA callbacks must outlive their native registration (AC-20).
    private val updateCallback = MpvLib.UpdateCallback { signal() }
    private val getProcAddress = MpvLib.GetProcAddress { _, name -> gl?.procAddress(name) }

    private var gl: GlContext? = null
    private var glFns: Gl? = null
    private var readback: Readback? = null

    @Volatile
    var path: RenderPath? = null
        private set

    @Volatile
    var renderFps: Float? = null
        private set

    private val thread = thread(name = "mpv-render", isDaemon = true) { run() }

    /** Composable pixel size; the render target follows it, capped at the video size (§3.5). */
    fun setViewport(width: Int, height: Int, fit: Boolean): Unit = lock.withLock {
        if (width == targetWidth && height == targetHeight && fit == fitInside) return
        targetWidth = width
        targetHeight = height
        fitInside = fit
        pendingUpdate = true
        wake.signal()
    }

    private fun signal() = lock.withLock {
        pendingUpdate = true
        wake.signal()
    }

    /** Asks the render thread to free its context and stop; returns at once (UI thread, [MpvHandle.destroy]). */
    fun requestClose(): Unit = lock.withLock {
        closed = true
        wake.signal()
    }

    /** [requestClose], then waits until the render context is freed; every caller waits, not just the first. */
    override fun close() {
        requestClose()
        if (Thread.currentThread() != thread) thread.join()
    }

    @Suppress("CyclomaticComplexMethod", "NestedBlockDepth", "ReturnCount") // the single render loop + fallback
    private fun run() {
        // Closed before it started (or the handle is already being destroyed): never create a context.
        var ctx: Pointer = (if (lock.withLock { closed }) null else createContext()) ?: run {
            onPath(this, null)
            return
        }
        // The context the finally block must free (null once it was freed by a failed GL→software switch).
        var owned: Pointer? = ctx
        var fpsWindowStart = System.nanoTime()
        var fpsFrames = 0
        try {
            // Inside the try: if the callback throws, the context is still freed, so MpvHandle.destroy never waits.
            onPath(this, path)
            renderApi.setUpdateCallback(ctx, updateCallback)
            while (true) {
                val request = lock.withLock {
                    if (!closed && !pendingUpdate) wake.await(IDLE_WAIT_MS, TimeUnit.MILLISECONDS)
                    if (closed) return
                    RenderRequest(targetWidth, targetHeight, fitInside, timedOut = !pendingUpdate)
                        .also { pendingUpdate = false }
                }
                val (w, h, fit) = request
                val rendered = try {
                    // Nothing new for a while (e.g. paused): publish the frame still in the readback pipeline.
                    if (request.timedOut) flushPending()
                    val flags = renderApi.update(ctx)
                    if (flags and MpvLib.RENDER_UPDATE_FRAME == 0L || w <= 0 || h <= 0) continue
                    val (rw, rh) = renderSize(w, h, fit)
                    renderFrame(ctx, rw, rh)
                } catch (@Suppress("TooGenericExceptionCaught") e: RuntimeException) {
                    // GL driver errors / context loss after creation (§3.5): continue on the software path.
                    if (path != RenderPath.OpenGlReadback) throw e
                    Log.w(LogTag, e) { "OpenGL render path failed, switching to software" }
                    owned = null
                    ctx = switchToSoftware(ctx) ?: return
                    owned = ctx
                    false
                }
                if (rendered) {
                    renderApi.reportSwap(ctx)
                    fpsFrames++
                }
                val now = System.nanoTime()
                if (now - fpsWindowStart >= NANOS_PER_SECOND) {
                    renderFps = fpsFrames * NANOS_PER_SECOND.toFloat() / (now - fpsWindowStart)
                    fpsWindowStart = now
                    fpsFrames = 0
                }
            }
        } finally {
            owned?.let(::freeContext)
            releaseGl()
            frames.clear()
            path = null
            onPath(this, null)
        }
    }

    /** Frees the GL render context and GL resources, then creates a software one; null if that fails too. */
    private fun switchToSoftware(glCtx: Pointer): Pointer? {
        freeContext(glCtx)
        releaseGl()
        path = null
        val sw = handle.createRenderContext(::requestClose) { renderApi.create(it, apiType = "sw", glInit = null) }
        if (sw == null) {
            onPath(this, null)
            return null
        }
        path = RenderPath.Software
        onPath(this, path)
        renderApi.setUpdateCallback(sw, updateCallback)
        lock.withLock { pendingUpdate = true }
        return sw
    }

    /** Unregisters the update callback before the free, so it can never fire on a freed context. */
    private fun freeContext(ctx: Pointer) = handle.freeRenderContext(ctx) {
        renderApi.setUpdateCallback(it, null)
        renderApi.free(it)
    }

    private fun releaseGl() {
        runCatching { readback?.release() }
        readback = null
        glFns = null
        runCatching { gl?.close() }
        gl = null
    }

    /** GL first unless [RenderMode.Software]; any GL failure falls back to software (AC-28), never to option C. */
    private fun createContext(): Pointer? {
        if (mode != RenderMode.Software) {
            val ctx = runCatching { createGlContext() }
                .onFailure { Log.w(LogTag, it) { "OpenGL render path unavailable, using software" } }
                .getOrNull()
            if (ctx != null) {
                path = RenderPath.OpenGlReadback
                return ctx
            }
            gl?.close()
            gl = null
        }
        val sw = handle.createRenderContext(::requestClose) { renderApi.create(it, apiType = "sw", glInit = null) }
        if (sw != null) path = RenderPath.Software
        return sw
    }

    @Suppress("ReturnCount") // guard clauses
    private fun createGlContext(): Pointer? {
        val context = glFactory.create() ?: return null
        gl = context
        if (!context.makeCurrent()) return null
        glFns = Gl(context)
        val init = MpvOpenGlInitParams().apply {
            getProcAddress = this@MpvRenderer.getProcAddress
            write()
        }
        return handle.createRenderContext(::requestClose) { renderApi.create(it, apiType = "opengl", glInit = init) }
    }

    @Suppress("ReturnCount") // guard clauses
    private fun renderSize(w: Int, h: Int, fit: Boolean): Pair<Int, Int> {
        val (vw, vh) = videoSize() ?: return w to h
        if (vw <= 0 || vh <= 0) return w to h
        val scaleToView = if (fit) min(w / vw.toFloat(), h / vh.toFloat()) else max(w / vw.toFloat(), h / vh.toFloat())
        if (scaleToView <= 1f) return w to h
        return max(1, (w / scaleToView).roundToInt()) to max(1, (h / scaleToView).roundToInt())
    }

    private fun renderFrame(ctx: Pointer, w: Int, h: Int): Boolean = when (path) {
        RenderPath.Software -> {
            val frame = frames.acquireBack(w, h)
            val ok = renderApi.renderSoftware(ctx, frame) >= 0
            if (ok) publish(frame)
            ok
        }
        RenderPath.OpenGlReadback -> renderGl(ctx, w, h)
        null -> false
    }

    @Suppress("ReturnCount") // guard clauses
    private fun renderGl(ctx: Pointer, w: Int, h: Int): Boolean {
        val fns = glFns ?: return false
        val rb = readback?.takeIf { it.width == w && it.height == h } ?: run {
            readback?.release()
            Readback(fns, w, h).also { readback = it }
        }
        // mpv reports a failed GL render (e.g. lost context) as an error code: treat it like a driver error.
        check(renderApi.renderGl(ctx, rb.fbo, w, h) >= 0) { "mpv OpenGL render failed" }
        // Pipelined readback: start this frame's transfer, publish the previous one (one frame of latency).
        flushPending()
        rb.start()
        val error = fns.error()
        if (error != 0) Log.w(LogTag) { "GL error 0x${error.toString(HEX)}" }
        return true
    }

    /** Completes the in-flight readback, if any, into a frame and publishes it. */
    private fun flushPending() {
        val rb = readback ?: return
        val frame = frames.acquireBack(rb.width, rb.height)
        if (rb.finish(frame)) publish(frame)
    }

    private fun publish(frame: Frame) {
        frames.publish(frame)
        onFrame()
    }

    /** FBO + texture + two pixel-pack buffers of one size, owned by the render thread. */
    private class Readback(private val gl: Gl, val width: Int, val height: Int) {
        val fbo = gl.genFramebuffer()
        private val texture = gl.genTexture()
        private val bytes = width.toLong() * height * Frame.BYTES_PER_PIXEL
        private val buffers = IntArray(2) { gl.genBuffer().also { id -> gl.allocatePackBuffer(id, bytes) } }
        private var next = 0
        private var inFlight = -1

        init {
            gl.allocateTexture(texture, width, height)
            gl.bindFramebuffer(fbo)
            gl.attachTexture(texture)
            check(gl.framebufferComplete()) { "incomplete framebuffer" }
            gl.bindFramebuffer(0)
        }

        fun start() {
            gl.bindFramebuffer(fbo)
            gl.readInto(buffers[next], width, height)
            gl.bindFramebuffer(0)
            inFlight = next
            next = 1 - next
        }

        fun finish(frame: Frame): Boolean {
            val index = inFlight.takeIf { it >= 0 } ?: return false
            inFlight = -1
            return gl.mapRead(buffers[index], bytes) { frame.copyFrom(it) } != null
        }

        fun release() {
            buffers.forEach(gl::deleteBuffer)
            gl.deleteTexture(texture)
            gl.deleteFramebuffer(fbo)
        }
    }

    private companion object {
        const val IDLE_WAIT_MS = 20L
        const val NANOS_PER_SECOND = 1_000_000_000L
        const val HEX = 16
    }
}

private data class RenderRequest(val width: Int, val height: Int, val fit: Boolean, val timedOut: Boolean)

/** The render-context calls, behind a seam so AC-28/AC-29 can count create/free without a GPU. */
internal interface RenderApi {
    fun create(mpv: Pointer, apiType: String, glInit: MpvOpenGlInitParams?): Pointer?

    fun setUpdateCallback(ctx: Pointer, callback: MpvLib.UpdateCallback?)

    fun update(ctx: Pointer): Long

    fun renderSoftware(ctx: Pointer, frame: Frame): Int

    fun renderGl(ctx: Pointer, fbo: Int, width: Int, height: Int): Int

    fun reportSwap(ctx: Pointer)

    fun free(ctx: Pointer)
}

internal class LibRenderApi(private val lib: MpvLib) : RenderApi {
    // BLOCK_FOR_TARGET_TIME=0: by default mpv_render_context_render() waits until the VO thread flips the frame, and
    // a VO uninit between render and flip (vid=no, file end, stop) never wakes it, so the render thread could not
    // free its context in time for mpv_terminate_destroy. Frames are presented offscreen; the VO thread still paces.
    private val noBlock = Memory(INT_SIZE.toLong()).apply { setInt(0, 0) }

    override fun create(mpv: Pointer, apiType: String, glInit: MpvOpenGlInitParams?): Pointer? {
        val type = Memory(apiType.length + 1L).apply { setString(0, apiType) }
        val params = buildList {
            add(MpvLib.RENDER_PARAM_API_TYPE to type)
            glInit?.let { add(MpvLib.RENDER_PARAM_OPENGL_INIT_PARAMS to it.pointer) }
        }
        val result = PointerByReference()
        val rc = lib.mpv_render_context_create(result, mpv, renderParams(params))
        return if (rc >= 0) result.value else null
    }

    override fun setUpdateCallback(ctx: Pointer, callback: MpvLib.UpdateCallback?) =
        lib.mpv_render_context_set_update_callback(ctx, callback, null)

    override fun update(ctx: Pointer): Long = lib.mpv_render_context_update(ctx)

    override fun renderSoftware(ctx: Pointer, frame: Frame): Int {
        val size = Memory(INT_PAIR).apply {
            setInt(0, frame.width)
            setInt(INT_SIZE.toLong(), frame.height)
        }
        val format = Memory(SW_FORMAT.length + 1L).apply { setString(0, SW_FORMAT) }
        val stride = Memory(Native.SIZE_T_SIZE.toLong()).apply {
            if (Native.SIZE_T_SIZE == LONG_SIZE) setLong(0, frame.stride.toLong()) else setInt(0, frame.stride)
        }
        return lib.mpv_render_context_render(
            ctx,
            renderParams(
                listOf(
                    MpvLib.RENDER_PARAM_SW_SIZE to size,
                    MpvLib.RENDER_PARAM_SW_FORMAT to format,
                    MpvLib.RENDER_PARAM_SW_STRIDE to stride,
                    MpvLib.RENDER_PARAM_SW_POINTER to frame.pixels,
                    MpvLib.RENDER_PARAM_BLOCK_FOR_TARGET_TIME to noBlock,
                ),
            ),
        )
    }

    override fun renderGl(ctx: Pointer, fbo: Int, width: Int, height: Int): Int {
        val target = MpvOpenGlFbo().apply {
            this.fbo = fbo
            w = width
            h = height
            write()
        }
        // No FLIP_Y: for an FBO mpv's default orientation already yields top-row-first rows from glReadPixels.
        return lib.mpv_render_context_render(
            ctx,
            renderParams(
                listOf(
                    MpvLib.RENDER_PARAM_OPENGL_FBO to target.pointer,
                    MpvLib.RENDER_PARAM_BLOCK_FOR_TARGET_TIME to noBlock,
                ),
            ),
        )
    }

    override fun reportSwap(ctx: Pointer) = lib.mpv_render_context_report_swap(ctx)

    override fun free(ctx: Pointer) = lib.mpv_render_context_free(ctx)

    private fun renderParams(params: List<Pair<Int, Pointer?>>): Array<MpvRenderParam> {
        @Suppress("UNCHECKED_CAST")
        val array = MpvRenderParam().toArray(params.size + 1) as Array<MpvRenderParam>
        params.forEachIndexed { i, (type, data) ->
            array[i].type = type
            array[i].data = data
        }
        array[params.size].type = MpvLib.RENDER_PARAM_INVALID
        array[params.size].data = null
        array.forEach { it.write() }
        return array
    }

    private companion object {
        // B,G,R,X byte order == Skia BGRA_8888 (opaque).
        const val SW_FORMAT = "bgr0"
        const val INT_SIZE = 4
        const val INT_PAIR = 8L
        const val LONG_SIZE = 8
    }
}

public enum class RenderMode { Auto, OpenGl, Software }

public enum class RenderPath { OpenGlReadback, Software }
