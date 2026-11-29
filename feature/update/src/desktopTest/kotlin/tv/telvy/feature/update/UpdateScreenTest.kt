package tv.telvy.feature.update

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.data.updater.OsSignatureStatus
import tv.telvy.data.updater.UpdateError
import tv.telvy.data.updater.UpdateState
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class UpdateScreenTest {
    private var previousLocale: Locale = Locale.getDefault()

    @BeforeTest
    fun english() {
        previousLocale = Locale.getDefault()
        Locale.setDefault(Locale.ENGLISH)
    }

    @AfterTest
    fun restore() {
        Locale.setDefault(previousLocale)
    }

    /** AC-32: on TV the primary action of each state has initial focus. */
    @Test
    fun ac32InitialFocusOnPrimaryAction() {
        val cases = listOf(
            UpdateState.Idle to UpdateTags.CHECK,
            UpdateState.Available(sampleRelease) to UpdateTags.DOWNLOAD,
            UpdateState.Downloading(sampleRelease, 1) to UpdateTags.CANCEL,
            UpdateState.ReadyToInstall(sampleRelease, OsSignatureStatus.NotApplicable) to UpdateTags.INSTALL,
            UpdateState.NeedsInstallPermission to UpdateTags.OPEN_SETTINGS,
            UpdateState.NotConfigured to UpdateTags.CLOSE,
        )
        cases.forEach { (state, tag) ->
            runComposeUiTest {
                val viewModel = UpdateViewModel(FakeUpdateService(state))
                setContent { Device(DeviceType.Tv, 1920, 1080) { UpdateScreen(viewModel, {}) } }
                waitForIdle()
                onNodeWithTag(tag).assertIsFocused()
            }
        }
    }

    /** AC-32: Failed shows the error message and focuses Retry, which runs a manual check. */
    @Test
    fun ac32FailedFocusesRetryWhichChecksAgain() = runComposeUiTest {
        val service = FakeUpdateService(UpdateState.Failed(UpdateError.HashMismatch))
        setContent { Device(DeviceType.Tv, 1920, 1080) { UpdateScreen(UpdateViewModel(service), {}) } }
        onNodeWithText("The update could not be verified and was discarded.").assertExists()
        waitForIdle()
        onNodeWithText("Retry").assertIsFocused()
        press(Key.Enter)
        waitUntil { service.checks == listOf(true) }
    }

    /** AC-32: release notes render literally (no markup) and expose no link or click semantics. */
    @Test
    fun ac32ReleaseNotesArePlainText() = runComposeUiTest {
        val notes = "Fixed <b>x</b>, see https://evil.example for details."
        val service = FakeUpdateService(UpdateState.Available(sampleRelease.copy(notes = notes)))
        setContent { Device(DeviceType.Tv, 1920, 1080) { UpdateScreen(UpdateViewModel(service), {}) } }
        onNodeWithText(notes).assertExists()
        val text = onNodeWithTag(UpdateTags.NOTES_TEXT).fetchSemanticsNode().config[SemanticsProperties.Text]
        assertEquals(listOf(notes), text.map { it.text })
        assertTrue(text.all { it.getLinkAnnotations(0, it.length).isEmpty() })
        val clickable = SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)
        val inNotes = hasTestTag(UpdateTags.NOTES).or(hasAnyAncestor(hasTestTag(UpdateTags.NOTES)))
        assertEquals(0, onAllNodes(inNotes.and(clickable), useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(
            null,
            onNodeWithTag(UpdateTags.NOTES).fetchSemanticsNode().config.getOrNull(SemanticsActions.OnClick),
        )
    }

    /** AC-32: D-pad Down moves from the primary action into long notes, then scrolls them. */
    @Test
    fun ac32DpadDownScrollsLongNotes() = runComposeUiTest {
        val notes = (1..200).joinToString("\n") { "Line $it" }
        val service = FakeUpdateService(UpdateState.Available(sampleRelease.copy(notes = notes)))
        setContent { Device(DeviceType.Tv, 1920, 1080) { UpdateScreen(UpdateViewModel(service), {}) } }
        waitForIdle()
        onNodeWithTag(UpdateTags.DOWNLOAD).assertIsFocused()
        press(Key.DirectionDown)
        onNodeWithTag(UpdateTags.NOTES).assertIsFocused()
        val before = onNodeWithTag(UpdateTags.NOTES_TEXT).getUnclippedBoundsInRoot().top
        press(Key.DirectionDown)
        press(Key.DirectionDown)
        onNodeWithTag(UpdateTags.NOTES).assertIsFocused()
        val after = onNodeWithTag(UpdateTags.NOTES_TEXT).getUnclippedBoundsInRoot().top
        assertTrue(after < before, "notes scrolled: $before → $after")
    }

    /** UpToDate shows the installed version; NotConfigured explains that updates are unavailable. */
    @Test
    fun upToDateAndNotConfiguredMessages() = runComposeUiTest {
        val service = FakeUpdateService(UpdateState.UpToDate(sampleRelease.version))
        var closed = 0
        setContent { Device(DeviceType.Desktop, 1280, 800) { UpdateScreen(UpdateViewModel(service), { closed++ }) } }
        onNodeWithText("Telvy is up to date (version 1.4.0).").assertExists()
        service.state.value = UpdateState.NotConfigured
        onNodeWithText("Updates are not available in this build.").assertExists()
        onNodeWithTag(UpdateTags.CLOSE).performClick()
        assertEquals(1, closed)
    }

    /** Desktop ReadyToInstall with NotAvailable notes the unchecked OS signature and that Telvy will close. */
    @Test
    fun readyToInstallNotesOnDesktop() = runComposeUiTest {
        val service = FakeUpdateService(UpdateState.ReadyToInstall(sampleRelease, OsSignatureStatus.NotAvailable))
        setContent { Device(DeviceType.Desktop, 1280, 800) { UpdateScreen(UpdateViewModel(service), {}) } }
        onNodeWithText("could not be checked on this system", substring = true).assertExists()
        onNodeWithText("Telvy will close to install the update.").assertExists()
        onNodeWithTag(UpdateTags.INSTALL).performClick()
        waitUntil { service.installs == 1 }
    }

    /** Download progress and Cancel; a missing permission screen falls back to text instructions. */
    @Test
    fun downloadingAndPermissionInstructions() = runComposeUiTest {
        val service = FakeUpdateService(UpdateState.Downloading(sampleRelease, sampleRelease.sizeBytes / 4))
        service.permissionSettingsAvailable = false
        setContent { Device(DeviceType.Phone, 400, 800) { UpdateScreen(UpdateViewModel(service), {}) } }
        onNodeWithText("Downloading… 25%").assertExists()
        onNodeWithTag(UpdateTags.CANCEL).performClick()
        assertEquals(1, service.cancels)
        service.state.value = UpdateState.NeedsInstallPermission
        waitForIdle()
        assertEquals(0, count(UpdateTags.INSTRUCTIONS))
        onNodeWithTag(UpdateTags.OPEN_SETTINGS).performClick()
        onNodeWithTag(UpdateTags.INSTRUCTIONS).assertExists()
    }
}
