package tv.telvy.feature.settings

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.crash.CrashReportingCapability
import tv.telvy.core.designsystem.adaptive.DeviceType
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
