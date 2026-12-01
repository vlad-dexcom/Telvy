package tv.telvy.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.NavigationLayout
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.model.Account
import tv.telvy.core.navigation.HomeRoute
import tv.telvy.core.navigation.LibraryRoute
import tv.telvy.core.navigation.SearchRoute
import tv.telvy.core.navigation.SettingsRoute
import tv.telvy.core.navigation.SignInRoute
import tv.telvy.core.navigation.TopLevelDestination
import tv.telvy.core.navigation.navigateToTopLevel
import tv.telvy.core.ui.component.TelvyDialog
import tv.telvy.data.auth.AccountStatus
import tv.telvy.data.auth.AuthAccount
import tv.telvy.feature.auth.AccountEntryState
import tv.telvy.feature.auth.AccountSwitcherTags
import tv.telvy.feature.auth.AccountSwitcherViewModel
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * account-switcher AC-16…AC-19, AC-21…AC-24, AC-26: the account entry, the picker and the switch notice in the app
 * shell ([TelvyAppContent] with stand-in destinations and a real [AccountSwitcherViewModel] on a fake repository).
 */
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class, ExperimentalComposeUiApi::class)
@Suppress("TooManyFunctions", "LargeClass") // One test per acceptance criterion, plus helpers.
internal class AccountSwitcherNavigationUiTest : NavigationRestyleUiTest() {
    private val previousLocale = Locale.getDefault()
    private var auth = SwitchingAuth()
    private lateinit var switcher: AccountSwitcherViewModel
    private var contentDialog by mutableStateOf(false)
    private var topDialog by mutableStateOf(false)

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restoreLocale() = Locale.setDefault(previousLocale)

    private fun ComposeUiTest.accountShell(deviceType: DeviceType, repository: SwitchingAuth = auth) {
        auth = repository
        // Unconfined io: the switcher's coroutines stay on the test's main dispatcher (no work after the test ends).
        switcher = AccountSwitcherViewModel(auth = { repository }, dispatchers = SameThreadDispatchers)
        setContent {
            nav = rememberNavController()
            TelvyAppContent(
                Modifier,
                deviceType,
                nav,
                overlay = { if (topDialog) StandInDialog("Pairing", alwaysOnTop = true) { topDialog = false } },
                accountSwitcher = switcher,
            ) {
                composable<HomeRoute> {
                    Box(Modifier.fillMaxSize()) {
                        ContentBlocks("home", initial = true)
                        // A bright, non-focusable area right of the expanded panel: the scrim probe (§3.8).
                        Box(Modifier.align(Alignment.BottomEnd).size(300.dp, 100.dp).background(Color.White))
                        if (contentDialog) StandInDialog("Sign out?") { contentDialog = false }
                    }
                }
                composable<SearchRoute> { ContentBlocks("search") }
                composable<LibraryRoute> { ContentBlocks("library") }
                composable<SettingsRoute> { ContentBlocks("settings") }
                composable<SignInRoute> { ContentBlocks("sign-in", initial = true) }
            }
        }
        awaitReal { switcher.entry.value !is AccountEntryState.Loading }
    }

    @Composable
    private fun StandInDialog(title: String, alwaysOnTop: Boolean = false, onDismiss: () -> Unit) {
        val focus = remember { FocusRequester() }
        TelvyDialog(title, focus, onDismissRequest = onDismiss, alwaysOnTop = alwaysOnTop) {
            TelvyButton(onClick = onDismiss, modifier = Modifier.focusRequester(focus)) { TelvyText("OK $title") }
        }
    }

    /** The switcher runs on the real main dispatcher: wait in real time, pumping the UI. */
    private fun ComposeUiTest.awaitReal(condition: () -> Boolean) {
        repeat(RealWaitSteps) {
            waitForIdle()
            if (condition()) return
            Thread.sleep(RealWaitStepMs)
        }
        waitForIdle()
        assertTrue(condition(), "condition not met in real time")
    }

    /** Waits out the 1 s guard after a switch. */
    private fun ComposeUiTest.pastGuard() {
        Thread.sleep(AccountSwitcherViewModel.CYCLE_GUARD.inWholeMilliseconds + 100)
        waitForIdle()
    }

    private fun ComposeUiTest.entry(): SemanticsNodeInteraction = onNodeWithTag(NavigationAccountTestTag)

    private fun ComposeUiTest.exists(tag: String) =
        onAllNodes(hasTestTag(tag), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.pickerOpen() = exists(AccountSwitcherTags.SHEET)

    private fun ComposeUiTest.key(key: Key) {
        onRoot().performKeyInput { pressKey(key) }
        waitForIdle()
    }

    /** OK held past the long-press timeout: KeyDown, its auto-repeats, then the KeyUp. */
    private fun ComposeUiTest.holdOk(key: Key = Key.DirectionCenter) {
        onRoot().performKeyPress(KeyEvent(key, KeyEventType.KeyDown))
        mainClock.advanceTimeBy(LongPressMillis)
        repeat(3) {
            onRoot().performKeyPress(KeyEvent(key, KeyEventType.KeyDown))
            mainClock.advanceTimeBy(50)
        }
        onRoot().performKeyPress(KeyEvent(key, KeyEventType.KeyUp))
        waitForIdle()
    }

    /** Left from the content to Home, then Up to the entry. */
    private fun ComposeUiTest.focusEntry() {
        key(Key.DirectionLeft)
        key(Key.DirectionUp)
        entry().assertIsFocused()
    }

    private fun SemanticsNodeInteraction.description(): String =
        fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().joinToString()

    // AC-16

    /** AC-16 (TV): first in the drawer; collapsed avatar only (name in semantics), expanded name without e-mail. */
    @Test
    fun ac16TvEntryAboveHomeShowsNameNotEmail() = runDesktopComposeUiTest(960, 540) {
        start()
        accountShell(DeviceType.Tv)
        onNodeWithTag("home-0").assertIsFocused()
        val account = entry().bounds()
        assertTrue(account.bottom <= item(TopLevelDestination.Home).bounds().top, "entry above Home")
        assertTrue("Anna Alpha" in entry().description())
        // Collapsed: right of the 32dp avatar only the window background (no rail background), no label pixels.
        var pixels = WindowPixels(this)
        val right = pixels.all(DpRect(53.dp, account.top, account.right, account.bottom))
        assertTrue(right.all { it.near(NavColors.background) }, "no name drawn while collapsed")

        focusEntry()
        mainClock.advanceTimeBy(1_000)
        pixels = WindowPixels(this)
        val expanded = entry().bounds()
        val label = pixels.all(DpRect(64.dp, expanded.top, expanded.right, expanded.bottom))
        assertTrue(label.any { it.luminance() > 0.5f }, "name drawn")
        assertNoText("anna@example.com")

        auth.activeAccount.value = null
        awaitReal { "Guest" in entry().description() }
        onNode(
            hasTestTag(AccountSwitcherTags.AVATAR_ICON) and hasAnyAncestor(hasTestTag(NavigationAccountTestTag)),
            useUnmergedTree = true,
        ).assertExists()
    }

    private fun ComposeUiTest.assertNoText(text: String) {
        val matcher = SemanticsMatcher("contains $text") { node ->
            val texts = node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            texts.any { text in it }
        }
        assertTrue(onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isEmpty(), "$text shown")
    }

    // AC-17

    /** AC-17 (TV): Up from Home → entry (and stays); Left from the content → Home; Right → content; expanded. */
    @Test
    fun ac17TvFocusRules() = runDesktopComposeUiTest(960, 540) {
        start()
        accountShell(DeviceType.Tv)
        key(Key.DirectionLeft)
        item(TopLevelDestination.Home).assertIsFocused()
        key(Key.DirectionUp)
        entry().assertIsFocused()
        key(Key.DirectionUp)
        entry().assertIsFocused()
        assertNear(240.dp, panel().bounds().width, "drawer expanded on the entry")
        key(Key.DirectionRight)
        entry().assertIsNotFocused()
        assertNear(72.dp, panel().bounds().width, "drawer collapsed in the content")
        key(Key.DirectionLeft)
        item(TopLevelDestination.Home).assertIsFocused()

        // After a cycle switch focus stays on the entry.
        key(Key.DirectionUp)
        key(Key.DirectionCenter)
        awaitReal { auth.calls.isNotEmpty() }
        entry().assertIsFocused()
    }

    // AC-18

    /** AC-18 (TV): short OK switches once; a held OK and Menu open the picker; the held KeyUp activates no row. */
    @Test
    fun ac18TvInput() = runDesktopComposeUiTest(960, 540) {
        start()
        accountShell(DeviceType.Tv)
        focusEntry()
        key(Key.DirectionCenter)
        awaitReal { auth.activeAccount.value == BorisAccount }
        assertEquals(listOf("switchTo:${BorisAccount.id}"), auth.calls)
        pastGuard()

        holdOk()
        assertTrue(pickerOpen(), "a held OK opens the picker")
        // Focus is on the active (Boris) row: had its KeyUp reached it, the picker would have closed.
        onNodeWithTag(AccountSwitcherTags.row(1)).assertIsFocused()
        pastGuard()
        assertEquals(1, auth.calls.size, "the held key's repeats switched nothing")
        key(Key.Back)
        assertFalse(pickerOpen())
        awaitReal { runCatching { entry().assertIsFocused() }.isSuccess }

        key(Key.Menu)
        assertTrue(pickerOpen(), "Menu opens the picker")
        key(Key.Back)
        assertEquals(1, auth.calls.size)
    }

    /** AC-18: with no signed-in account a short press opens the picker. */
    @Test
    fun ac18NoSignedInAccountOpensPicker() = runDesktopComposeUiTest(960, 540) {
        start()
        accountShell(
            DeviceType.Tv,
            SwitchingAuth(accounts = listOf(AuthAccount(BorisAccount, AccountStatus.ReauthRequired)), active = null),
        )
        focusEntry()
        key(Key.DirectionCenter)
        awaitReal { pickerOpen() }
        assertEquals(emptyList(), auth.calls)
    }

    // AC-19

    /** AC-19 (Desktop rail and side menu): first item; click cycles; right-click/long press/Shift+F10 open. */
    @Test
    fun ac19DesktopRailAndSideMenu() {
        listOf(800 to NavigationLayout.NavigationRail, 1280 to NavigationLayout.SideMenu).forEach { (width, layout) ->
            runDesktopComposeUiTest(width, 800) {
                start()
                accountShell(DeviceType.Desktop, SwitchingAuth())
                navigation(layout).assertExists()
                assertTrue(entry().bounds().bottom <= item(TopLevelDestination.Home).bounds().top, "$layout first")
                val idle = WindowPixels(this).all(entry().bounds())
                entry().performMouseInput { moveTo(center) }
                waitForIdle()
                assertTrue(WindowPixels(this).all(entry().bounds()) != idle, "$layout hover overlay")

                entry().performMouseInput { click(center) }
                awaitReal { auth.calls.size == 1 }
                assertEquals(listOf("switchTo:${BorisAccount.id}"), auth.calls, "$layout click")
                pastGuard()

                entry().performMouseInput { rightClick(center) }
                awaitReal { pickerOpen() }
                key(Key.Escape)
                assertFalse(pickerOpen())

                entry().performMouseInput { longClick(center) }
                awaitReal { pickerOpen() }
                key(Key.Escape)

                awaitReal { runCatching { entry().assertIsFocused() }.isSuccess }
                onRoot().performKeyInput { withKeyDown(Key.ShiftLeft) { pressKey(Key.F10) } }
                awaitReal { pickerOpen() }
                key(Key.Escape)
                pastGuard()
                assertEquals(1, auth.calls.size, "$layout: the menu inputs switched nothing")
            }
            org.koin.core.context.stopKoin()
        }
    }

    /** AC-19, AC-20: the bottom bar never draws the entry, even when given one. */
    @Test
    fun ac19BottomBarHasNoEntry() = runDesktopComposeUiTest(360, 640) {
        setContent {
            TelvyRoot(deviceType = DeviceType.Phone) {
                TopLevelNavigation(
                    layout = NavigationLayout.BottomBar,
                    selected = TopLevelDestination.Home,
                    onSelect = {},
                    account = AccountEntryState.Guest,
                )
            }
        }
        navigation(NavigationLayout.BottomBar).assertExists()
        entry().assertDoesNotExist()
        TopLevelDestination.entries.forEach { item(it).assertExists() }
    }

    // AC-21

    /** AC-21: never an indicator, not selected, Role.Button, with a long-click action. */
    @Test
    fun ac21EntryIsAButtonNotADestination() = runDesktopComposeUiTest(1280, 800) {
        start()
        accountShell(DeviceType.Desktop)
        val config = entry().fetchSemanticsNode().config
        assertEquals(Role.Button, config.getOrNull(SemanticsProperties.Role))
        assertFalse(config.getOrNull(SemanticsProperties.Selected) == true)
        assertNotNull(config.getOrNull(SemanticsActions.OnLongClick))
        val indicator = SemanticsMatcher("an indicator") {
            it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("nav-indicator") == true
        }
        val inEntry = onAllNodes(indicator and hasAnyAncestor(hasTestTag(NavigationAccountTestTag)), true)
        assertTrue(inEntry.fetchSemanticsNodes().isEmpty())
    }

    // AC-22

    /** AC-22: the notice names the identity (no e-mail), is a polite live region, takes no focus, goes after 3 s. */
    @Test
    fun ac22SwitchNotice() = runDesktopComposeUiTest(960, 540) {
        start()
        accountShell(DeviceType.Tv)
        focusEntry()
        key(Key.DirectionCenter)
        awaitReal { exists(AccountSwitcherTags.NOTICE) }
        val notice = onNodeWithTag(AccountSwitcherTags.NOTICE)
        notice.assertExists()
        assertTrue(onAllNodes(hasText("Switched to Boris Beta", substring = true)).fetchSemanticsNodes().isNotEmpty())
        assertNoText("boris@example.com")
        val liveRegion = notice.fetchSemanticsNode().config.getOrNull(SemanticsProperties.LiveRegion)
        assertEquals(LiveRegionMode.Polite, liveRegion)
        // Focus stays on the entry, so the drawer is expanded (240 dp): the notice stays clear of it.
        assertTrue(notice.bounds().left >= panel().bounds().right, "clear of the expanded drawer")
        entry().assertIsFocused()

        // The next OK still reaches the entry.
        pastGuard()
        key(Key.DirectionCenter)
        awaitReal { auth.calls.size == 2 }
        assertEquals("switchToGuest", auth.calls.last())

        Thread.sleep(AccountSwitcherViewModel.NOTICE_DURATION.inWholeMilliseconds + 300)
        awaitReal { !exists(AccountSwitcherTags.NOTICE) }
    }

    // AC-23

    /** AC-23: side-panel picker; focus on the active row; Guest last; e-mails; Up/Down; Esc closes to the entry. */
    @Test
    fun ac23Picker() = runDesktopComposeUiTest(1280, 800) {
        start()
        accountShell(DeviceType.Desktop)
        entry().performMouseInput { rightClick(center) }
        awaitReal { pickerOpen() }
        awaitReal { runCatching { onNodeWithTag(AccountSwitcherTags.row(0)).assertIsFocused() }.isSuccess }
        val lastAccount = onNodeWithTag(AccountSwitcherTags.row(1)).bounds()
        assertTrue(lastAccount.bottom <= onNodeWithTag(AccountSwitcherTags.GUEST).bounds().top, "Guest after accounts")
        listOf("anna@example.com", "boris@example.com").forEach {
            assertTrue(onAllNodes(hasText(it, substring = true)).fetchSemanticsNodes().isNotEmpty(), it)
        }
        assertTrue(onNodeWithTag(AccountSwitcherTags.SHEET).bounds().left > 640.dp, "side panel at the end")
        key(Key.DirectionDown)
        onNodeWithTag(AccountSwitcherTags.row(1)).assertIsFocused()
        key(Key.DirectionDown)
        onNodeWithTag(AccountSwitcherTags.GUEST).assertIsFocused()
        key(Key.DirectionDown)
        onNodeWithTag(AccountSwitcherTags.ADD).assertIsFocused()
        key(Key.DirectionUp)
        onNodeWithTag(AccountSwitcherTags.GUEST).assertIsFocused()
        key(Key.Escape)
        assertFalse(pickerOpen())
        awaitReal { runCatching { entry().assertIsFocused() }.isSuccess }
        pastGuard()
        assertEquals(emptyList(), auth.calls)

        // Guest: initial focus on the Guest row.
        auth.activeAccount.value = null
        awaitReal { "Guest" in entry().description() }
        key(Key.Menu)
        awaitReal { runCatching { onNodeWithTag(AccountSwitcherTags.GUEST).assertIsFocused() }.isSuccess }
    }

    // AC-24

    /** AC-24: with another dialog open, click, OK, long press and Menu on the entry neither switch nor open. */
    @Test
    fun ac24EntryInertUnderADialog() = runDesktopComposeUiTest(960, 540) {
        start()
        accountShell(DeviceType.Tv)
        focusEntry()
        contentDialog = true
        waitForIdle()
        onNode(hasText("OK Sign out?")).assertIsFocused()
        entry().performSemanticsAction(SemanticsActions.OnClick)
        entry().performSemanticsAction(SemanticsActions.OnLongClick)
        key(Key.Menu)
        assertTrue(contentDialog, "the dialog keeps its keys")
        pastGuard()
        assertFalse(pickerOpen())
        assertEquals(emptyList(), auth.calls)
    }

    /** AC-24: an alwaysOnTop dialog above the picker makes its rows inert; the picker refocuses afterwards. */
    @Test
    fun ac24PickerRowsInertUnderThePairingPrompt() = runDesktopComposeUiTest(960, 540) {
        start()
        accountShell(DeviceType.Tv)
        focusEntry()
        key(Key.Menu)
        awaitReal { pickerOpen() }
        topDialog = true
        waitForIdle()
        onNode(hasText("OK Pairing")).assertIsFocused()
        onNodeWithTag(AccountSwitcherTags.row(1)).performSemanticsAction(SemanticsActions.OnClick)
        onNodeWithTag(AccountSwitcherTags.GUEST).performSemanticsAction(SemanticsActions.OnClick)
        onNodeWithTag(AccountSwitcherTags.GUEST).performClick()
        pastGuard()
        assertTrue(pickerOpen(), "no ClosePicker")
        assertEquals(emptyList(), auth.calls)

        key(Key.Enter)
        assertFalse(topDialog)
        awaitReal { runCatching { onNodeWithTag(AccountSwitcherTags.row(0)).assertIsFocused() }.isSuccess }
    }

    // AC-26

    /** AC-26: Add account opens SignInRoute and closes the picker; a completed sign-in shows no notice. */
    @Test
    fun ac26AddAccountOpensSignIn() = runDesktopComposeUiTest(1280, 800) {
        start()
        accountShell(DeviceType.Desktop)
        entry().performMouseInput { rightClick(center) }
        awaitReal { pickerOpen() }
        onNodeWithTag(AccountSwitcherTags.ADD).performClick()
        awaitReal { signInShown() }
        assertFalse(pickerOpen())
        // A successful sign-in makes the new account active and pops back.
        val carol = Account("gaia-carol-0003", "Carol Delta", null, emptyList())
        auth.accounts.value = auth.accounts.value + AuthAccount(carol, AccountStatus.SignedIn)
        auth.activeAccount.value = carol
        runOnIdle { nav.popBackStack() }
        awaitReal { "Carol Delta" in entry().description() }
        assertFalse(exists(AccountSwitcherTags.NOTICE), "sign-in is not a switcher switch")
        assertEquals(emptyList(), auth.calls)

        // Sign in again on a ReauthRequired row does the same.
        auth.accounts.value = listOf(SignedInA, AuthAccount(BorisAccount, AccountStatus.ReauthRequired))
        entry().performMouseInput { rightClick(center) }
        awaitReal { pickerOpen() }
        onNodeWithTag(AccountSwitcherTags.row(1)).performClick()
        awaitReal { signInShown() }
        assertFalse(pickerOpen())
    }

    // navigation-restyle §3.8 (modal TV drawer)

    /** navigation-restyle AC-31: Back from the account entry closes the drawer to the content, popping nothing. */
    @Test
    fun drawerAc31BackFromTheAccountEntry() = runDesktopComposeUiTest(960, 540) {
        start()
        accountShell(DeviceType.Tv)
        runOnIdle { nav.navigateToTopLevel(TopLevelDestination.Search) }
        waitForIdle()
        onNodeWithTag("search-0").requestFocus()
        waitForIdle()
        val entryBefore = runOnIdle { nav.currentBackStackEntry }
        key(Key.DirectionLeft) // The selected Search item, then Home, then the entry.
        key(Key.DirectionUp)
        key(Key.DirectionUp)
        entry().assertIsFocused()
        key(Key.Back)
        onNodeWithTag("search-0").assertIsFocused()
        assertNear(72.dp, panel().bounds().width, "drawer collapsed")
        assertTrue(runOnIdle { nav.currentBackStackEntry } === entryBefore, "nothing popped")
    }

    /** A content pixel right of the expanded panel (the scrim is darkest there). */
    private fun ComposeUiTest.scrimProbe(): Color = WindowPixels(this)[800.dp, 500.dp]

    /** Precondition of the AC-37/AC-38 checks: the open drawer draws its scrim over the content. */
    private fun ComposeUiTest.assertScrimDrawn(collapsed: Color) {
        mainClock.advanceTimeBy(DrawerMediumMillis)
        val probe = scrimProbe()
        assertTrue(probe.red < collapsed.red - 2f / 255f, "the open drawer draws its scrim: $probe vs $collapsed")
    }

    /** Pixels of [rect] in the window. */
    private fun ComposeUiTest.pixels(rect: DpRect): List<Color> = WindowPixels(this).all(rect)

    /**
     * Frame-by-frame capture of [rect] right after [show] made a layer appear, in two runs: with the drawer expanded
     * and with focus in the content. Equal pixels: no scrim inside the layer's bounds while it appears.
     */
    private fun ComposeUiTest.firstFrames(rect: () -> DpRect, show: () -> Unit): List<List<Color>> {
        mainClock.autoAdvance = false
        show()
        val frames = (0 until 4).map {
            mainClock.advanceTimeByFrame()
            pixels(rect())
        }
        mainClock.autoAdvance = true
        return frames
    }

    /** navigation-restyle AC-37: the pairing prompt (alwaysOnTop) appearing over an open drawer has no scrim in it. */
    @Test
    fun drawerAc37PairingPromptAboveTheScrim() = runDesktopComposeUiTest(960, 540) {
        start()
        accountShell(DeviceType.Tv)
        // Right half of the prompt's button: clear of the collapsing panel (x < 240dp).
        val rect = {
            val b = onNode(hasText("OK Pairing")).bounds()
            DpRect(maxOf(b.left, 300.dp), b.top, b.right, b.bottom)
        }
        val collapsed = scrimProbe()
        key(Key.DirectionLeft)
        assertScrimDrawn(collapsed)
        assertNear(240.dp, panel().bounds().width, "expanded")
        val overDrawer = firstFrames(rect) { topDialog = true }
        key(Key.Enter)
        assertFalse(topDialog)
        onNodeWithTag("home-0").requestFocus()
        waitForIdle()
        mainClock.advanceTimeBy(DrawerMediumMillis)
        assertNear(72.dp, panel().bounds().width, "collapsed")
        val overContent = firstFrames(rect) { topDialog = true }
        overDrawer.zip(overContent).forEachIndexed { frame, (a, b) ->
            assertTrue(a.zip(b).all { (x, y) -> x.near(y) }, "scrim inside the prompt at frame $frame")
        }
    }

    /**
     * navigation-restyle AC-37: the account picker is drawn without scrim pixels, and when it closes focus is back on
     * the entry with the drawer expanded.
     */
    @Test
    fun drawerAc37PickerAboveTheScrimAndBackToTheEntry() = runDesktopComposeUiTest(960, 540) {
        start()
        accountShell(DeviceType.Tv)
        val collapsed = scrimProbe()
        focusEntry()
        assertScrimDrawn(collapsed)
        key(Key.Menu)
        awaitReal { pickerOpen() }
        mainClock.advanceTimeBy(DrawerMediumMillis)
        // The sheet's area right of the panel: the sheet's own pixels only, no drawer scrim over them.
        val sheet = onNodeWithTag(AccountSwitcherTags.SHEET, useUnmergedTree = true).bounds()
        val inside = DpRect(maxOf(sheet.left, 300.dp), sheet.top, sheet.right, sheet.bottom)
        val shown = pixels(inside)
        key(Key.Back)
        awaitReal { runCatching { entry().assertIsFocused() }.isSuccess }
        mainClock.advanceTimeBy(DrawerMediumMillis)
        assertNear(240.dp, panel().bounds().width, "drawer expanded on the entry again")
        key(Key.Menu)
        awaitReal { pickerOpen() }
        mainClock.advanceTimeBy(DrawerMediumMillis)
        assertTrue(shown.zip(pixels(inside)).all { (a, b) -> a.near(b) }, "the picker looks the same each time")
    }

    /** navigation-restyle AC-37: the switch notice shown while the drawer is open is drawn above the scrim. */
    @Test
    fun drawerAc37SwitchNoticeAboveTheScrim() = runDesktopComposeUiTest(960, 540) {
        start()
        accountShell(DeviceType.Tv)
        val collapsed = scrimProbe()
        focusEntry()
        key(Key.DirectionCenter)
        awaitReal { exists(AccountSwitcherTags.NOTICE) }
        entry().assertIsFocused()
        assertScrimDrawn(collapsed)
        val rect = onNodeWithTag(AccountSwitcherTags.NOTICE).bounds()
        val overDrawer = pixels(rect)
        key(Key.DirectionRight)
        mainClock.advanceTimeBy(DrawerMediumMillis)
        assertNear(72.dp, panel().bounds().width, "collapsed")
        assertTrue(exists(AccountSwitcherTags.NOTICE), "notice still shown")
        val overContent = pixels(rect)
        assertTrue(overDrawer.zip(overContent).all { (a, b) -> a.near(b) }, "scrim pixels inside the notice")
    }

    /**
     * navigation-restyle AC-38: OK on the entry cycles while the drawer is expanded (no modal open), and a
     * directional entry from the content still lands on the selected destination.
     */
    @Test
    fun drawerAc38EntryCyclesInTheOpenDrawer() = runDesktopComposeUiTest(960, 540) {
        start()
        accountShell(DeviceType.Tv)
        val collapsed = scrimProbe()
        focusEntry()
        assertNear(240.dp, panel().bounds().width, "expanded")
        assertScrimDrawn(collapsed)
        key(Key.DirectionCenter)
        awaitReal { auth.calls.isNotEmpty() }
        entry().assertIsFocused()
        assertNear(240.dp, panel().bounds().width, "still expanded")
        key(Key.DirectionRight)
        onNodeWithTag("home-0").assertIsFocused()
        key(Key.DirectionLeft)
        item(TopLevelDestination.Home).assertIsFocused()
    }

    private fun ComposeUiTest.signInShown() = runOnIdle { nav.currentDestination?.hasRoute<SignInRoute>() == true }

    @Suppress("InjectDispatcher") // The test double that keeps the switcher on the caller's thread.
    private object SameThreadDispatchers : DispatcherProvider {
        override val main: CoroutineDispatcher get() = Dispatchers.Unconfined
        override val io: CoroutineDispatcher get() = Dispatchers.Unconfined
        override val default: CoroutineDispatcher get() = Dispatchers.Unconfined
    }

    private companion object {
        const val LongPressMillis = 1_000L
        const val DrawerMediumMillis = 232L
        const val RealWaitSteps = 100
        const val RealWaitStepMs = 50L
    }
}
