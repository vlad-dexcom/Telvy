package tv.telvy.feature.player

import tv.telvy.core.model.Segment
import tv.telvy.data.youtube.api.Chapter
import kotlin.time.Duration

/**
 * What the seek bar draws (player-overlay-restyle §3.4), as fractions of the track (0..1) and chapter marker x
 * positions in px. [showThumb] is false for live items and when there is no known duration.
 */
internal data class TimelineGeometry(
    val played: Float,
    val buffered: Float,
    val segments: List<ClosedFloatingPointRange<Float>>,
    val chapterMarkers: List<Float>,
    val showThumb: Boolean,
)

/**
 * Pure seek-bar geometry (AC-10): fractions are clamped to 0..1, segments crossing the ends are clamped and empty
 * ones dropped, chapter markers are drawn for chapters with `0 < start < duration` (sorted, one per x). A live item or
 * a null/zero duration has nothing but an empty track.
 */
@Suppress("LongParameterList") // Signature fixed by the spec (AC-10).
internal fun timelineGeometry(
    widthPx: Float,
    position: Duration,
    buffered: Duration,
    duration: Duration?,
    segments: List<Segment>,
    chapters: List<Chapter>,
    isLive: Boolean,
): TimelineGeometry {
    val total = duration?.takeIf { it > Duration.ZERO && !isLive }
        ?: return TimelineGeometry(0f, 0f, emptyList(), emptyList(), showThumb = false)
    return TimelineGeometry(
        played = fraction(position, total),
        buffered = fraction(buffered, total),
        segments = segments.map { fraction(it.start, total)..fraction(it.end, total) }
            .filter { it.endInclusive > it.start },
        chapterMarkers = chapters.asSequence()
            .filter { it.start > Duration.ZERO && it.start < total }
            .map { fraction(it.start, total) * widthPx }
            .distinct()
            .sorted()
            .toList(),
        showThumb = true,
    )
}

internal fun fraction(value: Duration, total: Duration): Float = (value / total).toFloat().coerceIn(0f, 1f)
