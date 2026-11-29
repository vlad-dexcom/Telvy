package tv.telvy.data.updater

import okio.Path.Companion.toOkioPath
import java.nio.file.Paths

internal enum class DesktopOs { Windows, MacOs, Linux, Other }

internal fun desktopOs(osName: String = System.getProperty("os.name").orEmpty()): DesktopOs {
    val os = osName.lowercase()
    return when {
        os.startsWith("windows") -> DesktopOs.Windows
        os.startsWith("mac") || os.startsWith("darwin") -> DesktopOs.MacOs
        os.startsWith("linux") -> DesktopOs.Linux
        else -> DesktopOs.Other
    }
}

/** `amd64`/`x86_64` → x64, `aarch64`/`arm64` → arm64, else null. */
internal fun desktopArch(osArch: String = System.getProperty("os.arch").orEmpty()): String? =
    when (osArch.lowercase()) {
        "amd64", "x86_64" -> "x64"
        "aarch64", "arm64" -> "arm64"
        else -> null
    }

/** Version from the jpackage launcher (`jpackage.app-version`); null ("dev" run from Gradle) → NotConfigured. */
internal class DesktopInstalledApp(
    private val versionName: String? = System.getProperty("jpackage.app-version"),
) : InstalledApp {
    override val version: AppVersion? get() = versionName?.let(AppVersion::parse)
    override val versionCode: Long? get() = null
    override val packageName: String? get() = null

    override fun signingCertSha256(): Set<String> = emptySet()
}

/**
 * Platform selection (spec §3.2): OS + arch, kind Windows `msi`, macOS `dmg`, Linux `deb`/`rpm` depending on which
 * package manager owns the running launcher (§7 decision 7). Missing or duplicate entry → null.
 */
internal class DesktopArtifactSelector(
    private val os: DesktopOs = desktopOs(),
    private val arch: String? = desktopArch(),
    private val launcher: String? = System.getProperty("jpackage.app-path"),
    private val runner: CommandRunner = ProcessCommandRunner,
) : ArtifactSelector {
    private val linuxKind: String? by lazy { detectLinuxKind() }

    @Suppress("ReturnCount") // No artifact for an unknown OS, arch or Linux package format.
    override fun select(artifacts: List<UpdateManifest.Artifact>): UpdateManifest.Artifact? {
        val (platform, kind) = when (os) {
            DesktopOs.Windows -> UpdateManifest.Platform.WINDOWS to "msi"
            DesktopOs.MacOs -> UpdateManifest.Platform.MACOS to "dmg"
            DesktopOs.Linux -> UpdateManifest.Platform.LINUX to (linuxKind ?: return null)
            DesktopOs.Other -> return null
        }
        val wantedArch = arch ?: return null
        return artifacts.singleOrNull { it.platform == platform && it.kind == kind && it.arch == wantedArch }
    }

    internal fun detectLinuxKind(): String? {
        val path = launcher?.takeIf { Paths.get(it).isAbsolute } ?: return null
        return when {
            runner.run(listOf(DpkgQuery, "-S", path)).exitCode == 0 -> "deb"
            runner.run(listOf(Rpm, "-qf", path)).exitCode == 0 -> "rpm"
            else -> null
        }
    }

    internal companion object {
        const val DpkgQuery = "/usr/bin/dpkg-query"
        const val Rpm = "/usr/bin/rpm"
    }
}

internal fun okio.Path.absoluteString(): String = toNioPath().toAbsolutePath().toOkioPath().toString()
