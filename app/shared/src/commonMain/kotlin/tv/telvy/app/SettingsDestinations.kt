package tv.telvy.app

import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable
import androidx.navigation.toRoute
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import tv.telvy.core.navigation.LicensesRoute
import tv.telvy.core.navigation.SettingsRoute
import tv.telvy.core.navigation.SettingsSectionRoute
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
        SettingsScreen(viewModel = koinViewModel<SettingsViewModel>(), onNavigate = onNavigate)
    }
    composable<SettingsSectionRoute> { entry ->
        val name = entry.toRoute<SettingsSectionRoute>().section
        val section = SettingsSection.entries.firstOrNull { it.name == name }
        val viewModel = koinViewModel<SettingsViewModel>()
        if (section == null) {
            SettingsScreen(viewModel = viewModel, onNavigate = onNavigate)
        } else {
            SettingsSectionScreen(section, viewModel, onNavigate, onBack = { navController.popBackStack() })
        }
    }
    composable<LicensesRoute> {
        LicensesScreen(catalog = koinInject<LicenseCatalog>(), onBack = { navController.popBackStack() })
    }
}
