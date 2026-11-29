package tv.telvy.data.updater

import io.ktor.client.HttpClient
import okio.Path.Companion.toOkioPath
import org.koin.core.module.Module
import org.koin.dsl.module
import tv.telvy.core.common.AppDirectories
import tv.telvy.core.settings.Settings

/** Desktop: unqualified plain HttpClient (no GoogleAuth), per-OS selection, code-signing check and hand-off. */
public actual val updaterModule: Module = module {
    single<UpdateService> {
        val os = desktopOs()
        DefaultUpdateService(
            httpClientProvider = lazy { get<HttpClient>() },
            settingsProvider = lazy { get<Settings>() },
            installedApp = DesktopInstalledApp(),
            archiveInspector = NoArchiveInspector,
            osSignatureVerifier = osSignatureVerifier(os),
            installer = DesktopInstallerGateway(os),
            selector = DesktopArtifactSelector(os),
            downloadDir = AppDirectories.dataDir.resolve("updates").toOkioPath(),
            clock = get(),
            dispatchers = get(),
            publicKeys = decodePublicKeys(UpdateTrust.PUBLIC_KEYS),
            location = ManifestLocation.Production,
            createDownloadDir = { createPrivateDirectory(it.toNioPath()) },
        )
    }
}

/** Creates [dir] with POSIX `rwx------` where supported. */
internal fun createPrivateDirectory(dir: java.nio.file.Path) {
    val posix = java.nio.file.FileSystems.getDefault().supportedFileAttributeViews().contains("posix")
    if (posix) {
        val perms = java.nio.file.attribute.PosixFilePermissions.fromString("rwx------")
        if (!java.nio.file.Files.exists(dir)) {
            java.nio.file.Files.createDirectories(dir.parent)
            java.nio.file.Files.createDirectory(
                dir,
                java.nio.file.attribute.PosixFilePermissions.asFileAttribute(perms)
            )
        }
        java.nio.file.Files.setPosixFilePermissions(dir, perms)
    } else {
        java.nio.file.Files.createDirectories(dir)
    }
}
