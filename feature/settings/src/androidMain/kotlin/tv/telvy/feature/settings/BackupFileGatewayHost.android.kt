package tv.telvy.feature.settings

import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect

/** Registers the SAF pickers of a [SafBackupFileGateway] on the activity's result registry while shown. */
@Composable
internal actual fun BackupFileGatewayHost(files: BackupFileGateway) {
    val gateway = files as? SafBackupFileGateway ?: return
    val registry = LocalActivityResultRegistryOwner.current?.activityResultRegistry ?: return
    DisposableEffect(gateway, registry) {
        val registration = gateway.register(registry)
        onDispose { registration.close() }
    }
}
