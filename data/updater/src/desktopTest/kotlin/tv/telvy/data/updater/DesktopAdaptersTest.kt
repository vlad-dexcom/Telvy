package tv.telvy.data.updater

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.test.runTest
import okio.Path
import okio.Path.Companion.toOkioPath
import org.koin.core.qualifier.named
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.settings.Settings
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Clock

private class FakeRunner(
    private val exit: (List<String>) -> Int = {
        0
    },
    private val stdout: String = ""
) : CommandRunner {
    val runs = mutableListOf<Pair<List<String>, Map<String, String>>>()
    val started = mutableListOf<List<String>>()
    var startResult = true

    override fun run(argv: List<String>, environment: Map<String, String>): CommandResult {
        runs += argv to environment
        return CommandResult(exit(argv), stdout, "")
    }

    override fun start(argv: List<String>): Boolean {
        started += argv
        return startResult
    }
}

@Suppress("TooManyFunctions") // One test per acceptance criterion.
class DesktopAdaptersTest {
    private val dir = Files.createTempDirectory("desktop-updater")
    private val file: Path = dir.resolve("update-1.3.0.dmg").also { Files.write(it, DmgBody) }.toOkioPath()
    private val path = file.toNioPath().toAbsolutePath().toString()

    @AfterTest
    fun cleanUp() {
        dir.toFile().deleteRecursively()
    }

    /** AC-24: exact codesign/spctl argv; both exit 0 → Verified. */
    @Test
    fun ac24MacOsVerifierRunsCodesignAndSpctl() = runTest {
        val runner = FakeRunner()
        assertEquals(
            OsSignatureResult.Verified,
            MacOsSignatureVerifier("ABCDE12345", runner).verify(file, dmgArtifact())
        )
        assertEquals(
            listOf(
                listOf(
                    "/usr/bin/codesign",
                    "--verify",
                    "--strict",
                    "-R=anchor apple generic and certificate leaf[subject.OU] = \"ABCDE12345\"",
                    path,
                ),
                listOf("/usr/bin/spctl", "--assess", "--type", "open", "--context", "context:primary-signature", path),
            ),
            runner.runs.map { it.first },
        )
    }

    /** AC-24: any non-zero exit → Invalid (→ OsSignatureInvalid, see service tests); null team → NotAvailable. */
    @Test
    fun ac24MacOsVerifierFailures() = runTest {
        listOf("/usr/bin/codesign", "/usr/bin/spctl").forEach { failing ->
            val runner = FakeRunner(exit = { if (it.first() == failing) 3 else 0 })
            assertEquals(
                OsSignatureResult.Invalid,
                MacOsSignatureVerifier("ABCDE12345", runner).verify(file, dmgArtifact())
            )
        }
        val runner = FakeRunner()
        assertEquals(OsSignatureResult.NotAvailable, MacOsSignatureVerifier(null, runner).verify(file, dmgArtifact()))
        assertTrue(runner.runs.isEmpty())
        assertNull(DesktopSigningIdentity.MACOS_TEAM_ID)
        assertNull(DesktopSigningIdentity.WINDOWS_SIGNER_CERT_SHA256)
    }

    /** AC-25: constant script without the path; the path only in TELVY_UPDATE_FILE; status/hash evaluation. */
    @Test
    fun ac25WindowsVerifier() = runTest {
        val hash = "AB".repeat(32)
        val evil = dir.resolve("a'; calc; '.msi").also { Files.write(it, DmgBody) }.toOkioPath()
        val evilPath = evil.toNioPath().toAbsolutePath().toString()
        val runner = FakeRunner(stdout = "Valid\r\n$hash\r\n")
        val verifier = WindowsSignatureVerifier(hash.lowercase(), runner, systemRoot = "C:\\Windows")
        assertEquals(OsSignatureResult.Verified, verifier.verify(evil, dmgArtifact()))
        val (argv, env) = runner.runs.single()
        assertEquals(
            listOf(
                "C:\\Windows\\System32\\WindowsPowerShell\\v1.0\\powershell.exe",
                "-NoProfile",
                "-NonInteractive",
                "-Command",
                WindowsSignatureVerifier.Script,
            ),
            argv,
        )
        assertTrue(argv.none { "calc" in it || dir.toString() in it })
        assertEquals(mapOf("TELVY_UPDATE_FILE" to evilPath), env)
        assertTrue("\$env:TELVY_UPDATE_FILE" in WindowsSignatureVerifier.Script)

        listOf("NotSigned\r\n", "HashMismatch\r\n$hash\r\n", "Valid\r\n${"CD".repeat(32)}\r\n", "Valid\r\n").forEach {
            val result = WindowsSignatureVerifier(
                hash,
                FakeRunner(stdout = it),
                "C:\\Windows"
            ).verify(file, dmgArtifact())
            assertEquals(OsSignatureResult.Invalid, result, it)
        }
        val failedRun = WindowsSignatureVerifier(hash, FakeRunner(exit = { 1 }, stdout = "Valid\n$hash\n"), "C:\\W")
        assertEquals(OsSignatureResult.Invalid, failedRun.verify(file, dmgArtifact()))
        assertEquals(
            OsSignatureResult.NotAvailable,
            WindowsSignatureVerifier(null, FakeRunner()).verify(file, dmgArtifact())
        )
    }

    /** AC-26: after a successful re-hash the installer starts with the per-OS argv; no shell. */
    @Test
    fun ac26HandOffArgv() = runTest {
        val expected = mapOf(
            DesktopOs.Windows to listOf("C:\\Windows\\System32\\msiexec.exe", "/i", path),
            DesktopOs.MacOs to listOf("/usr/bin/open", path),
            DesktopOs.Linux to listOf("/usr/bin/xdg-open", path),
        )
        expected.forEach { (os, argv) ->
            val runner = FakeRunner()
            val result = DesktopInstallerGateway(
                os,
                runner,
                systemRoot = "C:\\Windows"
            ).install(file, sha256Hex(DmgBody), dmgArtifact())
            assertEquals(AppResult.Success(Unit), result)
            assertEquals(listOf(argv), runner.started)
        }
        val unknown = DesktopInstallerGateway(
            DesktopOs.Other,
            FakeRunner()
        ).install(file, sha256Hex(DmgBody), dmgArtifact())
        assertIs<AppError.Unavailable>(assertIs<AppResult.Failure>(unknown).error)
        val failedStart = FakeRunner().apply { startResult = false }
        val notStarted = DesktopInstallerGateway(
            DesktopOs.MacOs,
            failedStart
        ).install(file, sha256Hex(DmgBody), dmgArtifact())
        assertIs<AppError.Unavailable>(assertIs<AppResult.Failure>(notStarted).error)
    }

    /** AC-17 (Desktop): a file modified after verification fails the re-hash; no process is started. */
    @Test
    fun ac17DesktopRehashMismatchStartsNoProcess() = runTest {
        val runner = FakeRunner()
        val expected = sha256Hex(DmgBody)
        Files.write(file.toNioPath(), ByteArray(DmgBody.size))
        val result = DesktopInstallerGateway(DesktopOs.MacOs, runner).install(file, expected, dmgArtifact())
        assertIs<AppError.Security>(assertIs<AppResult.Failure>(result).error)
        assertTrue(runner.started.isEmpty())
    }

    /** AC-26: Linux format detection selects deb / rpm / none from fake dpkg-query / rpm results. */
    @Test
    fun ac26LinuxFormatDetection() {
        val deb = artifact(UpdateManifest.Platform.LINUX, "deb", "x64")
        val rpm = artifact(UpdateManifest.Platform.LINUX, "rpm", "x64")
        val all = listOf(deb, rpm, artifact(UpdateManifest.Platform.LINUX, "deb", "arm64"))
        val launcher = "/opt/telvy/bin/Telvy"
        fun selector(
            dpkg: Int,
            rpmExit: Int,
            runner: FakeRunner = FakeRunner(exit = {
                if (it.first() == DesktopArtifactSelector.DpkgQuery) dpkg else rpmExit
            })
        ) = DesktopArtifactSelector(DesktopOs.Linux, "x64", launcher, runner) to runner

        val (debSelector, debRunner) = selector(0, 0)
        assertEquals(deb, debSelector.select(all))
        assertEquals(listOf(listOf("/usr/bin/dpkg-query", "-S", launcher)), debRunner.runs.map { it.first })
        val (rpmSelector, rpmRunner) = selector(1, 0)
        assertEquals(rpm, rpmSelector.select(all))
        assertEquals(listOf("/usr/bin/rpm", "-qf", launcher), rpmRunner.runs.last().first)
        assertNull(selector(1, 1).first.select(all))
        assertNull(DesktopArtifactSelector(DesktopOs.Linux, "x64", null, FakeRunner()).select(all))
        assertNull(DesktopArtifactSelector(DesktopOs.Linux, "x64", "relative/Telvy", FakeRunner()).select(all))
    }

    @Test
    fun ac26PlatformSelection() {
        val msi = artifact(UpdateManifest.Platform.WINDOWS, "msi", "x64")
        val dmgArm = artifact(UpdateManifest.Platform.MACOS, "dmg", "arm64")
        val dmgX64 = artifact(UpdateManifest.Platform.MACOS, "dmg", "x64")
        val all = listOf(msi, dmgArm, dmgX64)
        assertEquals(msi, DesktopArtifactSelector(DesktopOs.Windows, "x64", null, FakeRunner()).select(all))
        assertEquals(dmgArm, DesktopArtifactSelector(DesktopOs.MacOs, "arm64", null, FakeRunner()).select(all))
        assertNull(DesktopArtifactSelector(DesktopOs.MacOs, "arm64", null, FakeRunner()).select(all + dmgArm))
        assertNull(DesktopArtifactSelector(DesktopOs.Windows, null, null, FakeRunner()).select(all))
        assertEquals("x64", desktopArch("amd64"))
        assertEquals("x64", desktopArch("x86_64"))
        assertEquals("arm64", desktopArch("aarch64"))
        assertNull(desktopArch("x86"))
        assertEquals(DesktopOs.MacOs, desktopOs("Mac OS X"))
        assertEquals(DesktopOs.Windows, desktopOs("Windows 11"))
        assertEquals(DesktopOs.Linux, desktopOs("Linux"))
    }

    /** AC-13: the jpackage version drives the installed version; "dev"/absent → null. */
    @Test
    fun ac13DesktopInstalledVersion() {
        assertEquals(AppVersion(1, 2, 3), DesktopInstalledApp("1.2.3").version)
        assertNull(DesktopInstalledApp("dev").version)
        assertNull(DesktopInstalledApp(null).version)
    }

    /** AC-8: the Koin binding uses the unqualified plain HttpClient (not the GoogleAuth one). */
    @Test
    fun ac8KoinBindingUsesUnqualifiedPlainClient() {
        val plain = HttpClient(MockEngine { respond("") })
        val google = HttpClient(MockEngine { respond("") })
        val koin = koinApplication {
            modules(
                updaterModule,
                module {
                    single { plain }
                    single(named("googleApi")) { google }
                    single<Settings> { InMemorySettings() }
                    single<Clock> { Clock.System }
                    single<DispatcherProvider> { TestDispatchers }
                },
            )
        }.koin
        val service = koin.get<UpdateService>()
        assertIs<DefaultUpdateService>(service)
        assertSame(plain, service.httpClient)
        assertFalse(service.httpClient === google)
        // Gradle runs are "dev" builds (no jpackage version): NotConfigured, and the empty key list does the same.
        assertEquals(UpdateState.NotConfigured, service.state.value)
    }

    private fun artifact(platform: UpdateManifest.Platform, kind: String, arch: String) =
        dmgArtifact().copy(platform = platform, kind = kind, arch = arch, url = artifactUrl("1.3.0", "t-$arch.$kind"))
}

class PrivateDirectoryTest {
    /** Desktop download directory is created with POSIX rwx------ (spec §3.2 Desktop). */
    @Test
    fun downloadDirectoryIsPrivate() {
        val root = Files.createTempDirectory("private-dir")
        try {
            val dir = root.resolve("a/updates")
            createPrivateDirectory(dir)
            if (java.nio.file.FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
                assertEquals(
                    "rwx------",
                    java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(dir))
                )
            }
            assertTrue(Files.isDirectory(dir))
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}
