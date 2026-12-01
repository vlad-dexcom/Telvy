package tv.telvy.core.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AuthRequiredReason
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.component.TelvyMessage
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.action_show_all
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** cards-and-rows-restyle AC-21…AC-23: empty/error states, TelvyIconButton, the "All" string. */
@OptIn(ExperimentalTestApi::class)
class StatesRestyleTest {
    private val previous = Locale.getDefault()

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restore() = Locale.setDefault(previous)

    private val isButton = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    /** Texts, roles and descriptions of every unmerged node under [tag] (the tag node itself excluded). */
    private fun ComposeUiTest.semanticsUnder(tag: String): List<String> =
        onAllNodes(hasAnyAncestor(hasTestTag(tag)), useUnmergedTree = true).fetchSemanticsNodes().map { it.describe() }

    private fun SemanticsNode.describe(): String = listOf(
        config.getOrNull(SemanticsProperties.Text)?.joinToString(),
        config.getOrNull(SemanticsProperties.Role)?.toString(),
        config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString(),
    ).joinToString("|")

    /** Bounding box (root dp) of the pixels of [color] inside [area]. */
    private fun Pixels.extent(area: DpRect, color: Color): DpRect? {
        var l = Float.MAX_VALUE
        var t = Float.MAX_VALUE
        var r = -1f
        var b = -1f
        val step = 1f / pxPerDp
        var y = area.top.value
        while (y < area.bottom.value) {
            var x = area.left.value
            while (x < area.right.value) {
                if (this[x.dp, y.dp].near(color, 0.02f)) {
                    l = minOf(l, x)
                    t = minOf(t, y)
                    r = maxOf(r, x)
                    b = maxOf(b, y)
                }
                x += step
            }
            y += step
        }
        return if (r < 0) null else DpRect(l.dp, t.dp, (r + step).dp, (b + step).dp)
    }

    /**
     * cards-and-rows-restyle AC-21: ErrorState shows its stateIcon tinted `error`, EmptyState its icon tinted
     * `onSurfaceMuted`; icons have no semantics node, the semantics equal v1's TelvyMessage; icon 48dp Phone / 64dp TV.
     */
    @Suppress("LongMethod") // Phone and TV for both states.
    @Test
    fun ac21StatesWithIcons() {
        for ((device, size) in listOf(DeviceType.Phone to 48.dp, DeviceType.Tv to 64.dp)) {
            runComposeUiTest {
                var retries = 0
                screen(device, 1000.dp, 1000.dp) {
                    Column {
                        Box(Modifier.size(1000.dp, 400.dp)) {
                            ErrorState(AppError.Network("x"), onRetry = { retries++ }, Modifier.testTag("error"))
                        }
                        Box(Modifier.size(1000.dp, 400.dp)) {
                            TelvyMessage(
                                "No connection. Check your network and try again.",
                                Modifier.testTag("v1"),
                                actionLabel = "Retry",
                                onAction = {},
                            )
                        }
                    }
                }
                assertEquals(semanticsUnder("v1"), semanticsUnder("error"), "$device ErrorState semantics = v1")
                val text = onNode(
                    hasText("No connection.", substring = true) and hasAnyAncestor(hasTestTag("error")),
                    true
                ).bounds()
                val above = DpRect(0.dp, text.top - 120.dp, 1000.dp, text.top)
                val icon = Pixels(this).extent(above, Colors.error)
                assertTrue(icon != null, "$device error icon")
                val width = (icon.right - icon.left).value
                assertTrue(width <= size.value + 1 && width >= size.value * 0.75f, "$device icon width $width")
                onNode(hasAnyAncestor(hasTestTag("error")) and isButton).performClick()
                assertEquals(1, retries)
            }
            runComposeUiTest {
                screen(device, 1000.dp, 1000.dp) {
                    Column {
                        Box(Modifier.size(1000.dp, 400.dp)) {
                            EmptyState(
                                "Nothing",
                                Modifier.testTag("empty"),
                                TelvyIcon.History,
                                "Refresh",
                                onAction = {}
                            )
                        }
                        Box(Modifier.size(1000.dp, 400.dp)) {
                            TelvyMessage("Nothing", Modifier.testTag("v1"), actionLabel = "Refresh", onAction = {})
                        }
                    }
                }
                assertEquals(semanticsUnder("v1"), semanticsUnder("empty"), "$device EmptyState semantics = v1")
                val text = onNode(hasText("Nothing") and hasAnyAncestor(hasTestTag("empty")), true).bounds()
                val icon = Pixels(
                    this
                ).extent(DpRect(0.dp, text.top - 120.dp, 1000.dp, text.top), Colors.onSurfaceMuted)
                assertTrue(icon != null, "$device empty icon")
                val height = (icon.bottom - icon.top).value
                assertTrue(height <= size.value + 1 && height >= size.value * 0.75f, "$device icon height $height")
            }
        }
        runComposeUiTest {
            screen(DeviceType.Desktop) {
                ErrorState(AppError.AuthRequired(AuthRequiredReason.NotSignedIn, "x"), {}, Modifier.testTag("e"))
            }
            onNode(hasAnyAncestor(hasTestTag("e")) and isButton).assertDoesNotExist()
        }
    }

    /**
     * cards-and-rows-restyle AC-22: TelvyIconButton Role.Button + description; Enter / Center / touch / click call
     * onClick once each; disabled is neither focusable nor clickable; v2 ring on TV focus; circle 40dp Phone/Desktop,
     * 48dp TV; Phone layout bounds ≥ 48dp.
     */
    @Test
    fun ac22IconButton() {
        for ((device, circle) in listOf(
            DeviceType.Phone to 40.dp,
            DeviceType.Desktop to 40.dp,
            DeviceType.Tv to 48.dp
        )) {
            runComposeUiTest {
                var clicks = 0
                var enabled by mutableStateOf(true)
                screen(device) {
                    Box(Modifier.padding(40.dp)) {
                        TelvyIconButton(
                            TelvyIcon.Close,
                            "Close",
                            { clicks++ },
                            Modifier.testTag("b"),
                            enabled = enabled
                        )
                    }
                }
                val button = onNodeWithTag("b")
                button.assert(isButton).assert(hasContentDescription("Close"))
                val bounds = button.bounds()
                val side = (bounds.right - bounds.left).value
                if (device == DeviceType.Phone) assertTrue(side >= 48f, "phone touch target $side")
                val px = Pixels(this)
                val fill = px.extent(bounds, Colors.surface)!!
                assertEquals(circle.value, (fill.right - fill.left).value, 1f, "$device circle")

                button.performClick()
                button.requestFocus()
                press(Key.Enter)
                press(Key.DirectionCenter)
                if (device == DeviceType.Tv) {
                    val top = DpRect(fill.left - 8.dp, fill.top - 8.dp, fill.right + 8.dp, fill.top)
                    assertTrue(px.extent(top, Colors.focusRing) == null, "no ring before focus")
                    assertTrue(Pixels(this).extent(top, Colors.focusRing) != null, "v2 ring on TV focus")
                }
                // Touch near the edge of the layout bounds: inside the touch target, outside the circle on Phone.
                button.performTouchInput { click(Offset(2f, height / 2f)) }
                waitForIdle()
                assertEquals(4, clicks, "$device clicks")

                enabled = false
                waitForIdle()
                button.assert(!isFocusable)
                button.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Disabled))
                button.performTouchInput { click() }
                waitForIdle()
                assertEquals(4, clicks, "$device disabled")
            }
        }
    }

    /** cards-and-rows-restyle AC-23: action_show_all resolves in en and ru (key parity: designsystem AC-17). */
    @Test
    fun ac23ShowAllString() {
        listOf(Locale.ENGLISH to "All", Locale.forLanguageTag("ru") to "Все").forEach { (locale, expected) ->
            Locale.setDefault(locale)
            var text = ""
            runComposeUiTest {
                setContent { text = stringResource(Res.string.action_show_all) }
                waitForIdle()
            }
            assertEquals(expected, text)
        }
    }
}
