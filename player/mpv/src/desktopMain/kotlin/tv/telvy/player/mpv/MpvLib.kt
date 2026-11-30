@file:Suppress("FunctionNaming", "FunctionParameterNaming", "LongParameterList", "MagicNumber")

package tv.telvy.player.mpv

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.ptr.PointerByReference

/** JNA mapping of the parts of libmpv's client, render and stream_cb APIs Telvy uses (mpv client API 2.x). */
@Suppress("TooManyFunctions")
internal interface MpvLib : Library {
    fun mpv_client_api_version(): Long

    fun mpv_error_string(error: Int): String

    fun mpv_free(data: Pointer?)

    fun mpv_create(): Pointer?

    fun mpv_initialize(ctx: Pointer): Int

    fun mpv_terminate_destroy(ctx: Pointer)

    fun mpv_set_option_string(ctx: Pointer, name: String, data: String): Int

    fun mpv_set_property_string(ctx: Pointer, name: String, data: String): Int

    fun mpv_get_property_string(ctx: Pointer, name: String): Pointer?

    fun mpv_get_property(ctx: Pointer, name: String, format: Int, data: Pointer): Int

    fun mpv_command(ctx: Pointer, args: Array<String?>): Int

    fun mpv_command_async(ctx: Pointer, replyUserdata: Long, args: Array<String?>): Int

    fun mpv_observe_property(ctx: Pointer, replyUserdata: Long, name: String, format: Int): Int

    fun mpv_request_log_messages(ctx: Pointer, minLevel: String): Int

    fun mpv_wait_event(ctx: Pointer, timeout: Double): Pointer

    fun mpv_wakeup(ctx: Pointer)

    fun mpv_stream_cb_add_ro(ctx: Pointer, protocol: String, userData: Pointer?, openFn: StreamOpenFn): Int

    fun mpv_render_context_create(res: PointerByReference, ctx: Pointer, params: Array<MpvRenderParam>): Int

    fun mpv_render_context_set_update_callback(ctx: Pointer, callback: UpdateCallback?, callbackCtx: Pointer?)

    fun mpv_render_context_update(ctx: Pointer): Long

    fun mpv_render_context_render(ctx: Pointer, params: Array<MpvRenderParam>): Int

    fun mpv_render_context_report_swap(ctx: Pointer)

    fun mpv_render_context_free(ctx: Pointer)

    fun interface UpdateCallback : Callback {
        fun invoke(ctx: Pointer?)
    }

    fun interface GetProcAddress : Callback {
        fun invoke(ctx: Pointer?, name: String): Pointer?
    }

    fun interface StreamOpenFn : Callback {
        fun invoke(userData: Pointer?, uri: String, info: Pointer): Int
    }

    fun interface StreamReadFn : Callback {
        fun invoke(cookie: Pointer?, buf: Pointer, nbytes: Long): Long
    }

    fun interface StreamSeekFn : Callback {
        fun invoke(cookie: Pointer?, offset: Long): Long
    }

    fun interface StreamSizeFn : Callback {
        fun invoke(cookie: Pointer?): Long
    }

    fun interface StreamCloseFn : Callback {
        fun invoke(cookie: Pointer?)
    }

    fun interface StreamCancelFn : Callback {
        fun invoke(cookie: Pointer?)
    }

    companion object {
        const val API_MAJOR: Long = 2

        const val FORMAT_NONE = 0
        const val FORMAT_STRING = 1
        const val FORMAT_FLAG = 3
        const val FORMAT_INT64 = 4
        const val FORMAT_DOUBLE = 5

        const val EVENT_NONE = 0
        const val EVENT_SHUTDOWN = 1
        const val EVENT_LOG_MESSAGE = 2
        const val EVENT_COMMAND_REPLY = 5
        const val EVENT_START_FILE = 6
        const val EVENT_END_FILE = 7
        const val EVENT_FILE_LOADED = 8
        const val EVENT_VIDEO_RECONFIG = 17
        const val EVENT_AUDIO_RECONFIG = 18
        const val EVENT_SEEK = 20
        const val EVENT_PLAYBACK_RESTART = 21
        const val EVENT_PROPERTY_CHANGE = 22

        const val END_FILE_EOF = 0
        const val END_FILE_STOP = 2
        const val END_FILE_QUIT = 3
        const val END_FILE_ERROR = 4

        const val ERROR_LOADING_FAILED = -13
        const val ERROR_NOTHING_TO_PLAY = -16
        const val ERROR_UNKNOWN_FORMAT = -17
        const val ERROR_UNSUPPORTED = -18

        const val RENDER_PARAM_INVALID = 0
        const val RENDER_PARAM_API_TYPE = 1
        const val RENDER_PARAM_OPENGL_INIT_PARAMS = 2
        const val RENDER_PARAM_OPENGL_FBO = 3
        const val RENDER_PARAM_FLIP_Y = 4
        const val RENDER_PARAM_ADVANCED_CONTROL = 10
        const val RENDER_PARAM_BLOCK_FOR_TARGET_TIME = 12
        const val RENDER_PARAM_SW_SIZE = 17
        const val RENDER_PARAM_SW_FORMAT = 18
        const val RENDER_PARAM_SW_STRIDE = 19
        const val RENDER_PARAM_SW_POINTER = 20

        const val RENDER_UPDATE_FRAME = 1L
    }
}

/** `mpv_render_param` (type + data pointer). */
@Structure.FieldOrder("type", "data")
internal open class MpvRenderParam(@JvmField var type: Int = 0, @JvmField var data: Pointer? = null) : Structure()

/** `mpv_event`. */
@Structure.FieldOrder("eventId", "error", "replyUserdata", "data")
internal class MpvEvent(pointer: Pointer) : Structure(pointer) {
    @JvmField var eventId: Int = 0

    @JvmField var error: Int = 0

    @JvmField var replyUserdata: Long = 0

    @JvmField var data: Pointer? = null

    init {
        read()
    }
}

/** `mpv_event_property`. */
@Structure.FieldOrder("name", "format", "data")
internal class MpvEventProperty(pointer: Pointer) : Structure(pointer) {
    @JvmField var name: String? = null

    @JvmField var format: Int = 0

    @JvmField var data: Pointer? = null

    init {
        read()
    }
}

/** `mpv_event_end_file` (only the fields Telvy reads). */
@Structure.FieldOrder("reason", "error")
internal class MpvEventEndFile(pointer: Pointer) : Structure(pointer) {
    @JvmField var reason: Int = 0

    @JvmField var error: Int = 0

    init {
        read()
    }
}

/** `mpv_event_log_message`. */
@Structure.FieldOrder("prefix", "level", "text", "logLevel")
internal class MpvEventLogMessage(pointer: Pointer) : Structure(pointer) {
    @JvmField var prefix: String? = null

    @JvmField var level: String? = null

    @JvmField var text: String? = null

    @JvmField var logLevel: Int = 0

    init {
        read()
    }
}

/** `mpv_opengl_init_params`. */
@Structure.FieldOrder("getProcAddress", "getProcAddressCtx")
internal class MpvOpenGlInitParams : Structure() {
    @JvmField var getProcAddress: MpvLib.GetProcAddress? = null

    @JvmField var getProcAddressCtx: Pointer? = null
}

/** `mpv_opengl_fbo`. */
@Structure.FieldOrder("fbo", "w", "h", "internalFormat")
internal class MpvOpenGlFbo : Structure() {
    @JvmField var fbo: Int = 0

    @JvmField var w: Int = 0

    @JvmField var h: Int = 0

    @JvmField var internalFormat: Int = 0
}

/** `mpv_stream_cb_info`. */
@Structure.FieldOrder("cookie", "readFn", "seekFn", "sizeFn", "closeFn", "cancelFn")
internal class MpvStreamCbInfo(pointer: Pointer) : Structure(pointer) {
    @JvmField var cookie: Pointer? = null

    @JvmField var readFn: MpvLib.StreamReadFn? = null

    @JvmField var seekFn: MpvLib.StreamSeekFn? = null

    @JvmField var sizeFn: MpvLib.StreamSizeFn? = null

    @JvmField var closeFn: MpvLib.StreamCloseFn? = null

    @JvmField var cancelFn: MpvLib.StreamCancelFn? = null
}
