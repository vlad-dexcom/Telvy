package tv.telvy

import android.content.Context
import android.content.pm.ApplicationInfo
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.Module
import org.koin.dsl.module
import tv.telvy.app.AppInfo
import tv.telvy.app.Distribution
import tv.telvy.app.GeneratedLicenses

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
    // settings-feature §3.8: the variant's generated license metadata (AboutLibraries, res/raw).
    single<GeneratedLicenses> {
        val context = androidContext()
        GeneratedLicenses { context.resources.openRawResource(R.raw.aboutlibraries).use { it.readBytes() } }
    }
    single { get<BuildInfo>().let { AppInfo(it.versionName, distribution, it.isDebug) } }
}
