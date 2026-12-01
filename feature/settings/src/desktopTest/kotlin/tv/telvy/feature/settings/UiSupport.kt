@file:OptIn(ExperimentalTestApi::class)

package tv.telvy.feature.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.crash.CrashReportingCapability
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.data.thirdparty.testing.FakeSponsorBlockCategories

/** Runs view-model work synchronously (the fakes never really suspend), so the UI test sees it at once. */
@Suppress("InjectDispatcher")
object UnconfinedDispatchers : DispatcherProvider {
    override val main: CoroutineDispatcher = Dispatchers.Unconfined
    override val io: CoroutineDispatcher = Dispatchers.Unconfined
    override val default: CoroutineDispatcher = Dispatchers.Unconfined
}

@Suppress("LongParameterList") // One fake per view-model dependency.
class UiFixture(
    val settings: FakeSettings = FakeSettings(),
    val auth: FakeAuthRepository = FakeAuthRepository(),
    val categories: FakeSponsorBlockCategories = FakeSponsorBlockCategories(),
    val crash: FakeCrashReporting = FakeCrashReporting(CrashReportingCapability.RemoteOptIn),
    val crashLogs: FakeCrashLogs? = null,
    val environment: SettingsEnvironment = testEnvironment,
    val files: FakeFileGateway = FakeFileGateway(),
    val language: FakeLanguageApplier = FakeLanguageApplier(),
    val remotePairing: RemotePairingResetter? = null,
) {
    val navigated = mutableListOf<Any>()
    val viewModel: SettingsViewModel by lazy {
        SettingsViewModel(
            settings, auth, categories, crash, crashLogs, environment, FakeSearchHistory(), language,
            SettingsBackup(RecordingBackupCrypto()), files, UnconfinedDispatchers, remotePairing,
        )
    }
}

enum class TestDevice(val type: DeviceType, val width: Int, val height: Int) {
    Tv(DeviceType.Tv, 960, 540),
    PhoneCompact(DeviceType.Phone, 400, 800),
    PhoneExpanded(DeviceType.Phone, 900, 600),
    Desktop(DeviceType.Desktop, 1000, 700),
}

fun ComposeUiTest.showSettings(
    fixture: UiFixture,
    device: TestDevice,
    content: @Composable () -> Unit = {
        SettingsScreen(fixture.viewModel, onNavigate = { fixture.navigated += it })
    }
) {
    setContent {
        Box(Modifier.requiredSize(device.width.dp, device.height.dp)) {
            TelvyRoot(deviceType = device.type) { content() }
        }
    }
    waitForIdle()
}

fun ComposeUiTest.count(tag: String): Int = onAllNodesWithTag(tag).fetchSemanticsNodes().size

fun ComposeUiTest.press(key: Key) {
    onRoot().performKeyInput { pressKey(key) }
    waitForIdle()
}
