@file:Suppress("MagicNumber")

package tv.telvy.player.mpv

import com.sun.jna.Function
import com.sun.jna.Memory
import com.sun.jna.NativeLibrary
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference

/** A private offscreen OpenGL context, current only on the render thread (spec §3.5 option A, §7 decision 3). */
internal interface GlContext : AutoCloseable {
    fun makeCurrent(): Boolean

    fun releaseCurrent()

    /** For `mpv_opengl_init_params.get_proc_address` and [Gl]. */
    fun procAddress(name: String): Pointer?
}

/** Creates the platform GL context; null when GL is unavailable (→ software path, AC-28). */
internal fun interface GlContextFactory {
    fun create(): GlContext?

    companion object {
        val Default: GlContextFactory = GlContextFactory {
            when (MpvNatives.platformId()?.substringBefore('-')) {
                "macos" -> runCatching { CglContext.create() }.getOrNull()
                // WGL (hidden window) and EGL/GLX bootstraps: pending; these OSes use the software path until the
                // user's manual GPU verification (spec §7 decision 11).
                else -> null
            }
        }
    }
}

/** macOS: CGL core-profile context without any window; OpenGL.framework loaded by absolute path. */
internal class CglContext private constructor(
    private val cgl: NativeLibrary,
    private val context: Pointer
) : GlContext {
    private val setCurrent = cgl.getFunction("CGLSetCurrentContext")

    override fun makeCurrent(): Boolean = setCurrent.invokeInt(arrayOf<Any?>(context)) == 0

    override fun releaseCurrent() {
        setCurrent.invokeInt(arrayOf<Any?>(null))
    }

    override fun procAddress(name: String): Pointer? = try {
        cgl.getFunction(name)
    } catch (_: UnsatisfiedLinkError) {
        null
    }

    override fun close() {
        releaseCurrent()
        cgl.getFunction("CGLDestroyContext").invokeInt(arrayOf<Any?>(context))
    }

    companion object {
        private const val OPENGL = "/System/Library/Frameworks/OpenGL.framework/OpenGL"
        private const val PFA_ACCELERATED = 73
        private const val PFA_OPENGL_PROFILE = 99
        private const val PFA_ALLOW_OFFLINE_RENDERERS = 96
        private const val PFA_COLOR_SIZE = 8
        private const val OGL_VERSION_3_2_CORE = 0x3200

        @Suppress("ReturnCount") // guard clauses
        fun create(): CglContext? {
            val cgl = NativeLibrary.getInstance(OPENGL)
            val attrs = intArrayOf(
                PFA_OPENGL_PROFILE,
                OGL_VERSION_3_2_CORE,
                PFA_ACCELERATED,
                PFA_ALLOW_OFFLINE_RENDERERS,
                PFA_COLOR_SIZE,
                24,
                0,
            )
            val attrMem = Memory(attrs.size * 4L).apply { write(0, attrs, 0, attrs.size) }
            val pix = PointerByReference()
            val count = IntByReference()
            if (cgl.getFunction("CGLChoosePixelFormat").invokeInt(arrayOf<Any?>(attrMem, pix, count)) != 0) return null
            val pixel = pix.value ?: return null
            val ctx = PointerByReference()
            val rc = cgl.getFunction("CGLCreateContext").invokeInt(arrayOf<Any?>(pixel, null, ctx))
            cgl.getFunction("CGLDestroyPixelFormat").invokeInt(arrayOf<Any?>(pixel))
            if (rc != 0) return null
            return CglContext(cgl, ctx.value ?: return null)
        }
    }
}

/** The handful of GL entry points the readback path needs, resolved through the context's proc address. */
@Suppress("TooManyFunctions") // one wrapper per GL entry point
internal class Gl(private val glContext: GlContext) {
    private fun fn(name: String): Function =
        Function.getFunction(glContext.procAddress(name) ?: error("GL function $name unavailable"))

    private val genFramebuffers = fn("glGenFramebuffers")
    private val deleteFramebuffers = fn("glDeleteFramebuffers")
    private val bindFramebuffer = fn("glBindFramebuffer")
    private val framebufferTexture2D = fn("glFramebufferTexture2D")
    private val checkFramebufferStatus = fn("glCheckFramebufferStatus")
    private val genTextures = fn("glGenTextures")
    private val deleteTextures = fn("glDeleteTextures")
    private val bindTexture = fn("glBindTexture")
    private val texImage2D = fn("glTexImage2D")
    private val texParameteri = fn("glTexParameteri")
    private val genBuffers = fn("glGenBuffers")
    private val deleteBuffers = fn("glDeleteBuffers")
    private val bindBuffer = fn("glBindBuffer")
    private val bufferData = fn("glBufferData")
    private val mapBufferRange = fn("glMapBufferRange")
    private val unmapBuffer = fn("glUnmapBuffer")
    private val readPixels = fn("glReadPixels")
    private val pixelStorei = fn("glPixelStorei")
    private val getError = fn("glGetError")
    private val flush = fn("glFlush")

    fun genFramebuffer(): Int = gen(genFramebuffers)

    fun genTexture(): Int = gen(genTextures)

    fun genBuffer(): Int = gen(genBuffers)

    private fun gen(f: Function): Int = IntByReference().also { f.invoke(arrayOf<Any?>(1, it)) }.value

    fun deleteFramebuffer(id: Int) = deleteFramebuffers.invoke(arrayOf<Any?>(1, IntByReference(id)))

    fun deleteTexture(id: Int) = deleteTextures.invoke(arrayOf<Any?>(1, IntByReference(id)))

    fun deleteBuffer(id: Int) = deleteBuffers.invoke(arrayOf<Any?>(1, IntByReference(id)))

    fun bindFramebuffer(id: Int) = bindFramebuffer.invoke(arrayOf<Any?>(FRAMEBUFFER, id))

    fun attachTexture(texture: Int) =
        framebufferTexture2D.invoke(arrayOf<Any?>(FRAMEBUFFER, COLOR_ATTACHMENT0, TEXTURE_2D, texture, 0))

    fun framebufferComplete(): Boolean =
        checkFramebufferStatus.invokeInt(arrayOf<Any?>(FRAMEBUFFER)) == FRAMEBUFFER_COMPLETE

    fun allocateTexture(texture: Int, width: Int, height: Int) {
        bindTexture.invoke(arrayOf<Any?>(TEXTURE_2D, texture))
        texParameteri.invoke(arrayOf<Any?>(TEXTURE_2D, TEXTURE_MIN_FILTER, LINEAR))
        texParameteri.invoke(arrayOf<Any?>(TEXTURE_2D, TEXTURE_MAG_FILTER, LINEAR))
        texImage2D.invoke(arrayOf<Any?>(TEXTURE_2D, 0, RGBA8, width, height, 0, BGRA, UNSIGNED_INT_8_8_8_8_REV, null))
        bindTexture.invoke(arrayOf<Any?>(TEXTURE_2D, 0))
    }

    fun allocatePackBuffer(buffer: Int, bytes: Long) {
        bindBuffer.invoke(arrayOf<Any?>(PIXEL_PACK_BUFFER, buffer))
        bufferData.invoke(arrayOf<Any?>(PIXEL_PACK_BUFFER, bytes, null, STREAM_READ))
        bindBuffer.invoke(arrayOf<Any?>(PIXEL_PACK_BUFFER, 0))
    }

    /** Starts an asynchronous readback of the bound framebuffer into [buffer] (BGRA, top row first if flipped). */
    fun readInto(buffer: Int, width: Int, height: Int) {
        bindBuffer.invoke(arrayOf<Any?>(PIXEL_PACK_BUFFER, buffer))
        pixelStorei.invoke(arrayOf<Any?>(PACK_ALIGNMENT, 4))
        readPixels.invoke(arrayOf<Any?>(0, 0, width, height, BGRA, UNSIGNED_INT_8_8_8_8_REV, Pointer.NULL))
        bindBuffer.invoke(arrayOf<Any?>(PIXEL_PACK_BUFFER, 0))
        flush.invoke(emptyArray())
    }

    /** Maps [buffer] for reading, runs [block] on its memory and unmaps it. */
    fun <T> mapRead(buffer: Int, bytes: Long, block: (Pointer) -> T): T? {
        bindBuffer.invoke(arrayOf<Any?>(PIXEL_PACK_BUFFER, buffer))
        try {
            val args = arrayOf<Any?>(PIXEL_PACK_BUFFER, 0L, bytes, MAP_READ_BIT)
            val ptr = mapBufferRange.invoke(Pointer::class.java, args)
                as Pointer? ?: return null
            return try {
                block(ptr)
            } finally {
                unmapBuffer.invokeInt(arrayOf<Any?>(PIXEL_PACK_BUFFER))
            }
        } finally {
            bindBuffer.invoke(arrayOf<Any?>(PIXEL_PACK_BUFFER, 0))
        }
    }

    fun error(): Int = getError.invokeInt(emptyArray())

    private companion object {
        const val FRAMEBUFFER = 0x8D40
        const val COLOR_ATTACHMENT0 = 0x8CE0
        const val FRAMEBUFFER_COMPLETE = 0x8CD5
        const val TEXTURE_2D = 0x0DE1
        const val TEXTURE_MIN_FILTER = 0x2801
        const val TEXTURE_MAG_FILTER = 0x2800
        const val LINEAR = 0x2601
        const val RGBA8 = 0x8058
        const val BGRA = 0x80E1
        const val UNSIGNED_INT_8_8_8_8_REV = 0x8367
        const val PIXEL_PACK_BUFFER = 0x88EB
        const val STREAM_READ = 0x88E1
        const val PACK_ALIGNMENT = 0x0D05
        const val MAP_READ_BIT = 0x0001
    }
}
