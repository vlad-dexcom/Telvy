package tv.telvy.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import org.koin.mp.KoinPlatform
import tv.telvy.core.navigation.LicensesRoute
import tv.telvy.core.navigation.RemoteLinkCodeRoute
import tv.telvy.core.navigation.SettingsRoute
import tv.telvy.core.navigation.SettingsSectionRoute
import tv.telvy.data.remote.api.RemoteDeviceId
import tv.telvy.feature.remote.RemoteControlSettingsContent
import tv.telvy.feature.remote.RemoteLinkCodeScreen
import tv.telvy.feature.remote.RemoteSettingsActions
import tv.telvy.feature.remote.RemoteSettingsViewModel
import tv.telvy.feature.settings.Confirmation
import tv.telvy.feature.settings.LicenseCatalog
import tv.telvy.feature.settings.LicensesScreen
import tv.telvy.feature.settings.SettingsScreen
import tv.telvy.feature.settings.SettingsSection
import tv.telvy.feature.settings.SettingsSectionScreen
import tv.telvy.feature.settings.SettingsViewModel

/** settings-feature §3.3, AC-44: Settings, one section on compact phones, and the licenses. No deep links. */
internal fun NavGraphBuilder.settingsDestinations(navController: NavController) {
    val onNavigate: (Any) -> Unit = { route ->
        navController.navigate(route) { launchSingleTop = true }
    }
    composable<SettingsRoute> {
        val viewModel = koinViewModel<SettingsViewModel>()
        val requests = LocalSettingsRequests.current
        SettingsScreen(
            viewModel = viewModel,
            onNavigate = onNavigate,
            remoteControlSection = remoteControlSection(viewModel, navController),
            linkedTvsSection = linkedTvsSection(viewModel, navController),
            requestedSection = requests.section,
            onRequestedSectionShown = { requests.section = null },
        )
    }
    composable<SettingsSectionRoute> { entry ->
        val name = entry.toRoute<SettingsSectionRoute>().section
        val section = SettingsSection.entries.firstOrNull { it.name == name }
        val viewModel = koinViewModel<SettingsViewModel>()
        if (section == null) {
            SettingsScreen(viewModel = viewModel, onNavigate = onNavigate)
        } else {
            SettingsSectionScreen(
                section,
                viewModel,
                onNavigate,
                onBack = { navController.popBackStack() },
                linkedTvsSection = linkedTvsSection(viewModel, navController),
            )
        }
    }
    // remote-control §3.8: "Link with TV code"; only reachable from the receivers' Settings section.
    composable<RemoteLinkCodeRoute> {
        val remote = rememberRemoteControl()
        if (remote != null) RemoteLinkCodeScreen(remote, onBack = { navController.popBackStack() })
    }
    composable<LicensesRoute> {
        LicensesScreen(catalog = koinInject<LicenseCatalog>(), onBack = { navController.popBackStack() })
    }
}

/**
 * remote-control §3.11: the "Remote control" section on receivers (null elsewhere, which hides it). While the Backup
 * section (settings import/export) is shown, remote navigation is held (§3.7, [SettingsBackupFlow]).
 */
@Composable
private fun remoteControlSection(
    settings: SettingsViewModel,
    navController: NavController,
): (@Composable () -> Unit)? {
    val koin = KoinPlatform.getKoin()
    val receiver = remember(koin) { koin.getOrNull<RemoteReceiver>() } ?: return null
    val backupFlow = remember(koin) { koin.getOrNull<SettingsBackupFlow>() }
    if (backupFlow != null) {
        val state by settings.state.collectAsState()
        val inBackup = state.selectedSection == SettingsSection.Backup || state.backup.busy != null ||
            state.confirmation is Confirmation.ApplyImport
        LaunchedEffect(inBackup) { backupFlow.active.value = inBackup }
        DisposableEffect(backupFlow) { onDispose { backupFlow.active.value = false } }
    }
    return remember(receiver, settings, navController) {
        {
            val viewModel = koinViewModel<RemoteSettingsViewModel>()
            val state by viewModel.state.collectAsState()
            val actions = remember(viewModel, settings) {
                object : RemoteSettingsActions {
                    override fun setEnabled(enabled: Boolean) = viewModel.setEnabled(enabled)

                    override fun setDiscoveryEnabled(enabled: Boolean) = viewModel.setDiscoveryEnabled(enabled)

                    override fun openLinkCode() {
                        navController.navigate(RemoteLinkCodeRoute) { launchSingleTop = true }
                    }

                    override fun forget(id: RemoteDeviceId) = viewModel.forget(id)

                    override fun resetPairing() = settings.requestResetRemotePairing()
                }
            }
            RemoteControlSettingsContent(state, actions)
        }
    }
}
