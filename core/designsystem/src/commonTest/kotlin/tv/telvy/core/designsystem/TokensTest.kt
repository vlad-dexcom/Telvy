package tv.telvy.core.designsystem

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.adaptive.AdaptiveInfo
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.theme.TelvyMotion
import tv.telvy.core.designsystem.theme.TelvyShapes
import tv.telvy.core.designsystem.theme.TelvySpacing
import tv.telvy.core.designsystem.theme.TelvyStates
import tv.telvy.core.designsystem.theme.TelvyStrokes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class TokensTest {
    /** designsystem-v2 AC-12: shapes (incl. pill), unchanged spacing and strokes of §3.5. */
    @Test
    fun ac12ShapesSpacingStrokes() {
        val shapes = TelvyShapes()
        assertEquals(RoundedCornerShape(4.dp), shapes.small)
        assertEquals(RoundedCornerShape(8.dp), shapes.medium)
        assertEquals(RoundedCornerShape(16.dp), shapes.large)
        assertEquals(RoundedCornerShape(percent = 50), shapes.pill)
        assertEquals(TelvySpacing(xs = 4.dp, s = 8.dp, m = 16.dp, l = 24.dp, xl = 32.dp), TelvySpacing())
        val strokes = TelvyStrokes()
        assertEquals(
            listOf(1.dp, 2.dp, 3.dp, 3.dp),
            listOf(strokes.hairline, strokes.focusGap, strokes.focusRing, strokes.indicator),
        )
    }

    /** designsystem-v2 AC-12: motion and state tokens of §3.6. */
    @Test
    fun ac12MotionAndStates() {
        val motion = TelvyMotion()
        assertEquals(listOf(100, 200, 300), listOf(motion.fastMillis, motion.mediumMillis, motion.slowMillis))
        assertEquals(CubicBezierEasing(0.2f, 0f, 0f, 1f), motion.standard)
        assertEquals(CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f), motion.decelerate)
        assertEquals(CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f), motion.accelerate)
        assertFalse(motion.reduced)
        val states = TelvyStates()
        assertEquals(
            listOf(0.08f, 0.16f, 0.38f),
            listOf(states.hoveredAlpha, states.pressedAlpha, states.disabledAlpha),
        )
    }

    /** designsystem-v2 AC-12: AdaptiveInfo.gutter is 12 / 24 / 40dp for Phone / Desktop / Tv. */
    @Test
    fun ac12Gutter() {
        assertEquals(12.dp, AdaptiveInfo.of(DeviceType.Phone, 360.dp, 640.dp).gutter)
        assertEquals(24.dp, AdaptiveInfo.of(DeviceType.Desktop, 1280.dp, 800.dp).gutter)
        assertEquals(40.dp, AdaptiveInfo.of(DeviceType.Tv, 960.dp, 540.dp).gutter)
    }
}
