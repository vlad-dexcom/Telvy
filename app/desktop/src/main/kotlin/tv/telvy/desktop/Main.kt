package tv.telvy.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowState
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.stringResource
import org.koin.core.context.GlobalContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.core.logger.EmptyLogger
import org.koin.core.module.Module
import org.koin.dsl.binds
import org.koin.dsl.module
import tv.telvy.app.AppInfo
import tv.telvy.app.ContentLocale
import tv.telvy.app.DesktopFullscreenControl
import tv.telvy.app.Distribution
import tv.telvy.app.PlayerEngineLoader
import tv.telvy.app.TelvyApp
import tv.telvy.app.appModules
import tv.telvy.app.configureLogging
import tv.telvy.app.desktopPlayerEngineLoaderModule
import tv.telvy.app.remoteModule
import tv.telvy.core.common.AppDirectories
import tv.telvy.core.crash.CrashReporter
import tv.telvy.core.crash.CrashReporting
import tv.telvy.core.crash.DesktopCrashReporting
import tv.telvy.core.crash.LocalCrashLogs
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.app_name
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.settings.Settings
import tv.telvy.data.updater.UpdateService
import tv.telvy.data.updater.UpdateState
import tv.telvy.data.updater.updaterModule
import tv.telvy.desktop.crash.createDesktopCrash
import tv.telvy.desktop.crash.installHandlers
import tv.telvy.feature.settings.CrashLogActions
import java.awt.Dimension
import java.util.Locale

/** Release-level logging unless `-Dtelvy.debug=true` is passed; the packaged app never sets it. */
internal fun isDebug(): Boolean = System.getProperty("telvy.debug") == "true"

/**
 * packaging §3.1/AC-5: the packaged app (jpackage sets `jpackage.app-version`) reports the version from the
 * `telvy-version.properties` build resource — on macOS `jpackage.app-version` is the CFBundle version `1.0.<code>`,
 * not the app version. Run from Gradle (no `jpackage.app-version`) it is `dev`, so the updater stays NotConfigured.
 */
internal fun appVersion(
    jpackageVersion: String? = System.getProperty("jpackage.app-version"),
    resource: () -> java.io.InputStream? = { MainResources::class.java.getResourceAsStream("/$VersionResource") },
): String {
    if (jpackageVersion == null) return "dev"
    val properties = java.util.Properties()
    resource()?.use { properties.load(it) }
    return properties.getProperty("telvy.version")?.takeIf { it.isNotBlank() } ?: "dev"
}

private object MainResources

private const val VersionResource = "telvy-version.properties"

/**
 * Desktop app identity: [Distribution.Desktop], the self-updater ([updaterModule], updater spec §6) and
 * [crashReporting] (created before Koin) as CrashReporting/CrashReporter (crash-reporting §3.4), and the background
 * player engine loader ([desktopPlayerEngineLoaderModule], features-public §3.10).
 */
internal fun desktopAppModule(
    crashReporting: DesktopCrashReporting,
    contentLocale: () -> ContentLocale = { systemContentLocale() },
): Module = module {
    includes(updaterModule, desktopPlayerEngineLoaderModule)
    single { AppInfo(versionName = appVersion(), distribution = Distribution.Desktop, isDebug = isDebug()) }
    single { crashReporting } binds arrayOf(CrashReporting::class, CrashReporter::class)
    // settings-feature AC-18: "Open folder" / "Clear" of the local crash logs.
    single<CrashLogActions> { DesktopCrashLogActions(crashReporting.localLogs) }
    // settings-feature §3.7: resolved lazily (first YouTube request), after main() applied the app language.
    single { contentLocale() }
}

private fun systemContentLocale(): ContentLocale =
    Locale.getDefault().let { ContentLocale.of("", it.language, it.country) }

/** [CrashLogActions] over [DesktopCrashReporting.localLogs] (crash-reporting §3.1). */
internal class DesktopCrashLogActions(private val logs: LocalCrashLogs) : CrashLogActions {
    override suspend fun count(): Int = logs.list().size

    override suspend fun openFolder(): Boolean = logs.openFolder()

    override suspend fun clear() {
        logs.clear()
    }
}

/**
 * settings-feature §3.7, AC-22: applies the stored app language before the first composition. With a [uiLanguage]
 * ("en"/"ru") the default locale becomes that language in the original [system] country; "" keeps the system locale.
 * Returns the content locale for YouTube: the effective language and the original system country.
 */
internal fun applyStartupLocale(uiLanguage: String, system: Locale = Locale.getDefault()): ContentLocale {
    val language = uiLanguage.takeIf { it in SupportedUiLanguages }.orEmpty()
    if (language.isNotEmpty()) {
        val region = system.country.takeIf { it.length == 2 && it.all(Char::isLetter) }.orEmpty()
        Locale.setDefault(Locale.Builder().setLanguage(language).setRegion(region).build())
    }
    return ContentLocale.of(language, system.language, system.country)
}

private val SupportedUiLanguages = setOf("en", "ru")

/** Window title: the localized `app_name`. */
@Composable
internal fun windowTitle(): String = stringResource(Res.string.app_name)

/** Everything inside the Telvy window. */
@Composable
internal fun TelvyWindowContent() {
    TelvyApp(deviceType = DeviceType.Desktop)
}

/**
 * Suspends until the updater handed the verified installer to the OS (state Installing on Desktop, updater spec
 * §3.2); the app then quits so the installer can replace it.
 */
@Suppress("RedundantSuspendModifier") // Flow.first suspends; detekt cannot resolve it in this module.
internal suspend fun awaitInstallerHandOff(service: UpdateService): UpdateState =
    service.state.first { it == UpdateState.Installing }

/**
 * Crash handlers first (crash-reporting §3.4: DesktopCrashReporting from AppDirectories.logDir, created outside
 * Koin; its settings are bound once Koin is up); configureLogging(isDebug);
 * startKoin { modules(appModules(desktopAppModule)) }; application {
 * Window(title = app_name, icon = AppIcon, state = rememberWindowState(size = 1280×800 dp),
 * onCloseRequest = ::exitApplication)
 * { window.minimumSize = 640×480; TelvyApp() } }; stopKoin() after application() returns.
 */
public fun main() {
    val crash = createDesktopCrash(AppDirectories.logDir, appVersion())
    crash.installHandlers()
    configureLogging(isDebug())
    var contentLocale: ContentLocale? = null
    val koin = startKoin {
        logger(EmptyLogger())
        // remote-control §7 decision 1: Desktop is a receiver.
        modules(appModules(desktopAppModule(crash.reporting) { checkNotNull(contentLocale) }, remoteModule))
    }.koin
    crash.settings.bind(koin.get<Settings>())
    val uiLanguage = runBlocking { koin.get<Settings>().get(AppSettings.UiLanguage) }
    contentLocale = applyStartupLocale(uiLanguage)
    // Warm the player engine (libmpv) up off the UI thread (features-public §3.10).
    koin.get<PlayerEngineLoader>().start()
    AppIcon.installDockIcon()
    try {
        application {
            val updates = remember { GlobalContext.get().get<UpdateService>() }
            LaunchedEffect(updates) {
                awaitInstallerHandOff(updates)
                exitApplication()
            }
            val windowState = rememberWindowState(width = 1280.dp, height = 800.dp)
            PlayerFullscreen(windowState)
            Window(
                onCloseRequest = ::exitApplication,
                state = windowState,
                title = windowTitle(),
                icon = AppIcon.painter,
            ) {
                window.minimumSize = Dimension(MinWidth, MinHeight)
                TelvyWindowContent()
            }
        }
    } finally {
        stopKoin()
    }
}

/** The player's fullscreen button and `F` (features-public §7 decision 12) drive the window placement and back. */
@Composable
private fun PlayerFullscreen(windowState: WindowState) {
    val control = remember { GlobalContext.get().get<DesktopFullscreenControl>() }
    val fullscreen by control.isFullscreen.collectAsState()
    LaunchedEffect(fullscreen) {
        windowState.placement = if (fullscreen) WindowPlacement.Fullscreen else WindowPlacement.Floating
    }
    LaunchedEffect(windowState) {
        snapshotFlow { windowState.placement }.collect { control.setFullscreen(it == WindowPlacement.Fullscreen) }
    }
}

private const val MinWidth = 640
private const val MinHeight = 480
