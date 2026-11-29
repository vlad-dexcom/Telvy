package tv.telvy.data.updater

import android.content.Context

/** The running app as seen by the package manager (updater spec §3.2). */
internal class AndroidInstalledApp(private val context: Context) : InstalledApp {
    private val packageInfo by lazy { context.packageManager.signedPackageInfo(context.packageName) }

    override val version: AppVersion?
        get() = packageInfo.versionName?.let(AppVersion::parse)

    override val versionCode: Long
        get() = packageInfo.longVersionCode

    override val packageName: String
        get() = context.packageName

    override fun signingCertSha256(): Set<String> = packageInfo.signerSha256OrNull().orEmpty()
}
