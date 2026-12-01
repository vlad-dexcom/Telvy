@file:OptIn(ExperimentalTestApi::class)

package tv.telvy.feature.remote

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.designsystem.theme.darkTelvyColors
import tv.telvy.core.ui.component.TelvyNotice
import tv.telvy.core.ui.component.TelvyTone
import tv.telvy.data.remote.testing.FakeRemoteControl
import java.util.Locale
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** screens-restyle AC-51, AC-52 and the AC-50 restyle checks: the pairing prompt on TelvyDialog (§3.10). */
@Suppress("TooManyFunctions") // One test per AC plus small helpers.
class PairingPromptRestyleTest {
    private var previousLocale: Locale = Locale.getDefault()
    private val primary = darkTelvyColors().primary

    @BeforeTest
    fun english() {
        previousLocale = Locale.getDefault()
        Locale.setDefault(Locale.ENGLISH)
    }

    @AfterTest
    fun restore() {
        Locale.setDefault(previousLocale)
    }

    private fun ComposeUiTest.pastGuard() {
        mainClock.advanceTimeBy(PromptInputGuard.inWholeMilliseconds + 100)
        waitForIdle()
    }

    private fun ComposeUiTest.focusedTags(): List<String> =
        onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }

    /**
     * AC-51: Deny precedes Allow in traversal and Right-key order; from the prompt's appearance until the first D-pad
     * key no element other than Deny is focused at any frame (the screen below had focus before); after Right Allow
     * is focused and, once the guard has passed, Enter approves.
     */
    @Test
    fun ac51DenyFirstAndOnlyDenyFocusedUntilTheFirstMove() = runComposeUiTest {
        val remote = FakeRemoteControl()
        mainClock.autoAdvance = false
        setContent {
            Device {
                Box(Modifier.fillMaxSize()) {
                    val below = remember { FocusRequester() }
                    Box(Modifier.fillMaxSize().testTag("below").initialFocus(below).focusable())
                    RemotePairingPrompt(remote)
                }
            }
        }
        mainClock.advanceTimeByFrame()
        waitForIdle()
        assertEquals(listOf("below"), focusedTags())
        remote.pairingRequests.value = listOf(request("p1", name = "Pixel 9a"))
        // Every frame from the first composed one: Deny, and only Deny, holds focus.
        repeat(FRAMES) { frame ->
            mainClock.advanceTimeByFrame()
            waitForIdle()
            assertEquals(listOf(RemoteTags.DENY), focusedTags(), "frame $frame")
        }
        val order = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Role)).fetchSemanticsNodes()
            .mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }
        assertTrue(order.indexOf(RemoteTags.DENY) in 0 until order.indexOf(RemoteTags.ALLOW), "traversal $order")
        val deny = onNodeWithTag(RemoteTags.DENY).getBoundsInRoot()
        val allow = onNodeWithTag(RemoteTags.ALLOW).getBoundsInRoot()
        assertTrue(deny.right <= allow.left, "Deny before Allow: $deny / $allow")
        press(Key.DirectionRight)
        onNodeWithTag(RemoteTags.ALLOW).assertIsFocused()
        press(Key.Enter)
        assertEquals(emptyList(), remote.calls, "confirm within the guard does nothing")
        pastGuard()
        press(Key.Enter)
        assertEquals(listOf("approve:r-p1"), remote.calls)
    }

    /**
     * AC-51: Allow never has the Primary colours and, with neither button showing focus (Touch mode, no focus
     * visuals), renders exactly like Deny: same size, same fill and outline. A Primary reference button is detectable.
     */
    @Test
    fun ac51AllowIsNotPrimaryAndLooksLikeDeny() = runComposeUiTest {
        val remote = FakeRemoteControl()
        remote.pairingRequests.value = listOf(request("p1"))
        setContent {
            Device {
                Column(Modifier.fillMaxSize()) {
                    TelvyButton(onClick = {}, modifier = Modifier.testTag(REFERENCE)) { TelvyText("Reference") }
                    Box(Modifier.weight(1f)) { RemotePairingPrompt(remote) }
                }
            }
        }
        waitForIdle()
        val pixels = onRoot().captureToImage().toPixelMap()
        val scale = density.density
        fun colours(tag: String): List<Color> {
            val b = onNodeWithTag(tag).getBoundsInRoot()
            val l = (b.left.value * scale).toInt()
            val t = (b.top.value * scale).toInt()
            val r = (b.right.value * scale).toInt()
            val bottom = (b.bottom.value * scale).toInt()
            return (t until bottom).flatMap { y -> (l until r).map { x -> pixels[x, y] } }
        }
        fun primaryCount(tag: String) = colours(tag).count { it.near(primary) }
        assertTrue(primaryCount(REFERENCE) > 0, "the Primary reference is detectable")
        assertEquals(0, primaryCount(RemoteTags.DENY))
        assertEquals(0, primaryCount(RemoteTags.ALLOW))
        val deny = onNodeWithTag(RemoteTags.DENY).getBoundsInRoot()
        val allow = onNodeWithTag(RemoteTags.ALLOW).getBoundsInRoot()
        assertEquals(deny.bottom - deny.top, allow.bottom - allow.top, "same height")
        // Same container: the dominant colour (fill) and the colour at the left edge's vertical centre (outline).
        fun dominant(tag: String) = colours(tag).groupingBy { it }.eachCount().maxBy { it.value }.key
        assertEquals(dominant(RemoteTags.DENY), dominant(RemoteTags.ALLOW))
        fun edge(b: DpRect) = pixels[(b.left.value * scale).toInt() + 1, ((b.top + b.bottom).value / 2 * scale).toInt()]
        assertEquals(edge(deny), edge(allow))
    }

    @Composable
    private fun Screen(type: DeviceType, width: Dp, height: Dp, content: @Composable () -> Unit) {
        Box(Modifier.requiredSize(width, height)) { TelvyRoot(deviceType = type) { content() } }
    }

    private fun ComposeUiTest.warningLayouts(): List<TextLayoutResult> =
        onAllNodes(hasAnyAncestor(hasTestTag(RemoteTags.PROMPT_WARNING)), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .filter { SemanticsActions.GetTextLayoutResult in it.config }
            .map { node ->
                val results = mutableListOf<TextLayoutResult>()
                node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
                results.single()
            }

    private fun ComposeUiTest.assertWarningReadable(type: DeviceType, width: Dp, height: Dp, label: String) {
        val layouts = warningLayouts()
        assertTrue(layouts.isNotEmpty(), "$label: warning text")
        layouts.forEach {
            assertFalse(it.hasVisualOverflow, "$label: overflow")
            assertTrue((0 until it.lineCount).none { line -> it.isLineEllipsized(line) }, "$label: ellipsis")
        }
        val text = onNode(
            hasAnyAncestor(hasTestTag(RemoteTags.PROMPT_WARNING)) and
                SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult),
            useUnmergedTree = true,
        )
        text.performScrollTo()
        waitForIdle()
        val window = DpRect(0.dp, 0.dp, width, height)
        val warning = onNodeWithTag(RemoteTags.PROMPT_WARNING).getBoundsInRoot()
        val deny = onNodeWithTag(RemoteTags.DENY).getBoundsInRoot()
        assertTrue(warning.bottom <= deny.top, "$label ($type): warning above Deny: $warning / $deny")
        assertTrue(warning.top >= window.top && warning.bottom <= window.bottom, "$label: warning visible $warning")
        assertTrue(deny.top >= window.top && deny.bottom <= window.bottom, "$label: buttons visible $deny")
    }

    /**
     * AC-52: the spoofing warning is a TelvyNotice(Warning) in the dialog above the buttons, with no own dismiss
     * action, fully readable (no overflow, no ellipsis, inside the viewport after scrolling) in en and ru on TV and a
     * 360×640 phone, with the buttons visible.
     */
    @Test
    fun ac52WarningIsAReadableNoticeAboveTheButtons() {
        listOf(Locale.ENGLISH, Locale.forLanguageTag("ru")).forEach { locale ->
            listOf(Triple(DeviceType.Tv, 960.dp, 540.dp), Triple(DeviceType.Phone, 360.dp, 640.dp)).forEach {
                    (type, width, height) ->
                Locale.setDefault(locale)
                runComposeUiTest {
                    val remote = FakeRemoteControl()
                    remote.pairingRequests.value = listOf(request("p1", name = "Pixel 9a", claims = true))
                    setContent { Screen(type, width, height) { RemotePairingPrompt(remote) } }
                    waitForIdle()
                    assertWarningReadable(type, width, height, "$locale $type")
                    // No own dismiss action: neither the notice nor anything inside it is clickable or focusable.
                    val inside = hasAnyAncestor(hasTestTag(RemoteTags.PROMPT_WARNING))
                    assertEquals(0, onAllNodes(inside and hasClickAction(), true).fetchSemanticsNodes().size)
                    assertFalse(SemanticsActions.OnClick in onNodeWithTag(RemoteTags.PROMPT_WARNING).config())
                    assertEquals(
                        0,
                        onAllNodes(inside and SemanticsMatcher.keyIsDefined(SemanticsProperties.Focused), true)
                            .fetchSemanticsNodes().size,
                    )
                }
            }
        }
    }

    /**
     * AC-52: the notice shows the warning icon: its icon square renders exactly like that of a reference
     * TelvyNotice(Warning) and differs from an Error notice (Warning and Error share the colour, not the icon).
     */
    @Test
    fun ac52WarningShowsTheWarningIcon() = runComposeUiTest {
        val remote = FakeRemoteControl()
        remote.pairingRequests.value = listOf(request("p1", claims = true))
        var inset = 0.dp
        setContent {
            Device {
                inset = TelvyTheme.spacing.m
                Column(Modifier.fillMaxSize()) {
                    TelvyNotice("Reference", Modifier.width(400.dp).testTag("ref_warning"), TelvyTone.Warning)
                    TelvyNotice("Reference", Modifier.width(400.dp).testTag("ref_error"), TelvyTone.Error)
                    Box(Modifier.weight(1f)) { RemotePairingPrompt(remote) }
                }
            }
        }
        waitForIdle()
        val pixels = onRoot().captureToImage().toPixelMap()
        val scale = density.density

        // 24 dp: the icon size outside TV (Device provides the TV layout, whose icon is 30 dp; 24 dp lies inside).
        fun icon(node: SemanticsNodeInteraction): List<Color> {
            val b = node.getBoundsInRoot()
            val l = ((b.left + inset).value * scale).toInt()
            val t = ((b.top + inset).value * scale).toInt()
            val side = (ICON_SAMPLE.value * scale).toInt()
            return (t until t + side).flatMap { y -> (l until l + side).map { x -> pixels[x, y] } }
        }
        val prompt = icon(onNodeWithTag(RemoteTags.PROMPT_WARNING))
        val warning = icon(onNodeWithTag("ref_warning"))
        val error = icon(onNodeWithTag("ref_error"))
        assertTrue(prompt.any { it.near(darkTelvyColors().error) }, "an icon in the error role is drawn")
        assertEquals(warning, prompt)
        assertNotEquals(error, prompt)
    }

    /** AC-50 (restyle): the device name stays plain text in the title; markup is shown literally. */
    @Test
    fun ac50DeviceNameIsPlainText() = runComposeUiTest {
        val remote = FakeRemoteControl()
        remote.pairingRequests.value = listOf(request("p1", name = "<b>Pixel</b>"))
        setContent { Device { RemotePairingPrompt(remote) } }
        waitForIdle()
        assertEquals(1, onAllNodes(hasText("Allow <b>Pixel</b> to control Telvy?"), true).fetchSemanticsNodes().size)
        onNodeWithTag(RemoteTags.PROMPT).assertPaneTitle("Allow <b>Pixel</b> to control Telvy?")
    }

    private fun SemanticsNodeInteraction.config() = fetchSemanticsNode().config

    private fun SemanticsNodeInteraction.assertPaneTitle(title: String) =
        assertEquals(title, config().getOrNull(SemanticsProperties.PaneTitle))

    private fun Color.near(other: Color): Boolean =
        abs(red - other.red) <= TOLERANCE &&
            abs(green - other.green) <= TOLERANCE &&
            abs(blue - other.blue) <= TOLERANCE

    private companion object {
        const val REFERENCE = "reference"
        const val FRAMES = 30
        const val TOLERANCE = 8f / 255f
        val ICON_SAMPLE = 24.dp
    }
}
