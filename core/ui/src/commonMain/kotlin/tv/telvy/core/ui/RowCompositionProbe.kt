package tv.telvy.core.ui

import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Test-only composition counters of rows and cards (tv-performance AC-30, AC-32), provided through [LocalRowProbe].
 * Null (no counting) everywhere outside tests. Counts are by row title and by card key.
 */
public class RowCompositionProbe {
    /** Compositions of each [ContentRow] body, by title. */
    public val rows: MutableMap<String, Int> = mutableMapOf()

    /** Compositions of each [VideoCard], by video ID. */
    public val cards: MutableMap<String, Int> = mutableMapOf()

    /** Compositions of the image content of [TelvyImage]. */
    public var images: Int = 0
}

/** The [RowCompositionProbe] of a test; null in the app. */
public val LocalRowProbe: ProvidableCompositionLocal<RowCompositionProbe?> = staticCompositionLocalOf { null }
