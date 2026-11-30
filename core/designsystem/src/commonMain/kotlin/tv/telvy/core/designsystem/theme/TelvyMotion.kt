package tv.telvy.core.designsystem.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable

/**
 * Motion tokens (designsystem-v2 §3.6). Rules: no infinite animations (M1); state animations change only scale,
 * alpha or colour in the draw phase (M2); focus animations use [fastMillis] + [standard] and are retargeted (M3);
 * [reduced] snaps every token animation to its end value (M4).
 */
@Immutable
public data class TelvyMotion(
    /** Focus scale/ring, hover, press. */
    val fastMillis: Int = 100,
    /** Small enter/exit (menus, toasts). */
    val mediumMillis: Int = 200,
    /** Overlays, screen-level fades. */
    val slowMillis: Int = 300,
    val standard: Easing = StandardEasing,
    /** Enter. */
    val decelerate: Easing = DecelerateEasing,
    /** Exit. */
    val accelerate: Easing = AccelerateEasing,
    val reduced: Boolean = false,
)

private val StandardEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
private val DecelerateEasing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
private val AccelerateEasing = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

/** Android: true when `Settings.Global.ANIMATOR_DURATION_SCALE` is 0. Desktop: false (no portable JVM API). */
@Composable
public expect fun rememberReducedMotion(): Boolean

@Immutable
public data class TelvyStates(
    /** Overlay of the content colour on hover (Mouse only). */
    val hoveredAlpha: Float = 0.08f,
    /** Overlay while pressed: touch, mouse and D-pad Center/Enter held. */
    val pressedAlpha: Float = 0.16f,
    /** Alpha of a whole disabled element. */
    val disabledAlpha: Float = 0.38f,
)
