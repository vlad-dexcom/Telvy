package tv.telvy.tools.release

import tv.telvy.data.updater.UpdateTrust
import java.io.PrintStream
import java.nio.file.Path
import kotlin.system.exitProcess

internal const val Usage: String = """usage:
  release-tool preflight     --version <x.y.z> [--ci]
  release-tool check-apk     --apk <file> --version <x.y.z> --expected-cert-file <file>
  release-tool check-dmg     --dmg <file> --version <x.y.z>
  release-tool checksums     --dir <dir> --out <dir>/SHA256SUMS
  release-tool checksums     --dir <dir> --verify <dir>/SHA256SUMS
  release-tool verify-public --version <x.y.z> --dist <dir> [--repo <owner>/<name>]

Never reads a private key or a password. See docs/release.md."""

/** Everything one invocation depends on; tests replace the parts they fake. */
internal class ReleaseEnvironment(
    val stdout: PrintStream,
    val stderr: PrintStream,
    /** Relative paths are resolved against this directory (the repository root for `preflight`). */
    val workingDir: Path,
    /** The app's [UpdateTrust.PUBLIC_KEYS] in production. */
    val embeddedPublicKeys: List<String> = UpdateTrust.PUBLIC_KEYS,
    /** Where release assets are downloaded from (tests: a local fake server). */
    val releaseBaseUrl: String = PublicReleaseBaseUrl,
    /** release-ci §3.2: how long `verify-public` keeps retrying the manifest/signature (the latest redirect lags). */
    val publicRetryWindow: java.time.Duration = java.time.Duration.ofMinutes(2),
    val publicRetryInterval: java.time.Duration = java.time.Duration.ofSeconds(10),
)

internal const val PublicReleaseBaseUrl: String = "https://github.com/vlad-dexcom/Telvy"

public fun main(args: Array<String>) {
    val environment = ReleaseEnvironment(System.out, System.err, Path.of("").toAbsolutePath())
    exitProcess(run(args.toList(), environment))
}

/** Runs one command; returns the exit code (0 success, 1 check failed, 2 usage error). */
internal fun run(args: List<String>, env: ReleaseEnvironment): Int {
    val command: ((List<String>) -> Unit)? = when (args.firstOrNull()) {
        "preflight" -> { rest -> Preflight(env).run(rest) }
        "check-apk" -> { rest -> ApkCheck(env).run(rest) }
        "check-dmg" -> { rest -> DmgCheck(env).run(rest) }
        "checksums" -> { rest -> Checksums(env).run(rest) }
        "verify-public" -> { rest -> VerifyPublic(env).run(rest) }
        else -> null
    }
    if (command == null) {
        env.stderr.println(Usage)
        return ExitUsage
    }
    return try {
        command(args.drop(1))
        ExitOk
    } catch (e: UsageException) {
        env.stderr.println("error: ${e.message}")
        env.stderr.println(Usage)
        ExitUsage
    } catch (e: CheckException) {
        env.stderr.println("FAILED: ${e.message}")
        ExitFailure
    } catch (e: java.io.IOException) {
        env.stderr.println("FAILED: ${e.javaClass.simpleName}: ${e.message}")
        ExitFailure
    }
}

private const val ExitOk = 0
private const val ExitFailure = 1
private const val ExitUsage = 2
