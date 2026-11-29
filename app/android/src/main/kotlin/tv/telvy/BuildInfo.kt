package tv.telvy

import android.content.Context
import android.content.pm.ApplicationInfo
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.Module
import org.koin.dsl.module
import tv.telvy.app.AppInfo
import tv.telvy.app.Distribution

/** Facts about the installed package that flavor modules turn into [AppInfo]. */
internal data class BuildInfo(val versionName: String, val isDebug: Boolean) {
    companion object {
        fun from(context: Context): BuildInfo = BuildInfo(
            versionName = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty(),
            isDebug = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0,
        )
    }
}

/** [AppInfo] for [distribution]; version and debuggable flag come from the PackageManager. */
internal fun appInfoModule(distribution: Distribution): Module = module {
    single { BuildInfo.from(androidContext()) }
    single { get<BuildInfo>().let { AppInfo(it.versionName, distribution, it.isDebug) } }
}
