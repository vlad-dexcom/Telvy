package tv.telvy.data.updater

import android.content.Context
import io.ktor.client.HttpClient
import okio.Path.Companion.toOkioPath
import org.koin.core.module.Module
import org.koin.dsl.module
import tv.telvy.core.settings.Settings
import java.io.File

public actual val updaterModule: Module = module {
    single<UpdateService> {
        // Registered by koin-android's androidContext() in the app (same lookup as androidContext()).
        val context = get<Context>()
        DefaultUpdateService(
            // Unqualified plain client: no Google auth on update requests (app-shells auth wiring rules). Lazy, so
            // composing the app does not create it (app-shells AC-11).
            httpClientProvider = lazy { get<HttpClient>() },
            settingsProvider = lazy { get<Settings>() },
            installedApp = AndroidInstalledApp(context),
            archiveInspector = AndroidArchiveInspector(context),
            osSignatureVerifier = NotApplicableOsSignatureVerifier,
            installer = AndroidPackageInstallerGateway(context),
            selector = AndroidArtifactSelector,
            // Private and excluded from backups (updater spec §3.2).
            downloadDir = File(context.noBackupFilesDir, "updates").toOkioPath(),
            clock = get(),
            dispatchers = get(),
            publicKeys = decodePublicKeys(UpdateTrust.PUBLIC_KEYS),
            location = ManifestLocation.Production,
        )
    }
}

/** Android has no OS code-signing check beyond the mandatory APK certificate comparison (V6). */
internal object NotApplicableOsSignatureVerifier : OsSignatureVerifier {
    override suspend fun verify(file: okio.Path, artifact: UpdateManifest.Artifact): OsSignatureResult =
        OsSignatureResult.NotApplicable
}
