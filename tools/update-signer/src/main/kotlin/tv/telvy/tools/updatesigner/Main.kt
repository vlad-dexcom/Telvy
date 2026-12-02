package tv.telvy.tools.updatesigner

import java.nio.file.Path
import kotlin.system.exitProcess

internal const val Usage: String = """usage:
  update-signer keygen   --out <key-file>
  update-signer pubkey   --key <key-file>
  update-signer manifest --version <x.y.z> --notes-en <file> [--notes-ru <file>]
                         --artifact <platform>:<kind>:<arch>:<path> ...
                         [--apk-package <name> --apk-version-code <n> --apk-cert-sha256 <hex> ...]
                         [--released-at <ISO-8601 UTC>] --out telvy-update.json
  update-signer sign     --key <key-file> --manifest telvy-update.json [--passphrase-stdin]
  update-signer verify   --public-key <base64>|--embedded --manifest <file> --sig <file> [--artifacts <dir>]

Passphrases are read from the terminal only; sign --passphrase-stdin (CI) reads a piped,
non-terminal stdin. See docs/updates.md."""

public fun main(args: Array<String>) {
    val environment = SignerEnvironment(
        console = SystemPassphraseConsole,
        stdout = System.out,
        stderr = System.err,
        workingDir = Path.of("").toAbsolutePath(),
    )
    exitProcess(run(args.toList(), environment))
}

/** Runs one command; returns the process exit code (0 success, 1 failure, 2 usage error). */
internal fun run(args: List<String>, env: SignerEnvironment): Int {
    val commands = Commands(env)
    val command: ((List<String>) -> Unit)? = when (args.firstOrNull()) {
        "keygen" -> commands::keygen
        "pubkey" -> commands::pubkey
        "manifest" -> commands::manifest
        "sign" -> commands::sign
        "verify" -> commands::verify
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
    } catch (e: SignerException) {
        env.stderr.println("error: ${e.message}")
        ExitFailure
    } catch (e: java.io.IOException) {
        env.stderr.println("error: ${e.javaClass.simpleName}: ${e.message}")
        ExitFailure
    }
}

private const val ExitOk = 0
private const val ExitFailure = 1
private const val ExitUsage = 2
