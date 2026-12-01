package tv.telvy.core.ui.component

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.input.InputMode
import tv.telvy.core.designsystem.input.LocalInputMode
import tv.telvy.core.ui.bounds
import tv.telvy.core.ui.isFocusable
import tv.telvy.core.ui.press
import tv.telvy.core.ui.samePixelsAs
import tv.telvy.core.ui.screen
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** screens-restyle AC-9…AC-15: §3.2 rows, switch, radio, disclosure and §3.3 tabs. */
@OptIn(ExperimentalTestApi::class)
@Suppress("TooManyFunctions") // One test per AC plus small matchers.
class RowsAndTabsTest {
    private val previous = Locale.getDefault()

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restore() = Locale.setDefault(previous)

    private fun role(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)

    private fun state(value: String) = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, value)

    private fun selected(value: Boolean) = SemanticsMatcher.expectValue(SemanticsProperties.Selected, value)

    private fun ComposeUiTest.focusedCount(): Int =
        onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Focused, true), useUnmergedTree = true)
            .fetchSemanticsNodes().size

    /** Greyscale (luma) copy of [image]: colour removed, so only shape/position differences remain. */
    private fun luma(image: ImageBitmap): List<Int> {
        val map = image.toPixelMap()
        return (0 until map.height).flatMap { y ->
            (0 until map.width).map { x ->
                val c = map[x, y]
                ((0.299f * c.red + 0.587f * c.green + 0.114f * c.blue) * 255).toInt() / 8
            }
        }
    }

    /** AC-9: Role.Switch, On/Off, Enter/Center/click toggle, one focus target, greyscale-distinct thumb. */
    @Test
    fun ac9ToggleRow() = runComposeUiTest {
        var checked by mutableStateOf(false)
        screen(DeviceType.Tv) {
            Column {
                val first = remember { FocusRequester() }
                TelvyToggleRow(
                    "Toggle",
                    checked = checked,
                    onCheckedChange = { checked = it },
                    modifier = Modifier.testTag(ROW).focusRequester(first),
                )
                androidx.compose.runtime.LaunchedEffect(Unit) { first.requestFocus() }
                TelvySwitch(false, Modifier.testTag(OFF))
                TelvySwitch(true, Modifier.testTag(ON))
            }
        }
        onNodeWithTag(ROW).assert(role(Role.Switch)).assert(state("Off")).assertIsFocused()
        press(Key.Enter)
        assertTrue(checked)
        onNodeWithTag(ROW).assert(state("On"))
        press(Key.DirectionCenter)
        assertFalse(checked)
        onNodeWithTag(ROW).performClick()
        waitForIdle()
        assertTrue(checked)
        assertEquals(1, onAllNodes(isFocusable).fetchSemanticsNodes().size, "the switch is not a focus target")
        assertTrue(luma(onNodeWithTag(OFF).captureToImage()) != luma(onNodeWithTag(ON).captureToImage()))
    }

    /** AC-10: radio, choice and action row semantics. */
    @Test
    fun ac10RowSemantics() = runComposeUiTest {
        screen(DeviceType.Desktop) {
            Column {
                TelvyRadioRow("Radio", selected = true, onClick = {}, modifier = Modifier.testTag("radio"))
                TelvyRadioRow("Radio 2", selected = false, onClick = {}, modifier = Modifier.testTag("radio2"))
                TelvyChoiceRow("Choice", value = "Auto", onClick = {}, modifier = Modifier.testTag("choice"))
                TelvyActionRow("Action", onClick = {}, modifier = Modifier.testTag("action"))
            }
        }
        onNodeWithTag("radio").assert(role(Role.RadioButton)).assert(selected(true))
        onNodeWithTag("radio2").assert(role(Role.RadioButton)).assert(selected(false))
        onNodeWithTag("choice").assert(role(Role.Button)).assert(state("Auto"))
        onNodeWithTag("action").assert(role(Role.Button))
    }

    /** AC-11: radio row and tab: default / focused / selected / focused+selected differ (Remote); Touch hides focus. */
    @Test
    fun ac11SelectedIsNotFocused() = runComposeUiTest {
        var mode by mutableStateOf(InputMode.Remote)
        val requesters = List(4) { FocusRequester() }
        screen(DeviceType.Tv, 1000.dp, 800.dp) {
            CompositionLocalProvider(LocalInputMode provides mode) {
                Column(verticalArrangement = Arrangement.spacedBy(40.dp)) {
                    listOf(false, true).forEachIndexed { i, sel ->
                        Box(Modifier.width(400.dp)) {
                            TelvyRadioRow(
                                "Option",
                                selected = sel,
                                onClick = {},
                                modifier = Modifier.testTag("radio$i").focusRequester(requesters[i]),
                            )
                        }
                    }
                    listOf(false, true).forEachIndexed { i, sel ->
                        TelvyTabs(
                            tabs = listOf("Tab"),
                            selected = if (sel) "Tab" else null,
                            onSelect = {},
                            label = { it },
                            modifier = Modifier.testTag("tabs$i"),
                            tabModifier = { Modifier.focusRequester(requesters[2 + i]) },
                        )
                    }
                }
            }
        }
        fun shots(tag0: String, tag1: String, r0: Int, r1: Int): List<ImageBitmap> {
            val defaultShot = onNodeWithTag(tag0).captureToImage()
            val selectedShot = onNodeWithTag(tag1).captureToImage()
            runOnIdle { requesters[r0].requestFocus() }
            waitForIdle()
            val focusedShot = onNodeWithTag(tag0).captureToImage()
            runOnIdle { requesters[r1].requestFocus() }
            waitForIdle()
            val bothShot = onNodeWithTag(tag1).captureToImage()
            return listOf(defaultShot, focusedShot, selectedShot, bothShot)
        }
        listOf(shots("radio0", "radio1", 0, 1), shots("tabs0", "tabs1", 2, 3)).forEach { images ->
            for (i in images.indices) for (j in i + 1 until images.size) {
                assertFalse(images[i].samePixelsAs(images[j]), "renders $i and $j differ")
            }
        }
        mode = InputMode.Touch
        waitForIdle()
        runOnIdle { requesters[0].requestFocus() }
        waitForIdle()
        val touchFocused = onNodeWithTag("radio0").captureToImage()
        runOnIdle { requesters[1].requestFocus() }
        waitForIdle()
        assertTrue(touchFocused.samePixelsAs(onNodeWithTag("radio0").captureToImage()), "Touch: no focus visual")
    }

    /** AC-12: disabled rows are not focusable (TV), not clickable and expose disabled(). */
    @Test
    fun ac12DisabledRows() = runComposeUiTest {
        var clicks = 0
        screen(DeviceType.Tv) {
            Column {
                TelvyToggleRow("T", true, { clicks++ }, Modifier.testTag("t"), enabled = false)
                TelvyRadioRow("R", false, { clicks++ }, Modifier.testTag("r"), enabled = false)
                TelvyChoiceRow("C", "v", { clicks++ }, Modifier.testTag("c"), enabled = false)
                TelvyActionRow("A", { clicks++ }, Modifier.testTag("a"), enabled = false)
                TelvyDisclosureRow("D", true, { clicks++ }, Modifier.testTag("d"), enabled = false) {}
            }
        }
        listOf("t", "r", "c", "a", "d").forEach { tag ->
            onNodeWithTag(tag).assertIsNotEnabled().assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Focused))
            onNodeWithTag(tag).performClick()
        }
        waitForIdle()
        assertEquals(0, clicks)
    }

    /** AC-13: disclosure state, Enter toggles, content composed only while expanded, collapse refocuses the row. */
    @Test
    fun ac13Disclosure() = runComposeUiTest {
        var expanded by mutableStateOf(false)
        val child = FocusRequester()
        screen(DeviceType.Tv) {
            val row = remember { FocusRequester() }
            TelvyDisclosureRow(
                "Group",
                expanded = expanded,
                onExpandedChange = { expanded = it },
                modifier = Modifier.testTag(ROW).focusRequester(row),
            ) {
                TelvyActionRow("Child", onClick = {}, modifier = Modifier.testTag(CHILD).focusRequester(child))
            }
            androidx.compose.runtime.LaunchedEffect(Unit) { row.requestFocus() }
        }
        onNodeWithTag(ROW).assert(role(Role.Button)).assert(state("Collapsed")).assertIsFocused()
        assertEquals(0, onAllNodesWithTag(CHILD).fetchSemanticsNodes().size)
        press(Key.Enter)
        onNodeWithTag(ROW).assert(state("Expanded"))
        assertEquals(1, onAllNodesWithTag(CHILD).fetchSemanticsNodes().size)
        press(Key.DirectionDown)
        onNodeWithTag(CHILD).assertIsFocused()
        expanded = false
        waitForIdle()
        assertEquals(0, onAllNodesWithTag(CHILD).fetchSemanticsNodes().size)
        onNodeWithTag(ROW).assertIsFocused()
    }

    /** AC-14: tabs: Role.Tab + selected; Left/Right move focus only; Enter selects; start focus; restore; trailing. */
    @Test
    fun ac14Tabs() = runComposeUiTest {
        val selections = mutableListOf<String>()
        var selected by mutableStateOf("B")
        val tabs = listOf("A", "B", "C")
        screen(DeviceType.Tv) {
            Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
                TelvyTabs(
                    tabs = tabs,
                    selected = selected,
                    onSelect = {
                        selections += it
                        selected = it
                    },
                    label = { it },
                    tabModifier = { Modifier.testTag("tab$it") },
                    focusSelectedOnStart = true,
                ) {
                    Box(Modifier.size(48.dp).testTag(TRAILING).focusable())
                }
                Box(Modifier.size(48.dp).testTag(BELOW).focusable())
            }
        }
        onNodeWithTag("tabA").assert(role(Role.Tab)).assert(selected(false))
        onNodeWithTag("tabB").assert(selected(true)).assertIsFocused()
        press(Key.DirectionRight)
        onNodeWithTag("tabC").assertIsFocused()
        press(Key.DirectionLeft)
        press(Key.DirectionLeft)
        onNodeWithTag("tabA").assertIsFocused()
        assertEquals(emptyList(), selections, "focus never selects")
        press(Key.Enter)
        assertEquals(listOf("A"), selections)
        press(Key.DirectionDown)
        onNodeWithTag(BELOW).assertIsFocused()
        press(Key.DirectionUp)
        onNodeWithTag("tabA").assertIsFocused()
        press(Key.DirectionRight)
        press(Key.DirectionRight)
        press(Key.DirectionRight)
        onNodeWithTag(TRAILING).assertIsFocused()
        assertEquals(listOf("A"), selections)
        assertEquals(1, focusedCount())
    }

    /** AC-15: focus visuals never change layout: sibling bounds equal with and without focus on a neighbour. */
    @Test
    fun ac15FocusDoesNotChangeLayout() = runComposeUiTest {
        val requesters = List(3) { FocusRequester() }
        screen(DeviceType.Tv) {
            Column {
                TelvyActionRow("One", {}, Modifier.testTag("r0").focusRequester(requesters[0]))
                TelvyToggleRow("Two", true, {}, Modifier.testTag("r1"))
                TelvyChoiceRow("Three", "v", {}, Modifier.testTag("r2"))
                Row {
                    TelvyTabs(
                        tabs = listOf("A", "B"),
                        selected = "A",
                        onSelect = {},
                        label = { it },
                        tabModifier = { Modifier.testTag("t$it").focusRequester(requesters[if (it == "A") 1 else 2]) },
                    )
                }
            }
        }
        val tags = listOf("r0", "r1", "r2", "tA", "tB")
        val before = tags.map { onNodeWithTag(it).bounds() }
        requesters.forEach { r ->
            runOnIdle { r.requestFocus() }
            waitForIdle()
            assertEquals(before, tags.map { onNodeWithTag(it).bounds() })
        }
    }

    private companion object {
        const val ROW = "row"
        const val CHILD = "child"
        const val ON = "on"
        const val OFF = "off"
        const val TRAILING = "trailing"
        const val BELOW = "below"
    }
}
