package tv.telvy.feature.settings

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.setMain
import tv.telvy.core.crash.CrashReportingCapability
import tv.telvy.core.testing.TestDispatcherProvider
import tv.telvy.data.thirdparty.testing.FakeSponsorBlockCategories

val testEnvironment = SettingsEnvironment(
    versionName = "1.2.3",
    distribution = SettingsDistribution.AndroidFull,
    updatesSupported = true,
    afrSupported = true,
    softwareDecodingConfigurable = true,
)

/** A [SettingsViewModel] over fakes; call [start] inside `runTest`. */
@OptIn(ExperimentalCoroutinesApi::class)
@Suppress("LongParameterList") // One fake per view-model dependency.
class Harness(
    val settings: FakeSettings = FakeSettings(),
    val auth: FakeAuthRepository = FakeAuthRepository(),
    val categories: FakeSponsorBlockCategories = FakeSponsorBlockCategories(),
    val crash: FakeCrashReporting = FakeCrashReporting(CrashReportingCapability.RemoteOptIn),
    val crashLogs: FakeCrashLogs? = null,
    val environment: SettingsEnvironment = testEnvironment,
    val history: FakeSearchHistory = FakeSearchHistory(),
    val language: FakeLanguageApplier = FakeLanguageApplier(),
    val crypto: RecordingBackupCrypto = RecordingBackupCrypto(),
    val files: FakeFileGateway = FakeFileGateway(),
    val remotePairing: RemotePairingResetter? = null,
) {
    lateinit var vm: SettingsViewModel
    val navigation = mutableListOf<Any>()

    fun start(scope: TestScope): Harness {
        val dispatcher = StandardTestDispatcher(scope.testScheduler)
        Dispatchers.setMain(dispatcher)
        vm = SettingsViewModel(
            settings = settings,
            auth = auth,
            sponsorBlockCategories = categories,
            crash = crash,
            crashLogs = crashLogs,
            environment = environment,
            searchHistory = history,
            language = language,
            backup = SettingsBackup(crypto),
            files = files,
            dispatchers = TestDispatcherProvider(dispatcher),
            remotePairing = remotePairing,
        )
        scope.backgroundScope.launch(
            UnconfinedTestDispatcher(scope.testScheduler)
        ) { vm.navigation.collect { navigation += it } }
        scope.advanceUntilIdle()
        return this
    }

    val state: SettingsUiState get() = vm.state.value
}
