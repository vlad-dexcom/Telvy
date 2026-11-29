package tv.telvy.desktop

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import org.jetbrains.compose.resources.stringResource
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.core.logger.EmptyLogger
import org.koin.core.module.Module
import org.koin.dsl.module
import tv.telvy.app.AppInfo
import tv.telvy.app.Distribution
import tv.telvy.app.TelvyApp
import tv.telvy.app.appModules
import tv.telvy.app.configureLogging
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.app_name
import java.awt.Dimension

/** Release-level logging unless `-Dtelvy.debug=true` is passed; the packaged app never sets it. */
internal fun isDebug(): Boolean = System.getProperty("telvy.debug") == "true"

/** Set by jpackage launchers of the packaged app; absent when run from Gradle. */
internal fun appVersion(): String = System.getProperty("jpackage.app-version") ?: "dev"

/** Desktop app identity: [Distribution.Desktop]. */
internal val desktopAppModule: Module = module {
    single { AppInfo(versionName = appVersion(), distribution = Distribution.Desktop, isDebug = isDebug()) }
}

/** Window title: the localized `app_name`. */
@Composable
internal fun windowTitle(): String = stringResource(Res.string.app_name)

/** Everything inside the Telvy window. */
@Composable
internal fun TelvyWindowContent() {
    TelvyApp(deviceType = DeviceType.Desktop)
}

/**
 * configureLogging(isDebug); startKoin { modules(appModules(desktopAppModule)) }; application {
 * Window(title = app_name, state = rememberWindowState(size = 1280×800 dp), onCloseRequest = ::exitApplication)
 * { window.minimumSize = 640×480; TelvyApp() } }; stopKoin() after application() returns.
 */
public fun main() {
    configureLogging(isDebug())
    startKoin {
        logger(EmptyLogger())
        modules(appModules(desktopAppModule))
    }
    try {
        application {
            Window(
                onCloseRequest = ::exitApplication,
                state = rememberWindowState(width = 1280.dp, height = 800.dp),
                title = windowTitle(),
            ) {
                window.minimumSize = Dimension(MinWidth, MinHeight)
                TelvyWindowContent()
            }
        }
    } finally {
        stopKoin()
    }
}

private const val MinWidth = 640
private const val MinHeight = 480
