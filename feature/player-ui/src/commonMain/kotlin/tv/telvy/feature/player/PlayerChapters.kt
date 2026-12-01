package tv.telvy.feature.player

import tv.telvy.data.youtube.api.Chapter
import kotlin.time.Duration

/** Upper bound of chapters drawn on the seek bar (player-overlay-restyle §3.2). */
internal const val MaxChapters = 100

/**
 * Chapters for the seek bar (player-overlay-restyle §3.2): drops entries with `start < 0` or `start >= duration`,
 * sorts by `start`, keeps the first of equal `start`s and caps at [MaxChapters]. Empty when [duration] is null or
 * zero, the item is live, or fewer than 2 chapters remain (a single chapter is not a chapter list).
 */
internal fun sanitizeChapters(chapters: List<Chapter>, duration: Duration?, isLive: Boolean): List<Chapter> {
    if (isLive || duration == null || duration <= Duration.ZERO) return emptyList()
    val result = chapters.asSequence()
        .filter { it.start >= Duration.ZERO && it.start < duration }
        .sortedBy { it.start }
        .distinctBy { it.start }
        .take(MaxChapters)
        .toList()
    return if (result.size < 2) emptyList() else result
}

/** The last chapter with `start <= position`, or null (player-overlay-restyle §3.2). */
internal fun currentChapter(chapters: List<Chapter>, position: Duration): Chapter? =
    chapters.lastOrNull { it.start <= position }
