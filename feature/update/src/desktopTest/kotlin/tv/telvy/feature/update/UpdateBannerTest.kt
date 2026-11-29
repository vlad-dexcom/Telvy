package tv.telvy.feature.update

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.data.updater.OsSignatureStatus
import tv.telvy.data.updater.UpdateError
import tv.telvy.data.updater.UpdateState
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class UpdateBannerTest {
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

    /** AC-33: the banner is shown only for Available found by the automatic check. */
    @Test
    fun ac33VisibleOnlyForAutoCheckAvailable() = runComposeUiTest {
        val service = FakeUpdateService()
        setContent { Device(DeviceType.Tv, 1920, 1080) { UpdateBanner(UpdateViewModel(service), {}) } }
        val hidden = listOf(
            UpdateState.NotConfigured,
            UpdateState.Idle,
            UpdateState.Checking,
            UpdateState.UpToDate(sampleRelease.version),
            UpdateState.Available(sampleRelease, fromAutoCheck = false),
            UpdateState.Downloading(sampleRelease, 1),
            UpdateState.Verifying(sampleRelease),
            UpdateState.ReadyToInstall(sampleRelease, OsSignatureStatus.NotApplicable),
            UpdateState.NeedsInstallPermission,
            UpdateState.Installing,
            UpdateState.Failed(UpdateError.Network),
        )
        hidden.forEach { state ->
            service.state.value = state
            waitForIdle()
            assertEquals(0, count(UpdateTags.BANNER), state.toString())
        }
        service.state.value = UpdateState.Available(sampleRelease, fromAutoCheck = true)
        waitForIdle()
        assertEquals(1, count(UpdateTags.BANNER))
        onNodeWithText("Telvy 1.4.0 is available.").assertExists()
    }

    /** AC-33: the banner never takes focus from the screen's own initial focus (TV). */
    @Test
    fun ac33NeverTakesInitialFocus() = runComposeUiTest {
        val service = FakeUpdateService(UpdateState.Available(sampleRelease, fromAutoCheck = true))
        setContent {
            Device(DeviceType.Tv, 1920, 1080) {
                Column {
                    UpdateBanner(UpdateViewModel(service), {})
                    val focus = remember { FocusRequester() }
                    BasicText("content", Modifier.testTag("content").initialFocus(focus).focusable())
                }
            }
        }
        waitForIdle()
        onNodeWithTag("content").assertIsFocused()
        onNodeWithTag(UpdateTags.BANNER_DETAILS).assertIsNotFocused()
        onNodeWithTag(UpdateTags.BANNER_LATER).assertIsNotFocused()
    }

    /** AC-33: on its own (nothing else focusable) the banner still requests no focus. */
    @Test
    fun ac33BannerAloneRequestsNoFocus() = runComposeUiTest {
        val service = FakeUpdateService(UpdateState.Available(sampleRelease, fromAutoCheck = true))
        setContent { Device(DeviceType.Tv, 1920, 1080) { UpdateBanner(UpdateViewModel(service), {}) } }
        waitForIdle()
        onNodeWithTag(UpdateTags.BANNER_DETAILS).assertIsNotFocused()
        onNodeWithTag(UpdateTags.BANNER_LATER).assertIsNotFocused()
    }

    /** AC-33: "Later" skips the shown version, "Details" calls onOpen. */
    @Test
    fun ac33LaterSkipsAndDetailsOpens() = runComposeUiTest {
        val service = FakeUpdateService(UpdateState.Available(sampleRelease, fromAutoCheck = true))
        var opened = 0
        setContent { Device(DeviceType.Desktop, 1280, 800) { UpdateBanner(UpdateViewModel(service), { opened++ }) } }
        onNodeWithText("Details").performClick()
        assertEquals(1, opened)
        onNodeWithText("Later").performClick()
        waitUntil { service.skipped.isNotEmpty() }
        assertEquals(listOf(sampleRelease.version), service.skipped)
    }
}
