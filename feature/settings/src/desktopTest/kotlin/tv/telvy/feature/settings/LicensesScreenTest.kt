package tv.telvy.feature.settings

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class LicensesScreenTest {
    private val previous = Locale.getDefault()

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restore() = Locale.setDefault(previous)

    private val catalog = object : LicenseCatalog {
        override suspend fun entries(): List<LicenseEntry> = listOf(
            LicenseEntry(
                "okio",
                "3.18.2",
                listOf("Apache-2.0"),
                "Apache License text",
                "https://square.github.io/okio/"
            ),
            LicenseEntry("FFmpeg", null, listOf("LGPL-2.1-or-later"), "<b>not html</b>", null),
            LicenseEntry("Telvy", "1.0", listOf("GPL-3.0"), null, "https://github.com/vlad-dexcom/Telvy"),
        )
    }

    /** AC-43: sorted by name; OK opens the plain license text; Back returns to the same entry with focus. */
    @Test
    fun ac43ListTextAndFocusRestore() = runComposeUiTest {
        var closed = 0
        showSettings(UiFixture(), TestDevice.Tv) { LicensesScreen(catalog, onBack = { closed++ }) }
        val names = (0..2).map { i ->
            onNodeWithTag(LicensesTags.entry(i)).fetchSemanticsNode().config[SemanticsProperties.Text].first().text
        }
        assertEquals(listOf("FFmpeg", "okio", "Telvy"), names)
        onNodeWithTag(LicensesTags.entry(0)).assertIsFocused()
        press(Key.DirectionDown)
        onNodeWithTag(LicensesTags.entry(1)).assertIsFocused()
        press(Key.DirectionDown)
        onNodeWithTag(LicensesTags.entry(2)).assertIsFocused()
        press(Key.DirectionUp)
        press(Key.DirectionUp)
        press(Key.DirectionCenter)
        onNodeWithTag(LicensesTags.TEXT).assertIsFocused()
        // Plain text: the markup is shown as typed, never rendered.
        onNodeWithText("<b>not html</b>").assertExists()
        press(Key.Back)
        onNodeWithTag(LicensesTags.entry(0)).assertIsFocused()
        press(Key.DirectionDown)
        press(Key.DirectionCenter)
        onNodeWithText("Apache License text").assertExists()
        onNodeWithText("https://square.github.io/okio/").assertExists()
        press(Key.Escape)
        onNodeWithTag(LicensesTags.entry(1)).assertIsFocused()
        assertEquals(0, closed)
    }
}
