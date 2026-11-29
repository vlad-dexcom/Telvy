package tv.telvy.feature.settings

import androidx.compose.runtime.Composable

/** Desktop pickers are AWT dialogs opened by the gateway itself: nothing to register. */
@Composable
internal actual fun BackupFileGatewayHost(files: BackupFileGateway) = Unit
