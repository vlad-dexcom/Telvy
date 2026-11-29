package tv.telvy.player.mpv

import com.sun.jna.Memory
import com.sun.jna.Pointer

/** One BGRA (B,G,R,X byte order) frame in native memory; [pixels] stays valid until [FrameExchange.close]. */
internal class Frame(val width: Int, val height: Int) {
    val stride: Int = width * BYTES_PER_PIXEL
    val bytes: Long = stride.toLong() * height
    val pixels: Memory = Memory(bytes)

    /** Monotonic id of the content; set when published. */
    @Volatile
    var sequence: Long = 0

    fun copyFrom(source: Pointer) {
        pixels.getByteBuffer(0, bytes).put(source.getByteBuffer(0, bytes))
    }

    companion object {
        const val BYTES_PER_PIXEL: Int = 4
    }
}

/**
 * Triple buffer between the render thread (writer) and Compose (reader): the writer never touches the frame that is
 * [latest] or currently [displaying], so neither side ever blocks on the other (spec §3.5).
 */
internal class FrameExchange {
    private val lock = Any()
    private var frames: List<Frame> = emptyList()
    private var latest: Frame? = null
    private var displaying: Frame? = null
    private var sequence = 0L

    /** Writer: a frame of the requested size that is neither latest nor displayed. */
    fun acquireBack(width: Int, height: Int): Frame = synchronized(lock) {
        if (frames.firstOrNull()?.let { it.width != width || it.height != height } != false) {
            // Old frames are dropped; `displaying` keeps the one Compose may still be drawing alive until the next
            // acquireFront, so its native memory is never freed under Skia.
            frames = List(FRAME_COUNT) { Frame(width, height) }
            latest = null
        }
        frames.first { it !== latest && it !== displaying }
    }

    /** Writer: makes [frame] the newest complete frame. */
    fun publish(frame: Frame) = synchronized(lock) {
        frame.sequence = ++sequence
        latest = frame
    }

    /** Reader: the newest complete frame, marked as displayed until the next call. */
    fun acquireFront(): Frame? = synchronized(lock) {
        displaying = latest
        latest
    }

    fun clear() = synchronized(lock) {
        frames = emptyList()
        latest = null
        displaying = null
    }

    private companion object {
        const val FRAME_COUNT = 3
    }
}
