package tv.telvy.core.ui.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.ui.press
import tv.telvy.core.ui.screen
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** video-card-menu AC-6: `ItemMenu` busy entries, `keepsMenuOpen` and the in-menu notice (§3.1). */
@OptIn(ExperimentalTestApi::class)
class ItemMenuEntriesTest {
    @Test
    fun ac6BusyEntryKeepsFocusIgnoresPressesAndReportsLoading() = runComposeUiTest {
        var clicks = 0
        var open by mutableStateOf(true)
        screen(DeviceType.Tv) {
            Box(Modifier.fillMaxSize()) {
                if (open) {
                    ItemMenu(
                        title = "Video",
                        actions = listOf(ItemMenuAction("Opening channel…", busy = true) { clicks++ }),
                        onDismissRequest = { open = false },
                    )
                }
            }
        }
        val entry = onNode(hasText("Opening channel…") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Focused))
        entry.assertIsFocused()
        entry.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Loading"))
        onNodeWithTag(ItemMenuTags.BUSY, useUnmergedTree = true).assertIsDisplayed()
        press(Key.Enter)
        press(Key.DirectionCenter)
        entry.performClick()
        waitForIdle()
        assertEquals(0, clicks)
        assertTrue(open, "a busy entry does not close the menu")
        entry.assertIsFocused()
    }

    @Test
    fun ac6KeepsMenuOpenRunsWithoutClosingAndDefaultCloses() = runComposeUiTest {
        var kept = 0
        var closing = 0
        var dismissed = 0
        var open by mutableStateOf(true)
        screen(DeviceType.Tv) {
            Box(Modifier.fillMaxSize()) {
                if (open) {
                    ItemMenu(
                        title = "Video",
                        actions = listOf(
                            ItemMenuAction("Keep", keepsMenuOpen = true) { kept++ },
                            ItemMenuAction("Close") { closing++ },
                        ),
                        onDismissRequest = {
                            dismissed++
                            open = false
                        },
                    )
                }
            }
        }
        onNodeWithText("Keep").performClick()
        waitForIdle()
        assertEquals(1, kept)
        assertEquals(0, dismissed)
        onNodeWithText("Close").performClick()
        waitForIdle()
        assertEquals(1, closing)
        assertEquals(1, dismissed)
    }

    @Test
    fun ac6NoticeIsLiveRegionAndDoesNotMoveFocus() = runComposeUiTest {
        var notice by mutableStateOf<String?>(null)
        screen(DeviceType.Tv) {
            Box(Modifier.fillMaxSize()) {
                ItemMenu(
                    title = "Video",
                    actions = listOf(ItemMenuAction("Go to channel", keepsMenuOpen = true) {}),
                    onDismissRequest = {},
                    notice = notice,
                )
            }
        }
        val entry = onNode(hasText("Go to channel") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Focused))
        entry.assertIsFocused()
        notice = "Couldn't open the channel."
        waitForIdle()
        onNodeWithTag(ItemMenuTags.NOTICE)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        entry.assertIsFocused()
    }
}
