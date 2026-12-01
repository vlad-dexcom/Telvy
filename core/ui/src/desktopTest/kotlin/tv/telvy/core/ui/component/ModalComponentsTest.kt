package tv.telvy.core.ui.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import tv.telvy.core.designsystem.adaptive.AdaptiveInfo
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.ui.Colors
import tv.telvy.core.ui.Pixels
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.core.ui.bounds
import tv.telvy.core.ui.isFocusable
import tv.telvy.core.ui.near
import tv.telvy.core.ui.press
import tv.telvy.core.ui.samePixelsAs
import tv.telvy.core.ui.screen
import tv.telvy.core.ui.textLayout
import tv.telvy.core.ui.textNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** screens-restyle AC-1…AC-8: TelvyDialog, TelvyDialogActions, TelvySheet, TelvyNotice. */
// InternalComposeUiApi: raw KeyEvents, the test input API refuses a repeated keyDown (held Back).
@OptIn(ExperimentalTestApi::class, InternalComposeUiApi::class)
@Suppress("TooManyFunctions") // One test per AC plus small helpers.
class ModalComponentsTest {
    private val longText = "A long notice that must never be truncated. ".repeat(7).take(300)

    @Suppress("LongParameterList") // Every TelvyDialog behaviour knob of AC-1…AC-3.
    @Composable
    private fun TwoButtonDialog(
        first: FocusRequester,
        focused: MutableList<String>? = null,
        onDismiss: () -> Unit = {},
        dismissOnBack: Boolean = true,
        inputGuard: Duration = Duration.ZERO,
        onUserInput: (() -> Unit)? = null,
    ) {
        TelvyDialog(
            title = "Title",
            defaultFocus = first,
            onDismissRequest = onDismiss,
            modifier = Modifier.testTag(DIALOG),
            dismissOnBack = dismissOnBack,
            inputGuard = inputGuard,
            onUserInput = onUserInput,
        ) {
            listOf(A, B).forEach { tag ->
                TelvyButton(
                    onClick = {},
                    modifier = Modifier
                        .testTag(tag)
                        .then(if (tag == A) Modifier.focusRequester(first) else Modifier)
                        .onFocusChanged { if (it.isFocused) focused?.add(tag) },
                ) { TelvyText(tag) }
            }
        }
    }

    private fun ComposeUiTest.focusedInside(tag: String): Boolean {
        val isFocused = SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)
        val focused = onAllNodes(isFocused, useUnmergedTree = true)
            .fetchSemanticsNodes()
        val root = onNodeWithTag(tag).fetchSemanticsNode()
        return focused.any { node -> generateSequence(node) { it.parent }.any { it.id == root.id } }
    }

    /** [downs] KeyDowns (auto-repeat of a held key), then one KeyUp. */
    private fun ComposeUiTest.keyDownUp(key: Key, downs: Int = 1) {
        repeat(downs) { onRoot().performKeyPress(KeyEvent(key, KeyEventType.KeyDown)) }
        onRoot().performKeyPress(KeyEvent(key, KeyEventType.KeyUp))
        waitForIdle()
    }

    /** AC-1: focus goes to defaultFocus; the other button is never focused. */
    @Test
    fun ac1DefaultFocusOnly() = runComposeUiTest {
        val focused = mutableListOf<String>()
        screen(DeviceType.Tv) { TwoButtonDialog(remember { FocusRequester() }, focused) }
        onNodeWithTag(A).assertIsFocused()
        assertEquals(listOf(A), focused)
    }

    /** AC-2: D-pad trapped from every button, nothing behind is focused, a scrim click does not reach behind. */
    @Test
    fun ac2TrapsFocusAndPointer() = runComposeUiTest {
        var behindClicks = 0
        var behindFocused = false
        screen(DeviceType.Tv) {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().clickable { behindClicks++ })
                Box(Modifier.size(48.dp).onFocusChanged { if (it.isFocused) behindFocused = true }.focusable())
                TwoButtonDialog(remember { FocusRequester() })
            }
        }
        listOf(A, B).forEach { start ->
            listOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight).forEach { key ->
                if (start == B) press(Key.DirectionRight)
                press(key)
                assertTrue(focusedInside(DIALOG), "$start + $key")
                press(Key.DirectionLeft)
            }
        }
        onRoot().performTouchInput { click(androidx.compose.ui.geometry.Offset(5f, 5f)) }
        waitForIdle()
        assertEquals(0, behindClicks)
        assertFalse(behindFocused)
    }

    /** AC-3: Back on KeyUp once (held Back too), dismissOnBack = false, the input guard and onUserInput. */
    @Test
    fun ac3BackAndGuard() = runComposeUiTest {
        var dismissed = 0
        var inputs = 0
        var dismissOnBack by mutableStateOf(true)
        var guard by mutableStateOf(Duration.ZERO)
        var key by mutableStateOf(0)
        screen(DeviceType.Tv) {
            androidx.compose.runtime.key(key) {
                TwoButtonDialog(
                    remember { FocusRequester() },
                    onDismiss = { dismissed++ },
                    dismissOnBack = dismissOnBack,
                    inputGuard = guard,
                    onUserInput = { inputs++ },
                )
            }
        }
        onRoot().performKeyPress(KeyEvent(Key.Back, KeyEventType.KeyDown))
        waitForIdle()
        assertEquals(0, dismissed, "KeyDown is consumed without dismissing")
        onRoot().performKeyPress(KeyEvent(Key.Back, KeyEventType.KeyUp))
        waitForIdle()
        assertEquals(1, dismissed)
        keyDownUp(Key.Back, downs = 4)
        assertEquals(2, dismissed, "a held Back acts once")
        keyDownUp(Key.Escape)
        assertEquals(3, dismissed)
        assertEquals(9, inputs, "every key event (2 + 5 + 2) reports input")
        val beforeClick = inputs
        onNodeWithTag(B).performTouchInput { click() }
        waitForIdle()
        assertTrue(inputs > beforeClick, "pointer events report input")

        dismissOnBack = false
        waitForIdle()
        keyDownUp(Key.Back)
        assertEquals(3, dismissed)

        mainClock.autoAdvance = false
        dismissOnBack = true
        guard = 1.seconds
        key++
        mainClock.advanceTimeByFrame()
        mainClock.advanceTimeBy(500)
        keyDownUp(Key.Back)
        mainClock.advanceTimeByFrame()
        assertEquals(3, dismissed, "Back before the guard does nothing")
        mainClock.advanceTimeBy(600)
        keyDownUp(Key.Back)
        mainClock.advanceTimeByFrame()
        assertEquals(4, dismissed, "Back after the guard dismisses once")
    }

    /** AC-3a: no key except D-pad moves leaves the dialog; a LocalModalOpen-aware global handler stays quiet. */
    @Test
    fun ac3aKeyBlocking() = runComposeUiTest {
        val screenKeys = mutableListOf<Key>()
        val rootKeys = mutableListOf<Key>()
        val global = mutableListOf<Key>()
        var shown by mutableStateOf(true)
        val below = FocusRequester()
        screen(DeviceType.Tv) {
            val counter = remember { ModalStack() }
            CompositionLocalProvider(LocalModalOpen provides counter) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .onPreviewKeyEvent {
                            if (!counter.isOpen && it.type == KeyEventType.KeyDown) global += it.key
                            false
                        }
                        .onKeyEvent {
                            if (it.type == KeyEventType.KeyDown) rootKeys += it.key
                            false
                        },
                ) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .onPreviewKeyEvent {
                                screenKeys += it.key
                                false
                            }
                            .onKeyEvent {
                                screenKeys += it.key
                                false
                            },
                    ) { Box(Modifier.size(48.dp).testTag(BELOW).focusRequester(below).focusable()) }
                    if (shown) {
                        val area = remember { FocusRequester() }
                        // The actions row: a focusable, non-clickable area (Enter is not handled) and a button.
                        TelvyDialog("Title", area, onDismissRequest = {}, modifier = Modifier.testTag(DIALOG)) {
                            Box(Modifier.size(48.dp).testTag(AREA).focusRequester(area).focusable())
                            TelvyButton(onClick = {}, modifier = Modifier.testTag(A)) { TelvyText(A) }
                        }
                    }
                }
            }
        }
        onNodeWithTag(AREA).assertIsFocused()
        val blocked = listOf(Key.Enter, Key.MediaPlayPause, Key.MediaNext, Key.A, Key.Search, Key.VoiceAssist)
        blocked.forEach { press(it) }
        assertEquals(emptyList(), screenKeys)
        assertEquals(emptyList(), global)
        assertEquals(emptyList(), rootKeys.filter { it in blocked })
        press(Key.DirectionRight)
        onNodeWithTag(A).assertIsFocused()

        shown = false
        waitForIdle()
        runOnIdle { below.requestFocus() }
        press(Key.MediaPlayPause)
        assertEquals(listOf(Key.MediaPlayPause), global, "the global handler acts again after the dialog closed")
    }

    /** AC-3b: focus requested by the screen below comes back to defaultFocus within one frame (dialog and sheet). */
    @Test
    fun ac3bFocusRetention() = runComposeUiTest {
        var sheet by mutableStateOf(false)
        val below = FocusRequester()
        screen(DeviceType.Tv) {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.size(48.dp).testTag(BELOW).focusRequester(below).focusable())
                val first = remember { FocusRequester() }
                if (sheet) {
                    TelvySheet("Sheet", first, onDismissRequest = {}, modifier = Modifier.testTag(DIALOG)) {
                        TelvyRadioRow("One", true, onClick = {}, modifier = Modifier.testTag(A).focusRequester(first))
                    }
                } else {
                    TwoButtonDialog(first)
                }
            }
        }
        repeat(2) {
            onNodeWithTag(A).assertIsFocused()
            mainClock.autoAdvance = false
            runOnIdle { below.requestFocus() }
            mainClock.advanceTimeByFrame()
            onNodeWithTag(A).assertIsFocused()
            mainClock.autoAdvance = true
            sheet = true
            waitForIdle()
        }
    }

    /**
     * AC-3b with stacked layers: only the top layer reclaims focus (no livelock: `waitForIdle` returns); the lower
     * layer gets no keys; when the top closes the lower layer's defaultFocus is focused again. Dialog over dialog and
     * dialog over sheet.
     */
    @Test
    fun ac3bStackedLayersOnlyTheTopReclaimsFocus() = runComposeUiTest {
        var sheetBelow by mutableStateOf(false)
        var top by mutableStateOf(false)
        val lowerKeys = mutableListOf<Key>()
        val below = FocusRequester()
        screen(DeviceType.Tv) {
            Box(Modifier.fillMaxSize()) {
                Box(Modifier.size(48.dp).focusRequester(below).focusable())
                val lower = remember { FocusRequester() }
                val record = Modifier.onPreviewKeyEvent {
                    lowerKeys += it.key
                    false
                }
                if (sheetBelow) {
                    TelvySheet("Sheet", lower, onDismissRequest = {}, modifier = record) {
                        TelvyActionRow("Row", {}, Modifier.testTag(LOWER).focusRequester(lower))
                    }
                } else {
                    TelvyDialog("Lower", lower, onDismissRequest = {}, modifier = record) {
                        TelvyButton(onClick = {}, modifier = Modifier.testTag(LOWER).focusRequester(lower)) {
                            TelvyText(LOWER)
                        }
                    }
                }
                if (top) TwoButtonDialog(remember { FocusRequester() })
            }
        }
        repeat(2) {
            onNodeWithTag(LOWER).assertIsFocused()
            top = true
            waitForIdle()
            onNodeWithTag(A).assertIsFocused()
            runOnIdle { below.requestFocus() }
            waitForIdle()
            onNodeWithTag(A).assertIsFocused()
            listOf(Key.DirectionRight, Key.Enter, Key.MediaPlayPause, Key.DirectionLeft).forEach { press(it) }
            onNodeWithTag(A).assertIsFocused()
            assertEquals(emptyList(), lowerKeys, "keys go to the top layer only")
            top = false
            waitForIdle()
            onNodeWithTag(LOWER).assertIsFocused()
            sheetBelow = true
            waitForIdle()
        }
    }

    /** An `alwaysOnTop` layer (the pairing prompt) stays top even when a dialog opens after it; no livelock. */
    @Test
    fun ac3bAlwaysOnTopLayerStaysAboveLaterDialogs() = runComposeUiTest {
        var prompt by mutableStateOf(true)
        var dialog by mutableStateOf(false)
        screen(DeviceType.Tv) {
            Box(Modifier.fillMaxSize()) {
                if (dialog) TwoButtonDialog(remember { FocusRequester() })
                if (prompt) {
                    // The RemotePairingPrompt pattern: registers alwaysOnTop and reclaims focus while it is the top.
                    val stack = LocalModalOpen.current
                    val layer = rememberModalLayer(alwaysOnTop = true)
                    val deny = remember { FocusRequester() }
                    val scope = androidx.compose.runtime.rememberCoroutineScope()
                    Box(
                        Modifier.fillMaxSize().onFocusChanged {
                            if (!it.hasFocus && stack.isTop(layer)) scope.launch { runCatching { deny.requestFocus() } }
                        },
                    ) {
                        Box(Modifier.size(48.dp).testTag(DENY).focusRequester(deny).focusable())
                        androidx.compose.runtime.LaunchedEffect(Unit) { deny.requestFocus() }
                    }
                }
            }
        }
        onNodeWithTag(DENY).assertIsFocused()
        dialog = true
        waitForIdle()
        onNodeWithTag(DENY).assertIsFocused()
        prompt = false
        waitForIdle()
        onNodeWithTag(A).assertIsFocused()
    }

    /** AC-4: paneTitle, heading; a 300-character notice in 360×640 is never clipped and the buttons stay visible. */
    @Test
    fun ac4SemanticsAndLongNotice() = runComposeUiTest {
        screen(DeviceType.Phone, 360.dp, 640.dp) {
            val first = remember { FocusRequester() }
            TelvyDialog(
                title = "Dialog title",
                defaultFocus = first,
                onDismissRequest = {},
                modifier = Modifier.testTag(DIALOG),
                notice = { TelvyNotice(longText, tone = TelvyTone.Warning) },
                body = { TelvyText("Body. ".repeat(60)) },
            ) {
                TelvyDialogActions(
                    dismissLabel = "Cancel",
                    onDismiss = {},
                    dismissModifier = Modifier.testTag(A).focusRequester(first),
                    confirmLabel = "OK",
                    onConfirm = {},
                    confirmModifier = Modifier.testTag(B),
                )
            }
        }
        onNodeWithTag(DIALOG).assert(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Dialog title"))
        textNode("Dialog title").assert(isHeading())
        val notice = textNode(longText)
        assertFalse(notice.textLayout().hasVisualOverflow)
        notice.performScrollTo()
        waitForIdle()
        val window = DpRect(0.dp, 0.dp, 360.dp, 640.dp)
        listOf(A, B).forEach { tag ->
            val b = onNodeWithTag(tag).bounds()
            assertTrue(b.top >= window.top && b.bottom <= window.bottom, "$tag visible: $b")
        }
        val n = notice.bounds()
        assertTrue(n.top >= window.top && n.bottom <= onNodeWithTag(A).bounds().top, "notice fully visible: $n")
    }

    /** AC-5: dismiss before confirm (traversal and Right); a Warning confirm never has Primary colours. */
    @Test
    fun ac5DialogActions() = runComposeUiTest {
        screen(DeviceType.Tv) {
            Column(Modifier.fillMaxSize()) {
                // Outside the dialog's parent, so not under its scrim.
                TelvyButton(onClick = {}, modifier = Modifier.testTag(REFERENCE)) { TelvyText("Reference") }
                val first = remember { FocusRequester() }
                TelvyDialog("Allow?", first, onDismissRequest = {}, modifier = Modifier.weight(1f)) {
                    TelvyDialogActions(
                        dismissLabel = "Deny",
                        onDismiss = {},
                        dismissModifier = Modifier.testTag(A).focusRequester(first),
                        confirmLabel = "Allow",
                        onConfirm = {},
                        confirmModifier = Modifier.testTag(B),
                        confirmTone = TelvyTone.Warning,
                    )
                }
            }
        }
        val order = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Role)).fetchSemanticsNodes()
            .mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }
        assertTrue(order.indexOf(A) in 0 until order.indexOf(B), "traversal $order")
        onNodeWithTag(A).assertIsFocused()
        press(Key.DirectionRight)
        onNodeWithTag(B).assertIsFocused()
        press(Key.DirectionLeft)
        val pixels = Pixels(this)
        fun primaryCount(tag: String) =
            pixels.all(onNodeWithTag(tag).bounds()).count { it.near(Colors.primary, 8f / 255f) }
        assertTrue(primaryCount(REFERENCE) > 0, "the reference Primary button is detectable")
        assertEquals(0, primaryCount(A))
        assertEquals(0, primaryCount(B))
    }

    /** AC-6: sheet placement per device type and width. */
    @Test
    fun ac6SheetPlacement() {
        val compact = AdaptiveInfo.of(DeviceType.Phone, 360.dp, 640.dp)
        assertEquals(TelvySheetPlacement.BottomSheet, compact.sheetPlacement())
        listOf(
            AdaptiveInfo.of(DeviceType.Phone, 700.dp, 400.dp),
            AdaptiveInfo.of(DeviceType.Phone, 1000.dp, 700.dp),
            AdaptiveInfo.of(DeviceType.Desktop, 500.dp, 700.dp),
            AdaptiveInfo.of(DeviceType.Desktop, 1400.dp, 900.dp),
            AdaptiveInfo.of(DeviceType.Tv, 500.dp, 400.dp),
            AdaptiveInfo.of(DeviceType.Tv, 960.dp, 540.dp),
        ).forEach { assertEquals(TelvySheetPlacement.SidePanel, it.sheetPlacement(), "$it") }
    }

    /** AC-7: TelvySheet focus, trap, key blocking and Back; SidePanel inside the TV overscan; scrolls to focus. */
    @Test
    fun ac7Sheet() = runComposeUiTest {
        var dismissed = 0
        val screenKeys = mutableListOf<Key>()
        screen(DeviceType.Tv, 960.dp, 540.dp) {
            Box(Modifier.fillMaxSize()) {
                Box(
                    Modifier.fillMaxSize().onKeyEvent {
                        screenKeys += it.key
                        false
                    },
                ) { Box(Modifier.size(48.dp).focusable()) }
                val first = remember { FocusRequester() }
                TelvySheet("Sheet", first, onDismissRequest = { dismissed++ }, modifier = Modifier.testTag(DIALOG)) {
                    repeat(ROWS) { i ->
                        TelvyActionRow(
                            "Row $i",
                            onClick = {},
                            modifier = Modifier
                                .testTag("row$i")
                                .then(if (i == 0) Modifier.focusRequester(first) else Modifier),
                        )
                    }
                }
            }
        }
        onNodeWithTag("row0").assertIsFocused()
        // screens-restyle §3.1a: flush with the end edge at full height; its content inside the TV overscan.
        val panel = onNodeWithTag(DIALOG).bounds()
        assertEquals(DpRect((960 - 360 - 48).dp, 0.dp, 960.dp, 540.dp), panel)
        val overscan = DpRect(48.dp, 27.dp, (960 - 48).dp, (540 - 27).dp)
        val firstRow = onNodeWithTag("row0").bounds()
        assertTrue(firstRow.right <= overscan.right && firstRow.top >= overscan.top, "$firstRow")
        assertEquals((panel.left + 24.dp).value, firstRow.left.value, 0.5f, "start inset spacing.l")
        listOf(Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp).forEach {
            press(it)
            assertTrue(focusedInside(DIALOG))
        }
        repeat(ROWS - 1) { i ->
            press(Key.DirectionDown)
            val row = onNodeWithTag("row${i + 1}")
            row.assertIsFocused()
            val b = row.bounds()
            assertTrue(b.top >= panel.top && b.bottom <= panel.bottom, "row ${i + 1} visible: $b in $panel")
        }
        listOf(Key.MediaPlayPause, Key.A, Key.Search).forEach { press(it) }
        assertEquals(emptyList(), screenKeys.filter { DirectionKeys.none { d -> d == it } })
        keyDownUp(Key.Back, downs = 3)
        assertEquals(1, dismissed)
    }

    /** AC-8: TelvyNotice never takes focus, actions focusable, polite live region, no overflow, default icons. */
    @Test
    fun ac8Notice() = runComposeUiTest {
        var shown by mutableStateOf(false)
        screen(DeviceType.Tv) {
            Column {
                val button = remember { FocusRequester() }
                TelvyButton(onClick = {}, modifier = Modifier.testTag(A).focusRequester(button)) { TelvyText(A) }
                androidx.compose.runtime.LaunchedEffect(Unit) { button.requestFocus() }
                if (shown) {
                    TelvyNotice(longText, Modifier.fillMaxWidth().testTag(NOTICE), liveRegion = true) {
                        TelvyButton(onClick = {}, modifier = Modifier.testTag(B), style = TelvyButtonStyle.Secondary) {
                            TelvyText(B)
                        }
                    }
                }
                listOf(
                    "warn_default" to (TelvyTone.Warning to null),
                    "warn_explicit" to (TelvyTone.Warning to TelvyIcon.Warning),
                    "warn_info" to (TelvyTone.Warning to TelvyIcon.Info),
                    "info_default" to (TelvyTone.Info to null),
                    "info_explicit" to (TelvyTone.Info to TelvyIcon.Info),
                ).forEach { (tag, spec) ->
                    TelvyNotice("Note", Modifier.size(300.dp, 64.dp).testTag(tag), spec.first, spec.second)
                }
            }
        }
        onNodeWithTag(A).assertIsFocused()
        shown = true
        waitForIdle()
        onNodeWithTag(A).assertIsFocused()
        val polite = SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite)
        onNodeWithTag(NOTICE).assert(polite)
        onNodeWithTag(NOTICE).assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Focused))
        onNodeWithTag(B).assert(isFocusable)
        assertFalse(textNode(longText).textLayout().hasVisualOverflow)
        fun image(tag: String) = onNodeWithTag(tag).captureToImage()
        assertTrue(image("warn_default").samePixelsAs(image("warn_explicit")))
        assertTrue(image("info_default").samePixelsAs(image("info_explicit")))
        assertFalse(image("warn_default").samePixelsAs(image("warn_info")))
    }

    private companion object {
        const val DIALOG = "dialog"
        const val NOTICE = "notice"
        const val A = "a"
        const val B = "b"
        const val AREA = "area"
        const val BELOW = "below"
        const val REFERENCE = "reference"
        const val LOWER = "lower"
        const val DENY = "deny"
        const val ROWS = 20
        val DirectionKeys = listOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight)
    }
}
