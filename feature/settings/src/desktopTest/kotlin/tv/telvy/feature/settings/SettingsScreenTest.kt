package tv.telvy.feature.settings

import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocusable
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import tv.telvy.core.crash.CrashReportingCapability
import tv.telvy.core.designsystem.theme.darkTelvyColors
import tv.telvy.core.navigation.SettingsSectionRoute
import tv.telvy.core.navigation.SignInRoute
import tv.telvy.core.navigation.UpdateRoute
import tv.telvy.core.settings.AppSettings
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
@Suppress("TooManyFunctions") // One test per acceptance criterion.
class SettingsScreenTest {
    private val previous = Locale.getDefault()

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restore() = Locale.setDefault(previous)

    private val sectionTitles = listOf("Accounts", "Playback", "Search", "Privacy", "Language", "Backup", "About")

    private val withoutRemote = SettingsSection.entries - SettingsSection.RemoteControl - SettingsSection.LinkedTvs

    private fun ComposeUiTest.sectionTitlesInOrder(): List<String> =
        withoutRemote.map { section ->
            val node = onNodeWithTag(SettingsTags.section(section), useUnmergedTree = false).fetchSemanticsNode()
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString { it.text }
        }

    private fun ComposeUiTest.open(section: SettingsSection) {
        onNodeWithTag(SettingsTags.section(section)).performClick()
        waitForIdle()
    }

    /** AC-5: the seven sections in §1 order with localized titles on every device type. */
    @Test
    fun ac5SectionsInOrderOnEveryDevice() {
        TestDevice.entries.forEach { device ->
            runComposeUiTest {
                showSettings(UiFixture(), device)
                assertEquals(sectionTitles, sectionTitlesInOrder(), device.name)
                val tops = withoutRemote.map { onNodeWithTag(SettingsTags.section(it)).getBoundsInRoot().top }
                onNodeWithTag(SettingsTags.section(SettingsSection.RemoteControl)).assertDoesNotExist()
                onNodeWithTag(SettingsTags.section(SettingsSection.LinkedTvs)).assertDoesNotExist()
                assertEquals(tops.sorted(), tops, device.name)
            }
        }
        runComposeUiTest {
            Locale.setDefault(Locale.forLanguageTag("ru"))
            showSettings(UiFixture(), TestDevice.Desktop)
            onNodeWithText("Аккаунты").assertExists()
            onNodeWithText("Конфиденциальность").assertExists()
        }
    }

    /** AC-6: activating a toggle writes its key; a change through Settings is shown. */
    @Test
    fun ac6ToggleRowWritesAndReflects() = runComposeUiTest {
        val fixture = UiFixture()
        showSettings(fixture, TestDevice.Desktop)
        open(SettingsSection.Search)
        onNodeWithTag(SettingsTags.row("search_history")).performScrollTo().performClick()
        waitForIdle()
        assertEquals(false, fixture.settings.values.value["search_history_enabled"])
        onNodeWithTag(SettingsTags.row("search_history")).assert(stateIs("Off"))
        fixture.settings.values.value = emptyMap()
        waitForIdle()
        onNodeWithTag(SettingsTags.row("search_history")).assert(stateIs("On"))
    }

    /** voice-search AC-26: the Android TV search toggle is shown on Android, writes its key, absent on Desktop. */
    @Test
    fun voiceSearchAc26TvGlobalSearchToggle() {
        runComposeUiTest {
            val fixture = UiFixture()
            showSettings(fixture, TestDevice.Desktop)
            open(SettingsSection.Search)
            onNodeWithText("Show Telvy results in Android TV search").assertExists()
            onNodeWithText("Android TV search can show Telvy videos. What you type there is sent to YouTube.")
                .assertExists()
            onNodeWithTag(SettingsTags.row("search_tv_global")).assert(stateIs("On"))
                .performScrollTo().performClick()
            waitForIdle()
            assertEquals(false, fixture.settings.values.value["tv_global_search_enabled"])
            onNodeWithTag(SettingsTags.row("search_tv_global")).assert(stateIs("Off"))
        }
        runComposeUiTest {
            val env = testEnvironment.copy(distribution = SettingsDistribution.Desktop)
            showSettings(UiFixture(environment = env), TestDevice.Desktop)
            open(SettingsSection.Search)
            assertEquals(1, count(SettingsTags.row("search_history")))
            assertEquals(0, count(SettingsTags.row("search_tv_global")))
        }
    }

    /** AC-7: the quality list offers Auto + the heights and the choice is written. */
    @Test
    fun ac7ChoiceRowOffersSpecValues() = runComposeUiTest {
        val fixture = UiFixture(settings = FakeSettings(mapOf("preferred_codec" to "XYZ")))
        showSettings(fixture, TestDevice.Desktop)
        open(SettingsSection.Playback)
        onNodeWithTag(SettingsTags.row("codec")).assert(stateIs("Auto"))
        onNodeWithTag(SettingsTags.row("quality")).performScrollTo().performClick()
        waitForIdle()
        val labels = (0 until 10).map { i ->
            onNodeWithTag(
                SettingsTags.option(i)
            ).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString { it.text }
        }
        assertEquals(listOf("Auto", "144p", "240p", "360p", "480p", "720p", "1080p", "1440p", "2160p", "4320p"), labels)
        assertEquals(0, count(SettingsTags.option(10)))
        onNodeWithTag(SettingsTags.option(6)).performScrollTo().performClick()
        waitForIdle()
        assertEquals(1080, fixture.settings.values.value["preferred_max_height"])
        assertEquals(0, count(SettingsTags.OVERLAY))
        onNodeWithTag(SettingsTags.row("speed")).performScrollTo().performClick()
        waitForIdle()
        assertEquals(8, (0 until 20).count { count(SettingsTags.option(it)) == 1 })
        onNodeWithText("1.25×").assertExists()
    }

    /** AC-8: hidden software-decoding and AFR rows. */
    @Test
    fun ac8HiddenRows() = runComposeUiTest {
        val env = testEnvironment.copy(afrSupported = false, softwareDecodingConfigurable = false)
        showSettings(UiFixture(environment = env), TestDevice.Desktop)
        open(SettingsSection.Playback)
        assertEquals(0, count(SettingsTags.row("software_decoding")) + count(SettingsTags.row("afr")))
        assertEquals(1, count(SettingsTags.row("autoplay_next")))
    }

    /** AC-10, AC-12, AC-14: account rows, "Google account" without a name, "Sign in again", add-account reason. */
    @Test
    fun ac10AccountRows() = runComposeUiTest {
        val alice = account("acc-alice", "Alice", "alice@example.com")
        val noName = account("acc-x", "", "x@example.com")
        val stale = account("acc-stale", "Stale", null)
        val fixture = UiFixture(
            auth = FakeAuthRepository(
                listOf(signedIn(alice), signedIn(noName), reauth(stale)),
                alice,
                secureStorage = false
            ),
        )
        showSettings(fixture, TestDevice.Desktop)
        onNodeWithText("Alice").assertExists()
        onNodeWithText("Google account").assertExists()
        onNodeWithText("alice@example.com", substring = true).assertExists()
        onNodeWithTag(
            SettingsTags.row("account_acc-alice")
        ).assert(SemanticsMatcher.expectValue(SemanticsProperties.Selected, true))
        onNodeWithTag(SettingsTags.row("account_acc-stale")).assert(hasTextContaining("Sign in again"))
        onNodeWithTag(SettingsTags.row("account_acc-stale")).performScrollTo().performClick()
        waitForIdle()
        assertEquals(listOf<Any>(SignInRoute), fixture.navigated)
        onNodeWithTag(SettingsTags.row("add_account")).assertIsNotEnabled()
        onNodeWithTag(SettingsTags.ADD_ACCOUNT_REASON).assertExists()
        onNodeWithTag(SettingsTags.row("sign_out_acc-alice")).performScrollTo().performClick()
        waitForIdle()
        onNodeWithText("Sign out of this account on this device?").assertExists()
        onNodeWithTag(SettingsTags.CONFIRM).performClick()
        waitForIdle()
        assertEquals(listOf("signOut:acc-alice"), fixture.auth.calls)
    }

    /** AC-17: privacy rows in order with the third-party descriptions and attributions. */
    @Test
    fun ac17PrivacyOrderAndTexts() = runComposeUiTest {
        showSettings(UiFixture(crash = FakeCrashReporting(CrashReportingCapability.RemoteOptIn)), TestDevice.Desktop)
        open(SettingsSection.Privacy)
        val order =
            listOf(
                "sponsorblock", "sponsorblock_views", "category_Sponsor", "ryd", "dearrow", "dearrow_thumbnails",
                "botguard", "record_watch_history", "crash",
            )
        val tops = order.map { onNodeWithTag(SettingsTags.row(it)).fetchSemanticsNode().positionInRoot.y }
        assertEquals(tops.sorted(), tops)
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
        onNodeWithTag(SettingsTags.row("sponsorblock")).assert(stateIs("On"))
        listOf("sponsorblock_views", "ryd", "dearrow", "dearrow_thumbnails", "crash").forEach {
            onNodeWithTag(SettingsTags.row(it)).assert(stateIs("Off"))
        }
    }

    /** AC-52: sub-options and categories are disabled (not focusable) while the parent is off; values kept. */
    @Test
    fun ac52DisabledSubOptions() = runComposeUiTest {
        val fixture = UiFixture(
            settings = FakeSettings(mapOf("sponsorblock_enabled" to false, "sponsorblock_send_views" to true))
        )
        showSettings(fixture, TestDevice.Tv)
        open(SettingsSection.Privacy)
        listOf("sponsorblock_views", "category_Sponsor", "sponsorblock_reset", "dearrow_thumbnails").forEach {
            onNodeWithTag(SettingsTags.row(it)).assertIsNotEnabled()
            onNodeWithTag(SettingsTags.row(it)).assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Focused))
        }
        onNodeWithTag(SettingsTags.row("sponsorblock_views")).assert(stateIs("On"))
        onNodeWithTag(SettingsTags.row("category_Sponsor")).performScrollTo().performClick()
        waitForIdle()
        assertEquals(0, count(SettingsTags.OVERLAY))
    }

    /** AC-53: the 8 categories with their action names; choosing one calls setAction. */
    @Test
    fun ac53CategoryRows() = runComposeUiTest {
        val fixture = UiFixture()
        showSettings(fixture, TestDevice.Desktop)
        open(SettingsSection.Privacy)
        listOf("Sponsor", "SelfPromo", "Interaction", "Intro", "Outro", "Preview", "MusicOfftopic", "Filler").forEach {
            onNodeWithTag(SettingsTags.row("category_$it")).assertExists()
        }
        onNodeWithTag(SettingsTags.row("category_Sponsor")).assert(stateIs("Skip automatically"))
        onNodeWithTag(SettingsTags.row("category_Filler")).performScrollTo().performClick()
        waitForIdle()
        onNodeWithTag(SettingsTags.option(1)).performScrollTo().performClick()
        waitForIdle()
        assertEquals(
            tv.telvy.player.api.SegmentAction.Ask,
            fixture.categories.actions.value[tv.telvy.core.model.SegmentCategory.Filler]
        )
        onNodeWithTag(SettingsTags.row("category_Filler")).assert(stateIs("Ask to skip"))
    }

    /** AC-18: Desktop local logs show the toggle, "Open folder" and "Clear" with the count. */
    @Test
    fun ac18LocalLogRows() = runComposeUiTest {
        val fixture = UiFixture(
            crash = FakeCrashReporting(CrashReportingCapability.LocalLogs, true),
            crashLogs = FakeCrashLogs(2)
        )
        showSettings(fixture, TestDevice.Desktop)
        open(SettingsSection.Privacy)
        onNodeWithTag(SettingsTags.row("crash")).assert(stateIs("On"))
        onNodeWithText("Clear crash logs (2)").assertExists()
        onNodeWithTag(SettingsTags.row("crash_open_folder")).performScrollTo().performClick()
        waitForIdle()
        assertEquals(1, fixture.crashLogs!!.opened)
    }

    /** AC-20: System / English / Русский, each in its own language. */
    @Test
    fun ac20LanguageOptions() = runComposeUiTest {
        val fixture = UiFixture(language = FakeLanguageApplier(visibleNow = false))
        showSettings(fixture, TestDevice.Desktop)
        open(SettingsSection.Language)
        onNodeWithText("System").assertExists()
        onNodeWithText("English").assertExists()
        onNodeWithText("Русский").performScrollTo().performClick()
        waitForIdle()
        assertEquals("ru", fixture.settings.values.value["ui_language"])
        onNodeWithTag(SettingsTags.MESSAGE).assert(hasTextContaining("after Telvy restarts"))
    }

    /** AC-35, AC-48: no file picker message; password fields expose only their label and clear after an attempt. */
    @Test
    fun ac48PasswordFieldsAndNoPicker() = runComposeUiTest {
        val fixture = UiFixture()
        showSettings(fixture, TestDevice.Desktop)
        open(SettingsSection.Backup)
        val field = onNode(
            hasContentDescription("Password") and hasAnyAncestor(hasTestTag(SettingsTags.row("password")))
        )
        field.performTextInput("hunter2-secret")
        waitForIdle()
        val config = field.fetchSemanticsNode().config
        assertEquals(listOf("Password"), config[SemanticsProperties.ContentDescription])
        assertTrue(config.getOrNull(SemanticsProperties.EditableText) == null)
        assertTrue(config.contains(SemanticsProperties.Password))
        onNodeWithTag(SettingsTags.row("export")).performScrollTo().performClick()
        waitForIdle()
        onNodeWithTag(SettingsTags.MESSAGE).assert(hasTextContaining("do not match"))
        assertEquals(0, fixture.files.saves)
        onNodeWithText("hunter2-secret", substring = true).assertDoesNotExist()
    }

    /** AC-35: without a file picker the section says so and Export/Import are disabled. */
    @Test
    fun ac35NoFilePicker() = runComposeUiTest {
        showSettings(UiFixture(files = FakeFileGateway(available = false)), TestDevice.Desktop)
        open(SettingsSection.Backup)
        onNodeWithTag(SettingsTags.NO_FILE_PICKER).assertExists()
        onNodeWithTag(SettingsTags.row("export")).assertIsNotEnabled()
        onNodeWithTag(SettingsTags.row("import")).assertIsNotEnabled()
    }

    /** AC-48: every row exposes a role and a state description. */
    @Test
    fun ac48RolesAndStates() = runComposeUiTest {
        showSettings(UiFixture(), TestDevice.Desktop)
        open(SettingsSection.Playback)
        onNodeWithTag(
            SettingsTags.row("autoplay_next")
        ).assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
        onNodeWithTag(SettingsTags.row("autoplay_next")).assert(stateIs("On"))
        onNodeWithTag(
            SettingsTags.row("quality")
        ).assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        onNodeWithTag(SettingsTags.row("quality")).assert(stateIs("Auto"))
    }

    /** AC-40, AC-41: version, distribution, GPL notice and source URL; update rows only when supported. */
    @Test
    fun ac40AboutAndUpdates() = runComposeUiTest {
        val fixture = UiFixture(
            environment = testEnvironment.copy(
                distribution = SettingsDistribution.AndroidFoss,
                updatesSupported = false
            )
        )
        showSettings(fixture, TestDevice.Desktop)
        open(SettingsSection.About)
        onNodeWithTag(SettingsTags.VERSION).assert(hasTextContaining("Version 1.2.3"))
        onNodeWithTag(SettingsTags.VERSION).assert(hasTextContaining("Android (F-Droid build)"))
        onNodeWithText("GNU General Public License v3.0", substring = true).assertExists()
        onNodeWithText("https://github.com/vlad-dexcom/Telvy", substring = true).assertExists()
        assertEquals(0, count(SettingsTags.row("check_updates")) + count(SettingsTags.row("auto_check")))
    }

    /** AC-41: with updates supported, "Check for updates" emits UpdateRoute and the toggle edits UpdateAutoCheck. */
    @Test
    fun ac41UpdateRows() = runComposeUiTest {
        val full = UiFixture()
        showSettings(full, TestDevice.Desktop)
        open(SettingsSection.About)
        onNodeWithTag(SettingsTags.row("check_updates")).performScrollTo().performClick()
        onNodeWithTag(SettingsTags.row("auto_check")).performScrollTo().performClick()
        waitForIdle()
        assertEquals(listOf<Any>(UpdateRoute), full.navigated)
        assertEquals(false, full.settings.values.value[AppSettings.UpdateAutoCheck.name])
    }

    /** AC-45: TV focus model of the two panes. */
    @Test
    fun ac45TvFocus() = runComposeUiTest {
        val fixture = UiFixture()
        fixture.viewModel.selectSection(SettingsSection.Search)
        showSettings(fixture, TestDevice.Tv)
        onNodeWithTag(SettingsTags.section(SettingsSection.Search)).assertIsFocused()
        press(Key.DirectionDown)
        onNodeWithTag(SettingsTags.section(SettingsSection.Privacy)).assertIsFocused()
        assertEquals(SettingsSection.Privacy, fixture.viewModel.state.value.selectedSection)
        assertEquals(1, count(SettingsTags.pane(SettingsSection.Privacy)))
        press(Key.DirectionUp)
        press(Key.DirectionRight)
        onNodeWithTag(SettingsTags.row("search_suggestions")).assertIsFocused()
        press(Key.DirectionDown)
        onNodeWithTag(SettingsTags.row("search_history")).assertIsFocused()
        press(Key.DirectionLeft)
        onNodeWithTag(SettingsTags.section(SettingsSection.Search)).assertIsFocused()
        press(Key.DirectionRight)
        press(Key.DirectionDown)
        press(Key.DirectionDown)
        onNodeWithTag(SettingsTags.row("clear_search_history")).assertIsFocused()
        // A confirmation traps focus until it is closed; Back closes it and refocuses its row.
        press(Key.DirectionCenter)
        onNodeWithTag(SettingsTags.CANCEL).assertIsFocused()
        listOf(Key.DirectionLeft, Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft).forEach { press(it) }
        assertTrue(onAllNodesWithTag(SettingsTags.OVERLAY).fetchSemanticsNodes().isNotEmpty())
        assertTrue(isFocusedInside(SettingsTags.OVERLAY))
        press(Key.Back)
        assertEquals(0, count(SettingsTags.OVERLAY))
        onNodeWithTag(SettingsTags.row("clear_search_history")).assertIsFocused()
        // Back from the pane focuses the section; Back from the list is left to the chrome (not consumed here).
        press(Key.Back)
        onNodeWithTag(SettingsTags.section(SettingsSection.Search)).assertIsFocused()
    }

    /** AC-45: a choice list opened with OK traps focus; Back closes it and restores the opener row. */
    @Test
    fun ac45TvChoiceListTrapsFocus() = runComposeUiTest {
        val fixture = UiFixture()
        fixture.viewModel.selectSection(SettingsSection.Playback)
        showSettings(fixture, TestDevice.Tv)
        press(Key.DirectionRight)
        press(Key.DirectionDown)
        onNodeWithTag(SettingsTags.row("codec")).assertIsFocused()
        press(Key.DirectionCenter)
        onNodeWithTag(SettingsTags.option(0)).assertIsFocused()
        repeat(6) { press(Key.DirectionDown) }
        onNodeWithTag(SettingsTags.option(3)).assertIsFocused()
        press(Key.DirectionLeft)
        assertTrue(isFocusedInside(SettingsTags.OVERLAY))
        press(Key.Back)
        onNodeWithTag(SettingsTags.row("codec")).assertIsFocused()
        assertEquals(null, fixture.settings.values.value["preferred_codec"])
    }

    /** AC-46: compact phones push SettingsSectionRoute; the section screen shows the pane and a Back button. */
    @Test
    fun ac46CompactPhonePushesSectionRoute() = runComposeUiTest {
        val fixture = UiFixture()
        showSettings(fixture, TestDevice.PhoneCompact)
        assertEquals(0, count(SettingsTags.TWO_PANES))
        open(SettingsSection.Privacy)
        assertEquals(listOf<Any>(SettingsSectionRoute("Privacy")), fixture.navigated)
    }

    /** AC-46: the compact section screen shows the section and a Back button. */
    @Test
    fun ac46CompactSectionScreen() = runComposeUiTest {
        val fixture = UiFixture()
        var backs = 0
        showSettings(fixture, TestDevice.PhoneCompact) {
            SettingsSectionScreen(SettingsSection.Privacy, fixture.viewModel, onNavigate = {}, onBack = { backs++ })
        }
        onNodeWithTag(SettingsTags.row("sponsorblock")).assertExists()
        onNodeWithTag(SettingsTags.BACK).performClick()
        waitForIdle()
        assertEquals(1, backs)
    }

    /** AC-46: expanded phones and Desktop use two panes; arrow keys behave as on TV on Desktop. */
    @Test
    fun ac46DesktopTwoPanesWithArrows() = runComposeUiTest {
        showSettings(UiFixture(), TestDevice.Desktop)
        assertEquals(1, count(SettingsTags.TWO_PANES))
        onNodeWithTag(SettingsTags.section(SettingsSection.Accounts)).assertIsFocused()
        press(Key.DirectionDown)
        onNodeWithTag(SettingsTags.section(SettingsSection.Playback)).assertIsFocused()
        press(Key.DirectionRight)
        onNodeWithTag(SettingsTags.row("quality")).assertIsFocused()
        press(Key.DirectionLeft)
        onNodeWithTag(SettingsTags.section(SettingsSection.Playback)).assertIsFocused()
    }

    /** AC-46: expanded phones use two panes, without initial focus (touch first). */
    @Test
    fun ac46ExpandedPhoneTwoPanes() = runComposeUiTest {
        showSettings(UiFixture(), TestDevice.PhoneExpanded)
        assertEquals(1, count(SettingsTags.TWO_PANES))
        onNodeWithTag(SettingsTags.section(SettingsSection.Accounts)).assertIsNotFocused()
    }

    /**
     * AC-47: on TV the focused row draws the focus highlight and the layout keeps the overscan padding — exactly once
     * (TV spacing audit: the screen used to add it inside the already padded shell, 96/54dp): the section list sits on
     * the 48/27dp safe area and the pane scrolls up to the screen edges with it as content padding.
     * designsystem-v2 AC-30: the ring is sampled in the theme's `focusRing` colour (vermilion), and — focus states
     * v2 — it is drawn outside the focused row (on all four sides), not inside it.
     */
    @Test
    fun ac47TvFocusHighlightAndOverscan() = runComposeUiTest {
        showSettings(UiFixture(), TestDevice.Tv)
        val list = onNodeWithTag(SettingsTags.SECTION_LIST).getBoundsInRoot()
        assertEquals(48f, list.left.value, 0.5f, "overscan once: $list")
        val firstSection = onNodeWithTag(SettingsTags.section(SettingsSection.Accounts)).getBoundsInRoot()
        assertEquals(27f, firstSection.top.value, 0.5f, "overscan once: $firstSection")
        assertEquals(540f, list.bottom.value, 0.5f, "section list scrolls to the bottom edge: $list")
        val pane = onNodeWithTag(SettingsTags.pane(SettingsSection.Accounts)).getBoundsInRoot()
        assertEquals(960f, pane.right.value, 0.5f, "pane edge to edge: $pane")
        assertEquals(0f, pane.top.value, 0.5f, "pane edge to edge: $pane")
        assertEquals(40f, (pane.left - list.right).value, 0.5f, "pane gap ≥ FocusGlowBleed")
        val rows = onAllNodes(isFocusable() and hasAnyAncestor(hasTestTag(SettingsTags.pane(SettingsSection.Accounts))))
            .fetchSemanticsNodes().map { it.boundsInRoot.right / it.layoutInfo.density.density }
        assertTrue(rows.isNotEmpty() && rows.all { it <= 960 - 48 + 0.5f }, "pane content inside the overscan: $rows")
        val focused = onNodeWithTag(SettingsTags.section(SettingsSection.Accounts))
        focused.assertIsFocused()
        val ring = darkTelvyColors().focusRing
        val sides = ringSides(SettingsTags.section(SettingsSection.Accounts), ring)
        assertEquals(RingSides(inside = 0, top = true, bottom = true, left = true, right = true), sides)
        // Top/bottom bands of a neighbour reach the focused row's ring across the 8dp row gap; the sides cannot.
        val other = ringSides(SettingsTags.section(SettingsSection.Playback), ring)
        assertEquals(Triple(0, false, false), Triple(other.inside, other.left, other.right), "unfocused row: $other")
    }

    /**
     * designsystem-v2 AC-26: the first section row of the TV settings list and the first row of the section pane
     * show `focusRing` pixels on all four sides; the pane's first row stays at the pane's top (positions unchanged
     * by `focusBleed` + padding).
     */
    @Test
    fun designsystemV2Ac26TvSettingsRingsAreNotClipped() = runComposeUiTest {
        showSettings(UiFixture(), TestDevice.Tv)
        val ring = darkTelvyColors().focusRing
        val first = SettingsTags.section(SettingsSection.Accounts)
        onNodeWithTag(first).assertIsFocused()
        assertEquals(RingSides(0, top = true, bottom = true, left = true, right = true), ringSides(first, ring))
        press(Key.DirectionRight)
        val paneTag = SettingsTags.pane(SettingsSection.Accounts)
        val focusedInPane = onAllNodes(isFocused() and hasAnyAncestor(hasTestTag(paneTag))).fetchSemanticsNodes()
        val row = focusedInPane.single()
        val paneTop = onNodeWithTag(paneTag).getBoundsInRoot().top
        val rowTop = row.boundsInRoot.top / row.layoutInfo.density.density
        assertEquals(paneTop.value + 27f, rowTop, 0.5f, "first pane row on the top safe area")
        val tag = row.config[androidx.compose.ui.semantics.SemanticsProperties.TestTag]
        assertEquals(RingSides(0, top = true, bottom = true, left = true, right = true), ringSides(tag, ring))
    }

    private data class RingSides(
        val inside: Int,
        val top: Boolean,
        val bottom: Boolean,
        val left: Boolean,
        val right: Boolean,
    )

    /** `focusRing` pixels inside [tag]'s bounds and in the 12dp band outside each side's middle (whole window). */
    private fun ComposeUiTest.ringSides(tag: String, ring: androidx.compose.ui.graphics.Color): RingSides {
        val map = onRoot().captureToImage().toPixelMap()
        val root = onRoot().getBoundsInRoot()
        val scale = map.width / (root.right - root.left).value
        val b = onNodeWithTag(tag).getBoundsInRoot()
        fun px(v: androidx.compose.ui.unit.Dp) = (v.value * scale).toInt()
        val l = px(b.left)
        val t = px(b.top)
        val r = px(b.right)
        val bo = px(b.bottom)
        val band = px(12.dp)
        val cx = (l + r) / 2
        val cy = (t + bo) / 2
        var inside = 0
        for (y in t + 1 until bo - 1) for (x in l + 1 until r - 1) if (map[x, y] == ring) inside++
        fun any(points: List<Pair<Int, Int>>) =
            points.any { (x, y) -> x in 0 until map.width && y in 0 until map.height && map[x, y] == ring }
        return RingSides(
            inside = inside,
            top = any((1..band).map { cx to t - it }),
            bottom = any((0 until band).map { cx to bo + it }),
            left = any((1..band).map { l - it to cy }),
            right = any((0 until band).map { r + it to cy }),
        )
    }

    private fun stateIs(value: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, value)

    private fun hasTextContaining(text: String) = hasText(text, substring = true)

    private fun ComposeUiTest.isFocusedInside(tag: String): Boolean =
        onAllNodes(isFocused() and hasAnyAncestor(hasTestTag(tag))).fetchSemanticsNodes().isNotEmpty()

    /**
     * remote-control AC-54 (feature part): the app's slot is listed after Privacy only when given, D-pad Right from the
     * section list enters it, and Back returns to the list.
     */
    @Test
    fun remoteControlAc54SlotSectionAfterPrivacy() = runComposeUiTest {
        val fixture = UiFixture()
        fixture.viewModel.selectSection(SettingsSection.RemoteControl)
        showSettings(fixture, TestDevice.Tv) {
            SettingsScreen(fixture.viewModel, onNavigate = {}) {
                androidx.compose.foundation.layout.Column {
                    tv.telvy.core.designsystem.component.TelvyButton(
                        onClick = {},
                        modifier = androidx.compose.ui.Modifier.testTag("slot_first"),
                    ) { tv.telvy.core.designsystem.component.TelvyText("Allow control from phone") }
                }
            }
        }
        val tops = listOf(SettingsSection.Privacy, SettingsSection.RemoteControl, SettingsSection.Language)
            .map { onNodeWithTag(SettingsTags.section(it)).getBoundsInRoot().top }
        assertEquals(tops.sorted(), tops)
        onNodeWithTag(SettingsTags.section(SettingsSection.RemoteControl)).assertIsFocused()
        press(Key.DirectionRight)
        onNodeWithTag("slot_first").assertIsFocused()
        press(Key.Back)
        onNodeWithTag(SettingsTags.section(SettingsSection.RemoteControl)).assertIsFocused()
    }

    /** remote-sender AC-S41: "Linked TVs" is listed after Privacy only with its slot, and shows the slot's content. */
    @Test
    fun senderAcS41LinkedTvsSlotSectionAfterPrivacy() = runComposeUiTest {
        val fixture = UiFixture()
        fixture.viewModel.selectSection(SettingsSection.LinkedTvs)
        showSettings(fixture, TestDevice.Desktop) {
            SettingsScreen(
                fixture.viewModel,
                onNavigate = {},
                linkedTvsSection = { tv.telvy.core.designsystem.component.TelvyText("Linked slot") },
            )
        }
        val tops = listOf(SettingsSection.Privacy, SettingsSection.LinkedTvs, SettingsSection.Language)
            .map { onNodeWithTag(SettingsTags.section(it)).getBoundsInRoot().top }
        assertEquals(tops.sorted(), tops)
        onNodeWithText("Linked TVs").assertExists()
        onNodeWithText("Linked slot").assertExists()
    }
}
