package tv.telvy.data.updater

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.Path

/** macOS: `codesign` with the expected Team ID requirement, then Gatekeeper `spctl`; both must exit 0. */
internal class MacOsSignatureVerifier(
    private val teamId: String?,
    private val runner: CommandRunner = ProcessCommandRunner,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : OsSignatureVerifier {
    override suspend fun verify(file: Path, artifact: UpdateManifest.Artifact): OsSignatureResult {
        val team = teamId ?: return OsSignatureResult.NotAvailable
        val path = file.absoluteString()
        return withContext(io) {
            val ok = runner.run(codesignArgv(team, path)).exitCode == 0 && runner.run(spctlArgv(path)).exitCode == 0
            if (ok) OsSignatureResult.Verified else OsSignatureResult.Invalid
        }
    }

    internal companion object {
        fun codesignArgv(teamId: String, path: String): List<String> = listOf(
            "/usr/bin/codesign",
            "--verify",
            "--strict",
            "-R=anchor apple generic and certificate leaf[subject.OU] = \"$teamId\"",
            path,
        )

        fun spctlArgv(path: String): List<String> =
            listOf("/usr/bin/spctl", "--assess", "--type", "open", "--context", "context:primary-signature", path)
    }
}

/**
 * Windows: Authenticode via a constant PowerShell script. The file path reaches the script only through the
 * environment variable [FileVariable] — it is never interpolated into the command (AC-25).
 */
internal class WindowsSignatureVerifier(
    private val expectedCertSha256: String?,
    private val runner: CommandRunner = ProcessCommandRunner,
    private val systemRoot: String = System.getenv("SystemRoot") ?: DefaultSystemRoot,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : OsSignatureVerifier {
    override suspend fun verify(file: Path, artifact: UpdateManifest.Artifact): OsSignatureResult {
        val expected = expectedCertSha256 ?: return OsSignatureResult.NotAvailable
        val result = withContext(io) {
            runner.run(argv(systemRoot), mapOf(FileVariable to file.absoluteString()))
        }
        val lines = result.stdout.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val valid = result.exitCode == 0 && lines.size == 2 && lines[0] == "Valid" &&
            lines[1].equals(expected, ignoreCase = true)
        return if (valid) OsSignatureResult.Verified else OsSignatureResult.Invalid
    }

    internal companion object {
        const val FileVariable = "TELVY_UPDATE_FILE"
        const val DefaultSystemRoot = "C:\\Windows"

        val Script: String = listOf(
            "\$ErrorActionPreference = 'Stop'",
            "\$s = Get-AuthenticodeSignature -LiteralPath \$env:$FileVariable",
            "Write-Output \$s.Status.ToString()",
            "if (\$s.SignerCertificate -ne \$null) { " +
                "Write-Output ([System.BitConverter]::ToString(" +
                "\$s.SignerCertificate.GetCertHash('SHA256')).Replace('-', '')) }",
        ).joinToString("; ")

        fun argv(systemRoot: String): List<String> = listOf(
            "$systemRoot\\System32\\WindowsPowerShell\\v1.0\\powershell.exe",
            "-NoProfile",
            "-NonInteractive",
            "-Command",
            Script,
        )
    }
}

/** Linux or unsigned builds: OS code signing is not available (manifest signature + hash still apply). */
internal object UnavailableOsSignatureVerifier : OsSignatureVerifier {
    override suspend fun verify(file: Path, artifact: UpdateManifest.Artifact): OsSignatureResult =
        OsSignatureResult.NotAvailable
}

/** Desktop never selects an APK; any inspection fails closed. */
internal object NoArchiveInspector : ArchiveInspector {
    override fun inspect(file: Path): ArchiveInspector.ArchiveInfo? = null
}

internal fun osSignatureVerifier(os: DesktopOs): OsSignatureVerifier = when (os) {
    DesktopOs.MacOs -> MacOsSignatureVerifier(DesktopSigningIdentity.MACOS_TEAM_ID)
    DesktopOs.Windows -> WindowsSignatureVerifier(DesktopSigningIdentity.WINDOWS_SIGNER_CERT_SHA256)
    DesktopOs.Linux, DesktopOs.Other -> UnavailableOsSignatureVerifier
}
