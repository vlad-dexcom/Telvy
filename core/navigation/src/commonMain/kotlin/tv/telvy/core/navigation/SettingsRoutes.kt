package tv.telvy.core.navigation

import kotlinx.serialization.Serializable

/**
 * One settings section on compact phones, pushed from [SettingsRoute] (settings-feature §3.3). [section] is a
 * `SettingsSection` name; an invalid value shows the section list. No deep link.
 */
@Serializable
public data class SettingsSectionRoute(val section: String)

/** Open-source licenses, pushed from Settings › About (settings-feature §3.8). No deep link. */
@Serializable
public data object LicensesRoute
