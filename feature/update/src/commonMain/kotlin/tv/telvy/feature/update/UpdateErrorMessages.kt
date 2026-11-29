package tv.telvy.feature.update

import org.jetbrains.compose.resources.StringResource
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.update_error_incomplete
import tv.telvy.core.resources.update_error_install_failed
import tv.telvy.core.resources.update_error_installer_unavailable
import tv.telvy.core.resources.update_error_invalid
import tv.telvy.core.resources.update_error_network
import tv.telvy.core.resources.update_error_no_artifact
import tv.telvy.core.resources.update_error_storage
import tv.telvy.core.resources.update_error_unsupported
import tv.telvy.core.resources.update_error_unverified
import tv.telvy.data.updater.UpdateError

/**
 * The user-facing message of an [UpdateError] (updater spec §3.3). Every verification failure shares one message
 * that does not reveal which check failed.
 */
internal fun UpdateError.message(): StringResource = when (this) {
    UpdateError.SignatureInvalid,
    UpdateError.HashMismatch,
    UpdateError.CertificateMismatch,
    UpdateError.OsSignatureInvalid,
    UpdateError.Downgrade,
    UpdateError.ManifestRollback,
    UpdateError.PackageMismatch,
    UpdateError.UntrustedHost,
    -> Res.string.update_error_unverified
    UpdateError.Network -> Res.string.update_error_network
    UpdateError.ManifestTooLarge, UpdateError.ManifestMalformed -> Res.string.update_error_invalid
    UpdateError.UnsupportedSchema -> Res.string.update_error_unsupported
    UpdateError.NoArtifactForPlatform -> Res.string.update_error_no_artifact
    UpdateError.SizeMismatch -> Res.string.update_error_incomplete
    UpdateError.InsufficientStorage -> Res.string.update_error_storage
    UpdateError.InstallFailed -> Res.string.update_error_install_failed
    UpdateError.InstallerUnavailable -> Res.string.update_error_installer_unavailable
}
