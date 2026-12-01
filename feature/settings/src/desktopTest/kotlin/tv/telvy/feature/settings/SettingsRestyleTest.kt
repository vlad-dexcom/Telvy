@file:OptIn(ExperimentalTestApi::class)

package tv.telvy.feature.settings

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.DpRect
import tv.telvy.core.crash.CrashReportingCapability
import tv.telvy.core.designsystem.theme.darkTelvyColors
import java.util.Locale
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** screens-restyle AC-17…AC-23: Settings on the :core:ui dialog, sheet, notice and §3.2 rows. */
@Suppress("TooManyFunctions") // One test per AC plus small matchers.
class SettingsRestyleTest {
    private val previous = Locale.getDefault()
    private val colors = darkTelvyColors()

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restore() = Locale.setDefault(previous)

    private fun role(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)

    private fun state(value: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, value)

    private fun selected(value: Boolean) = SemanticsMatcher.expectValue(SemanticsProperties.Selected, value)

    private fun ComposeUiTest.open(section: SettingsSection) {
        onNodeWithTag(SettingsTags.section(section)).performClick()
        waitForIdle()
    }

    private fun ComposeUiTest.focusedInside(tag: String): Boolean {
        val isFocused = SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)
        val focused = onAllNodes(isFocused, useUnmergedTree = true)
            .fetchSemanticsNodes()
        val root = onNodeWithTag(tag).fetchSemanticsNode()
        return focused.any { node -> generateSequence(node) { it.parent }.any { it.id == root.id } }
    }

    private fun DpRect.contains(other: DpRect): Boolean =
        other.left >= left && other.top >= top && other.right <= right && other.bottom <= bottom

    /** Pixels of [color] (±2/255) inside [rect] (root dp) grown by [grow]. */
    private fun ComposeUiTest.count(rect: DpRect, color: Color, grow: Float = 0f): Int {
        val map = onRoot().captureToImage().toPixelMap()
        val scale = density.density
        val r = Rect(rect.left.value, rect.top.value, rect.right.value, rect.bottom.value).inflate(grow)
        val ys = (r.top * scale).toInt().coerceAtLeast(0) until (r.bottom * scale).toInt().coerceAtMost(map.height)
        val xs = (r.left * scale).toInt().coerceAtLeast(0) until (r.right * scale).toInt().coerceAtMost(map.width)
        fun Color.matches() =
            abs(red - color.red) < 0.01f && abs(green - color.green) < 0.01f && abs(blue - color.blue) < 0.01f
        return ys.sumOf { y -> xs.count { x -> map[x, y].matches() } }
    }

    /** AC-17: toggles Role.Switch, choice rows Role.Button + value, options/languages Role.RadioButton + selected. */
    @Test
    fun ac17RowSemantics() = runComposeUiTest {
        showSettings(UiFixture(), TestDevice.Desktop)
        open(SettingsSection.Playback)
        onNodeWithTag(SettingsTags.row("autoplay_next")).assert(role(Role.Switch)).assert(state("On"))
        onNodeWithTag(SettingsTags.row("quality")).assert(role(Role.Button)).assert(state("Auto"))
        onNodeWithTag(SettingsTags.row("quality")).performClick()
        waitForIdle()
        onNodeWithTag(SettingsTags.option(0)).assert(role(Role.RadioButton)).assert(selected(true))
        onNodeWithTag(SettingsTags.option(1)).assert(role(Role.RadioButton)).assert(selected(false))
        onNodeWithTag(SettingsTags.option(0)).performClick()
        waitForIdle()
        open(SettingsSection.Language)
        onNodeWithTag(SettingsTags.row("ui_language_system")).assert(role(Role.RadioButton)).assert(selected(true))
        onNodeWithTag(SettingsTags.row("ui_language_ru")).assert(role(Role.RadioButton)).assert(selected(false))
    }

    /** AC-18 (TV): the choice list is a SidePanel sheet inside the right pane; focus, trap and Back as AC-45. */
    @Test
    fun ac18TvChoiceSheet() = runComposeUiTest {
        val fixture = UiFixture(settings = FakeSettings(mapOf("preferred_codec" to "VP9")))
        fixture.viewModel.selectSection(SettingsSection.Playback)
        showSettings(fixture, TestDevice.Tv)
        press(Key.DirectionRight)
        press(Key.DirectionDown)
        onNodeWithTag(SettingsTags.row("codec")).assertIsFocused()
        press(Key.DirectionCenter)
        val sheet = onNodeWithTag(SettingsTags.OVERLAY).getBoundsInRoot()
        val pane = onNodeWithTag(SettingsTags.pane(SettingsSection.Playback)).getBoundsInRoot()
        assertTrue(pane.contains(sheet), "$sheet inside $pane")
        // 360dp of content plus the 48dp end safe area inside the panel, flush with the screen edge (§3.1a).
        assertEquals(408f, (sheet.right - sheet.left).value, 0.5f)
        assertTrue(abs((sheet.right - pane.right).value) < 0.5f, "at the end edge")
        onNodeWithTag(SettingsTags.option(2)).assertIsFocused() // VP9 is selected
        listOf(Key.DirectionLeft, Key.DirectionUp, Key.DirectionUp, Key.DirectionUp, Key.DirectionRight).forEach {
            press(it)
            assertTrue(focusedInside(SettingsTags.OVERLAY), "$it")
        }
        press(Key.Back)
        assertEquals(0, count(SettingsTags.OVERLAY))
        onNodeWithTag(SettingsTags.row("codec")).assertIsFocused()
    }

    /** AC-18 (Phone compact): the choice list is a BottomSheet with the same focus and Back behaviour. */
    @Test
    fun ac18CompactBottomSheet() = runComposeUiTest {
        val fixture = UiFixture()
        showSettings(fixture, TestDevice.PhoneCompact) {
            SettingsSectionScreen(SettingsSection.Playback, fixture.viewModel, onNavigate = {}, onBack = {})
        }
        onNodeWithTag(SettingsTags.row("codec")).performClick()
        waitForIdle()
        val sheet = onNodeWithTag(SettingsTags.OVERLAY).getBoundsInRoot()
        assertEquals(TestDevice.PhoneCompact.width.toFloat(), (sheet.right - sheet.left).value, 0.5f)
        val pane = onNodeWithTag(SettingsTags.pane(SettingsSection.Playback)).getBoundsInRoot()
        assertEquals(pane.bottom.value, sheet.bottom.value, 0.5f, "$sheet in $pane")
        assertTrue((sheet.bottom - sheet.top).value <= TestDevice.PhoneCompact.height * 0.6f + 0.5f)
        onNodeWithTag(SettingsTags.option(0)).assertIsFocused()
        press(Key.DirectionUp)
        assertTrue(focusedInside(SettingsTags.OVERLAY))
        press(Key.Back)
        assertEquals(0, count(SettingsTags.OVERLAY))
    }

    /** AC-19 (+ AC-55 reset pairing): every confirmation is a TelvyDialog, Cancel focused, tones, Back, Confirm. */
    @Test
    fun ac19Confirmations() = runComposeUiTest {
        var resets = 0
        val alice = account("acc-alice", "Alice")
        val fixture = UiFixture(
            auth = FakeAuthRepository(listOf(signedIn(alice)), alice),
            crash = FakeCrashReporting(CrashReportingCapability.LocalLogs, true),
            crashLogs = FakeCrashLogs(2),
            remotePairing = { resets++ },
        )
        showSettings(fixture, TestDevice.Tv)
        val vm = fixture.viewModel
        val destructive: List<Pair<String, () -> Unit>> = listOf(
            "Sign out of this account on this device?" to { vm.requestSignOut("acc-alice") },
            "Delete the whole search history?" to { vm.requestClearSearchHistory() },
            "Delete all crash logs?" to { vm.requestClearCrashLogs() },
            "Reset every setting to its default?" to { vm.requestResetSettings() },
            "Reset every segment category to its default action?" to { vm.requestResetSponsorBlockCategories() },
            "Reset pairing? Every phone will have to link again." to { vm.requestResetRemotePairing() },
        )
        destructive.forEach { (title, request) ->
            runOnIdle { request() }
            waitForIdle()
            onNodeWithTag(SettingsTags.OVERLAY).assert(
                SemanticsMatcher("pane title starts with $title") {
                    it.config.getOrElseNullable(SemanticsProperties.PaneTitle) { null }?.startsWith(title) == true
                },
            )
            onNodeWithTag(SettingsTags.CANCEL).assertIsFocused()
            val confirm = onNodeWithTag(SettingsTags.CONFIRM).getBoundsInRoot()
            assertTrue(count(confirm, colors.error) > 0, "$title: confirm label in the error role")
            assertEquals(0, count(confirm, colors.primary), "$title: confirm is not the Primary button")
            press(Key.Back)
            assertNull(vm.state.value.confirmation, title)
        }
        assertEquals(0, resets)
        assertEquals(emptyList(), fixture.auth.calls)
        runOnIdle { vm.requestResetRemotePairing() }
        waitForIdle()
        onNodeWithTag(SettingsTags.CANCEL).performClick()
        waitForIdle()
        assertEquals(0, resets, "Cancel never confirms")
        runOnIdle { vm.requestResetRemotePairing() }
        waitForIdle()
        onNodeWithTag(SettingsTags.CONFIRM).performClick()
        waitForIdle()
        assertEquals(1, resets, "only Confirm calls confirm()")
    }

    /** AC-19: Apply import is a Neutral confirmation (Primary confirm). */
    @Test
    fun ac19ApplyImportIsNeutral() = runComposeUiTest {
        val source = UiFixture(settings = FakeSettings(mapOf("autoplay_next" to false)))
        source.viewModel.export("password1".toCharArray(), "password1".toCharArray())
        val fixture = UiFixture()
        fixture.files.toOpen = FileResult.Read(source.files.saved!!)
        showSettings(fixture, TestDevice.Tv)
        runOnIdle { fixture.viewModel.import("password1".toCharArray()) }
        waitForIdle()
        assertTrue(fixture.viewModel.state.value.confirmation is Confirmation.ApplyImport)
        onNodeWithTag(SettingsTags.CANCEL).assertIsFocused()
        val confirm = onNodeWithTag(SettingsTags.CONFIRM).getBoundsInRoot()
        assertTrue(count(confirm, colors.primary) > 0)
        assertEquals(0, count(confirm, colors.error))
    }

    /** AC-20: "Segment categories" disclosure, expanded on entry; collapse/expand; enabled with SponsorBlock off. */
    @Test
    fun ac20SegmentCategoriesDisclosure() = runComposeUiTest {
        val categories =
            listOf("Sponsor", "SelfPromo", "Interaction", "Intro", "Outro", "Preview", "MusicOfftopic", "Filler")
                .map { "category_$it" } + "sponsorblock_reset"
        val fixture = UiFixture(settings = FakeSettings(mapOf("sponsorblock_enabled" to false)))
        showSettings(fixture, TestDevice.Desktop)
        open(SettingsSection.Privacy)
        val disclosure = onNodeWithTag(SettingsTags.row("sponsorblock_categories"))
        disclosure.assert(role(Role.Button)).assert(state("Expanded")).assertIsEnabled()
        onNodeWithText("8 categories").assertExists()
        categories.forEach { onNodeWithTag(SettingsTags.row(it)).assertIsNotEnabled() }
        disclosure.performScrollTo().performClick()
        waitForIdle()
        disclosure.assert(state("Collapsed"))
        categories.forEach { assertEquals(0, count(SettingsTags.row(it)), it) }
        disclosure.performClick()
        waitForIdle()
        categories.forEach { assertEquals(1, count(SettingsTags.row(it)), it) }
    }

    /** AC-21: privacy descriptions and attributions are visible with the disclosure collapsed (never inside it). */
    @Test
    fun ac21PrivacyTextsOutsideTheDisclosure() = runComposeUiTest {
        showSettings(UiFixture(crash = FakeCrashReporting(CrashReportingCapability.RemoteOptIn)), TestDevice.Desktop)
        open(SettingsSection.Privacy)
        onNodeWithTag(SettingsTags.row("sponsorblock_categories")).performScrollTo().performClick()
        waitForIdle()
        listOf(
            "Only the first 4 characters of a hash of the video ID are sent to SponsorBlock",
            "Sends the segment ID, not the video ID",
            "returnyoutubedislikeapi.com",
            "Replaces clickbait titles",
            "dearrow-thumb.ajay.app",
            "Turning it off can break playback",
            "no local history on this device and sends nothing to your YouTube account history",
            "a random installation ID, device model and OS version",
            "CC BY-NC-SA 4.0",
            "Dislike estimates from returnyoutubedislike.com",
        ).forEach { onNodeWithText(it, substring = true).assertExists(it) }
        assertEquals(2, count(SettingsTags.ATTRIBUTION))
    }

    /** AC-22 (TV): selected section ≠ focused pane row ≠ focused section (indicator bar vs focus ring). */
    @Test
    fun ac22SelectedVsFocused() = runComposeUiTest {
        val fixture = UiFixture()
        fixture.viewModel.selectSection(SettingsSection.Search)
        showSettings(fixture, TestDevice.Tv)
        val section = onNodeWithTag(SettingsTags.section(SettingsSection.Search)).getBoundsInRoot()
        onNodeWithTag(SettingsTags.section(SettingsSection.Search)).assertIsFocused()
        val focusedSectionRing = count(section, colors.focusRing, grow = 8f)
        val focusedSectionBar = count(section, colors.primary)
        press(Key.DirectionRight)
        onNodeWithTag(SettingsTags.row("search_suggestions")).assertIsFocused()
        val row = onNodeWithTag(SettingsTags.row("search_suggestions")).getBoundsInRoot()
        val selectedRing = count(section, colors.focusRing, grow = 8f)
        val selectedBar = count(section, colors.primary)
        val rowRing = count(row, colors.focusRing, grow = 8f)
        assertTrue(focusedSectionRing > 0 && focusedSectionBar > 0, "focused + selected: ring and bar")
        assertTrue(selectedRing == 0 && selectedBar > 0, "selected, not focused: bar only")
        assertTrue(rowRing > 0, "focused row: ring")
    }

    /** AC-23: messages are TelvyNotice live regions that disappear after 5 s of virtual time. */
    @Test
    fun ac23MessageNotice() = runComposeUiTest {
        val fixture = UiFixture()
        showSettings(fixture, TestDevice.Desktop)
        mainClock.autoAdvance = false
        runOnIdle {
            fixture.viewModel.requestClearSearchHistory()
            fixture.viewModel.confirm()
        }
        mainClock.advanceTimeByFrame()
        onNodeWithTag(SettingsTags.MESSAGE)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        mainClock.advanceTimeBy(4_900)
        assertEquals(1, count(SettingsTags.MESSAGE))
        mainClock.advanceTimeBy(200)
        mainClock.advanceTimeByFrame()
        assertEquals(0, count(SettingsTags.MESSAGE))
    }
}
