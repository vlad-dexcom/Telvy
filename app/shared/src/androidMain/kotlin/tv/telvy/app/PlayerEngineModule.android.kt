package tv.telvy.app

import android.content.pm.PackageManager
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.Module
import org.koin.dsl.module
import tv.telvy.feature.player.PlayerEngine

/** Media3 engine (features-public §3.10, AC-42) with the MainActivity-scoped holder (§7 decision 18). */
internal actual fun playerEngineModule(): Module = module {
    single { PlayerActivityHolder() }
    single<PlayerEngine> {
        val context = androidContext()
        Media3PlayerEngine(
            context = context,
            holder = get(),
            isTv = context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK),
            verboseLogging = get<AppInfo>().isDebug,
        )
    }
}
