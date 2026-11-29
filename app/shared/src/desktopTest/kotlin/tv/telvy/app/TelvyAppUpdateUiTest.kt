package tv.telvy.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.navigation.NavDestination.Companion.hasRoute
import kotlinx.coroutines.flow.MutableStateFlow
import org.koin.dsl.module
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.navigation.UpdateRoute
import tv.telvy.data.updater.AppVersion
import tv.telvy.data.updater.ReleaseInfo
import tv.telvy.data.updater.UpdateService
import tv.telvy.data.updater.UpdateState
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class TelvyAppUpdateUiTest : TelvyAppUiTest() {
    private val previousLocale = Locale.getDefault()
    private val service = RecordingUpdateService()
    private val release = ReleaseInfo(AppVersion(2, 0, 0), notes = "New things.", sizeBytes = 1_048_576)

    @BeforeTest
    fun english() {
        Locale.setDefault(Locale.ENGLISH)
    }

    @AfterTest
    fun restoreLocale() {
        Locale.setDefault(previousLocale)
    }

    /** AC-34: TelvyApp runs exactly one automatic (not user-initiated) check per start, none on recomposition. */
    @Test
    fun ac34OneAutomaticCheckPerStart() = runComposeUiTest {
        start(module { single<UpdateService> { service } })
        var deviceType by mutableStateOf(DeviceType.Desktop)
        setContent { TelvyApp(deviceType = deviceType) }
        waitUntil { service.checks.isNotEmpty() }
        deviceType = DeviceType.Tv
        waitForIdle()
        deviceType = DeviceType.Phone
        waitForIdle()
        assertEquals(listOf(false), service.checks)
    }

    /** AC-33: the banner shows an auto-check update above the NavHost; "Details" opens UpdateRoute (banner hidden). */
    @Test
    fun ac33BannerDetailsOpensUpdateRoute() = runComposeUiTest {
        start(module { single<UpdateService> { service } })
        app(DeviceType.Desktop, 1280.dp, 800.dp)
        assertEquals(0, onAllNodes(hasText("Details")).fetchSemanticsNodes().size)
        service.state.value = UpdateState.Available(release, fromAutoCheck = true)
        waitForIdle()
        onNodeWithText("Telvy 2.0.0 is available.").assertExists()
        onNodeWithText("Details").performClick()
        waitUntil { runOnIdle { nav.currentDestination?.hasRoute<UpdateRoute>() == true } }
        onNodeWithText("Download and install").assertExists()
        assertEquals(0, onAllNodes(hasText("Telvy 2.0.0 is available.")).fetchSemanticsNodes().size)
        assertTrue(service.checks.all { !it })
    }
}

/** Records checks; the state is driven by the test. */
private class RecordingUpdateService : UpdateService {
    override val state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val checks = mutableListOf<Boolean>()

    override suspend fun check(userInitiated: Boolean) {
        checks += userInitiated
    }

    override suspend fun download() = Unit

    override suspend fun install() = Unit

    override fun cancel() = Unit

    override suspend fun skip(version: AppVersion) = Unit

    override fun openInstallPermissionSettings(): Boolean = false
}
