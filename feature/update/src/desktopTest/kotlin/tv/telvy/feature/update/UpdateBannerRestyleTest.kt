package tv.telvy.feature.update

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.designsystem.theme.darkTelvyColors
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.core.ui.component.TelvyNotice
import tv.telvy.core.ui.component.TelvyTone
import tv.telvy.data.updater.UpdateState
import java.util.Locale
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** screens-restyle AC-57…AC-59: the update banner as a TelvyNotice (§3.11). AC-56 = UpdateBannerTest (AC-33). */
@OptIn(ExperimentalTestApi::class)
class UpdateBannerRestyleTest {
    private var previousLocale: Locale = Locale.getDefault()
    private val colors = darkTelvyColors()

    @BeforeTest
    fun english() {
        previousLocale = Locale.getDefault()
        Locale.setDefault(Locale.ENGLISH)
    }

    @AfterTest
    fun restore() {
        Locale.setDefault(previousLocale)
    }

    private fun available() = FakeUpdateService(UpdateState.Available(sampleRelease, fromAutoCheck = true))

    private fun ComposeUiTest.pixels(node: SemanticsNodeInteraction, inset: Int = 0, side: Int? = null): List<Color> {
        val map = onRoot().captureToImage().toPixelMap()
        val scale = density.density
        val b = node.getBoundsInRoot()
        val l = (b.left.value * scale).toInt() + inset
        val t = (b.top.value * scale).toInt() + inset
        val r = side?.let { l + it } ?: (b.right.value * scale).toInt()
        val bottom = side?.let { t + it } ?: (b.bottom.value * scale).toInt()
        return (t until bottom).flatMap { y -> (l until r).map { x -> map[x, y] } }
    }

    private fun Color.near(other: Color): Boolean =
        abs(red - other.red) <= TOLERANCE &&
            abs(green - other.green) <= TOLERANCE &&
            abs(blue - other.blue) <= TOLERANCE

    /**
     * AC-57: tags kept; the banner is a TelvyNotice(Info) whose icon renders exactly like a reference
     * TelvyNotice(Info, icon = SystemUpdate) and not like the default Info icon; Details is the Primary (gold) pill,
     * Later the Secondary one.
     */
    @Test
    fun ac57BannerIsAnInfoNoticeWithTheSystemUpdateIcon() = runComposeUiTest {
        var inset = 0.dp
        setContent {
            Device(DeviceType.Desktop, 1280, 800) {
                inset = TelvyTheme.spacing.m
                Column {
                    UpdateBanner(UpdateViewModel(available()), {}, Modifier.width(600.dp))
                    TelvyNotice("Ref", Modifier.width(600.dp).testTag("ref"), TelvyTone.Info, TelvyIcon.SystemUpdate)
                    TelvyNotice("Ref", Modifier.width(600.dp).testTag("info"), TelvyTone.Info)
                }
            }
        }
        waitForIdle()
        listOf(UpdateTags.BANNER, UpdateTags.BANNER_DETAILS, UpdateTags.BANNER_LATER).forEach {
            onNodeWithTag(it).assertExists()
        }
        val px = (inset.value * density.density).toInt()
        val iconSide = (ICON.value * density.density).toInt()
        val banner = pixels(onNodeWithTag(UpdateTags.BANNER), px, iconSide)
        assertTrue(banner.any { it.near(colors.onSurfaceVariant) }, "the Info-tone icon is drawn")
        assertEquals(pixels(onNodeWithTag("ref"), px, iconSide), banner)
        assertNotEquals(pixels(onNodeWithTag("info"), px, iconSide), banner)
        assertTrue(pixels(onNodeWithTag(UpdateTags.BANNER_DETAILS)).count { it.near(colors.primary) } > 0)
        assertEquals(0, pixels(onNodeWithTag(UpdateTags.BANNER_LATER)).count { it.near(colors.primary) })
    }

    /**
     * AC-58 (TV): with the banner above the content, focus starts where the content puts it; Up from the top of the
     * content reaches Details; Down from the banner returns to the content.
     */
    @Test
    fun ac58TvBannerIsReachedByDpadOnly() = runComposeUiTest {
        setContent {
            Device(DeviceType.Tv, 1920, 1080) {
                Column {
                    UpdateBanner(UpdateViewModel(available()), {})
                    Row {
                        val focus = remember { FocusRequester() }
                        BasicText("first", Modifier.size(200.dp).testTag("first").initialFocus(focus).focusable())
                        BasicText("second", Modifier.size(200.dp).testTag("second").focusable())
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithTag("first").assertIsFocused()
        press(Key.DirectionUp)
        onNodeWithTag(UpdateTags.BANNER_DETAILS).assertIsFocused()
        press(Key.DirectionDown)
        onNodeWithTag("first").assertIsFocused()
    }

    /** AC-59: the banner text is plain text — markup in the version string is shown literally. */
    @Test
    fun ac59BannerTextIsPlain() = runComposeUiTest {
        setContent {
            Device(DeviceType.Desktop, 1280, 800) {
                UpdateBannerContent("<b>x</b>", onOpen = {}, onLater = {}, modifier = Modifier.fillMaxWidth())
            }
        }
        onNodeWithText("Telvy <b>x</b> is available.").assertExists()
    }

    private companion object {
        const val TOLERANCE = 8f / 255f
        val ICON = 24.dp
    }
}
