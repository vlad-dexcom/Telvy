package tv.telvy

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo
import org.koin.android.ext.koin.androidContext
import org.koin.core.Koin
import org.koin.core.context.startKoin
import org.koin.core.logger.EmptyLogger
import org.koin.core.module.Module
import org.koin.dsl.module
import tv.telvy.app.SenderNotificationIcon
import tv.telvy.app.appModules
import tv.telvy.app.configureLogging
import tv.telvy.app.isRemoteControlReceiver
import tv.telvy.app.remoteModule
import tv.telvy.app.remoteSenderModule
import tv.telvy.core.crash.CrashReporting
import tv.telvy.core.crash.installRedactingUncaughtExceptionHandler

/** remote-sender §3.13: the sender plus the notification's status-bar icon (an :app:android resource). */
private val senderAppModule: Module = module {
    includes(remoteSenderModule)
    single { SenderNotificationIcon(R.drawable.ic_launcher_monochrome) }
}

/** Starts Koin once; no Koin logger (EmptyLogger) to avoid leaking definitions/values into logcat (§3.8). */
public class TelvyApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        startTelvy(this, flavorModule)
    }
}

/**
 * Startup order (crash-reporting §3.3): the redacting uncaught-exception handler first (FirebaseInitProvider has
 * already installed Crashlytics' handler, which it wraps), then logging, Koin, and finally [CrashReporting] so the
 * consent reconciliation starts (off the main thread).
 */
internal fun startTelvy(context: Context, vararg modules: Module): Koin {
    installRedactingUncaughtExceptionHandler()
    configureLogging(isDebug = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
    val koin = startKoin {
        logger(EmptyLogger())
        androidContext(context)
        // remote-control §7 decision 1: Android TV is a receiver; phones and tablets are senders (remote-sender §3.9).
        val remote = if (context.isRemoteControlReceiver()) remoteModule else senderAppModule
        modules(appModules(*modules) + remote)
    }.koin
    koin.get<CrashReporting>()
    return koin
}
