package tv.telvy

import android.app.Application
import android.content.pm.ApplicationInfo
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin
import org.koin.core.logger.EmptyLogger
import tv.telvy.app.appModules
import tv.telvy.app.configureLogging

/** Starts Koin once; no Koin logger (EmptyLogger) to avoid leaking definitions/values into logcat (§3.8). */
public class TelvyApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        configureLogging(isDebug = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        startKoin {
            logger(EmptyLogger())
            androidContext(this@TelvyApplication)
            modules(appModules(flavorModule))
        }
    }
}
