package tv.telvy.core.designsystem.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Immutable
public data class TelvyShapes(
    /** Technical badges. */
    val small: Shape = RoundedCornerShape(4.dp),
    /** Cards, thumbnails, settings rows. */
    val medium: Shape = RoundedCornerShape(8.dp),
    /** Containers, dialogs, TV hero. */
    val large: Shape = RoundedCornerShape(16.dp),
    /** Chips, buttons, LIVE. */
    val pill: Shape = RoundedCornerShape(percent = 50),
)

@Immutable
public data class TelvySpacing(
    val xs: Dp = 4.dp,
    val s: Dp = 8.dp,
    val m: Dp = 16.dp,
    val l: Dp = 24.dp,
    val xl: Dp = 32.dp,
)

@Immutable
public data class TelvyStrokes(
    /** `outline` / `outlineStrong` borders. */
    val hairline: Dp = 1.dp,
    /** Inner focus contour (`focusRingInner`). */
    val focusGap: Dp = 2.dp,
    /** Outer focus ring (`focusRing`). */
    val focusRing: Dp = 3.dp,
    /** Selected indicator bar. */
    val indicator: Dp = 3.dp,
    /** Focus glow extent beyond the scaled outline (designsystem-v2 §3.7.1). */
    val focusGlow: Dp = 28.dp,
)
