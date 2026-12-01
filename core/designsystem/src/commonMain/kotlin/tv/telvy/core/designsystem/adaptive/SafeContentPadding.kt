package tv.telvy.core.designsystem.adaptive

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/**
 * The safe-area padding of the current destination (app-shells, designsystem-v2 §3.5a). The shell never pads a
 * destination: each screen applies this padding as `contentPadding` of its scrolling containers (which then scroll
 * edge to edge, from the navigation edge to the screen edge) and as plain padding of its non-scrolling chrome.
 * Provided by the NavHost (TV: 48dp horizontal, 27dp vertical; the top inset is replaced by the banner gap while the
 * update banner is shown); `null` outside it, where [safeContentPadding] falls back to [AdaptiveInfo.contentPadding].
 */
public val LocalSafeContentPadding: ProvidableCompositionLocal<PaddingValues?> = staticCompositionLocalOf { null }

/** [LocalSafeContentPadding], or [AdaptiveInfo.contentPadding] when nothing provides it (isolated screens, tests). */
public val safeContentPadding: PaddingValues
    @Composable
    @ReadOnlyComposable
    get() = LocalSafeContentPadding.current ?: LocalAdaptiveInfo.current.contentPadding

/** These paddings without the top side: for a scroller below padded chrome (title, tabs) that took the top inset. */
public fun PaddingValues.withoutTop(): PaddingValues = SidesPadding(this, top = false, bottom = true)

/** Only the start/end sides of these paddings: for non-scrolling chrome above or beside an edge-to-edge scroller. */
public fun PaddingValues.horizontalOnly(): PaddingValues = SidesPadding(this, top = false, bottom = false)

@Immutable
private class SidesPadding(val padding: PaddingValues, val top: Boolean, val bottom: Boolean) : PaddingValues {
    override fun calculateLeftPadding(layoutDirection: LayoutDirection): Dp =
        padding.calculateLeftPadding(layoutDirection)

    override fun calculateTopPadding(): Dp = if (top) padding.calculateTopPadding() else 0.dp

    override fun calculateRightPadding(layoutDirection: LayoutDirection): Dp =
        padding.calculateRightPadding(layoutDirection)

    override fun calculateBottomPadding(): Dp = if (bottom) padding.calculateBottomPadding() else 0.dp

    override fun equals(other: Any?): Boolean =
        other is SidesPadding && other.padding == padding && other.top == top && other.bottom == bottom

    override fun hashCode(): Int = (padding.hashCode() * 31 + top.hashCode()) * 31 + bottom.hashCode()
}
