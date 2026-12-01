package tv.telvy.core.model

import kotlin.time.Duration

/**
 * Seek-preview storyboard of a video (progressive-seek §3.9): one or more [levels] of sprite sheets, usually from the
 * smallest frames to the largest. Never prints URLs.
 */
public class Storyboard(levels: List<StoryboardLevel>) {
    public val levels: List<StoryboardLevel> = levels.toList()

    init {
        require(this.levels.isNotEmpty()) { "A storyboard needs at least one level" }
    }

    override fun equals(other: Any?): Boolean = this === other || (other is Storyboard && levels == other.levels)

    override fun hashCode(): Int = levels.hashCode()

    override fun toString(): String = "Storyboard(levels=$levels)"
}

/**
 * One storyboard level: [frameCount] frames of [frameWidth]×[frameHeight] px, [frameDuration] apart, laid out
 * row-major in sheets of [columns]×[rows] frames; sheet `i` is [urls]`[i]`.
 *
 * Every URL is final (templates already filled in) and allowed by [YouTubeImagePolicy]; the constructor throws
 * [IllegalArgumentException] otherwise, so [frameAt] can only return checked URLs. Never prints URLs.
 */
@Suppress("LongParameterList") // the fields of a storyboard spec
public class StoryboardLevel(
    urls: List<String>,
    public val frameWidth: Int,
    public val frameHeight: Int,
    public val columns: Int,
    public val rows: Int,
    public val frameCount: Int,
    public val frameDuration: Duration,
) {
    public val urls: List<String> = urls.toList()

    /** Frames per sheet. */
    public val framesPerSheet: Int get() = columns * rows

    init {
        require(frameWidth > 0 && frameHeight > 0 && columns > 0 && rows > 0) { "Invalid storyboard grid" }
        require(frameCount > 0 && frameDuration.isPositive()) { "Invalid storyboard timing" }
        require(this.urls.isNotEmpty() && this.urls.all(YouTubeImagePolicy::isAllowed)) { "Storyboard URL not allowed" }
        require(frameCount.toLong() <= this.urls.size.toLong() * columns * rows) { "Too few storyboard sheets" }
    }

    /**
     * Index of the frame shown at [position]: `position / frameDuration`, clamped to the first frame for a negative
     * position and to the last frame past the end. Allocation-free (read in the draw phase).
     */
    public fun frameIndexAt(position: Duration): Int {
        if (!position.isPositive()) return 0
        val index = position.inWholeMilliseconds / frameDuration.inWholeMilliseconds.coerceAtLeast(1)
        return index.coerceAtMost(frameCount - 1L).toInt()
    }

    /** The frame at [position] (see [frameIndexAt]): its sheet URL and its rectangle in that sheet. */
    public fun frameAt(position: Duration): StoryboardFrame {
        val index = frameIndexAt(position)
        val inSheet = index % framesPerSheet
        return StoryboardFrame(
            url = urls[index / framesPerSheet],
            x = inSheet % columns * frameWidth,
            y = inSheet / columns * frameHeight,
            width = frameWidth,
            height = frameHeight,
        )
    }

    override fun equals(other: Any?): Boolean = this === other || (
        other is StoryboardLevel && urls == other.urls && frameWidth == other.frameWidth &&
            frameHeight == other.frameHeight && columns == other.columns && rows == other.rows &&
            frameCount == other.frameCount && frameDuration == other.frameDuration
        )

    override fun hashCode(): Int =
        listOf(urls, frameWidth, frameHeight, columns, rows, frameCount, frameDuration).hashCode()

    override fun toString(): String = "StoryboardLevel(urls=${urls.size}, frame=${frameWidth}x$frameHeight, " +
        "grid=${columns}x$rows, frameCount=$frameCount, frameDuration=$frameDuration)"
}

/** A frame of a storyboard sheet: the sheet [url] and the frame's rectangle in it, in sheet pixels. */
public data class StoryboardFrame(val url: String, val x: Int, val y: Int, val width: Int, val height: Int) {
    /** Never prints [url]. */
    override fun toString(): String = "StoryboardFrame(url=[URL], x=$x, y=$y, width=$width, height=$height)"
}
