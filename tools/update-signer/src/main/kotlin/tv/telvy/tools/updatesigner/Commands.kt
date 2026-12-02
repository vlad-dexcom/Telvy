package tv.telvy.tools.updatesigner

import tv.telvy.core.common.AppResult
import tv.telvy.core.security.Crypto
import tv.telvy.data.updater.ManifestVerifier
import tv.telvy.data.updater.UpdateManifest
import tv.telvy.data.updater.UpdateTrust
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.time.Clock
import kotlin.io.encoding.Base64

/** Environment of one invocation; everything a test needs to fake. */
@Suppress("LongParameterList") // One fakeable seam per input/output of the tool.
internal class SignerEnvironment(
    val console: PassphraseConsole,
    val stdout: PrintStream,
    val stderr: PrintStream,
    /** Relative paths in arguments are resolved against this directory. */
    val workingDir: Path,
    val clock: Clock = Clock.systemUTC(),
    /** Keys for `verify --embedded`; the app's [UpdateTrust.PUBLIC_KEYS] in production. */
    val embeddedPublicKeys: List<String> = UpdateTrust.PUBLIC_KEYS,
    /**
     * Passphrase source for `sign --passphrase-stdin` (release-ci §3.3). Production: [StdinPassphrase] on the raw file
     * descriptor, not `System.in`, whose buffer would keep a copy of the passphrase that is never zeroed.
     */
    val stdinPassphrase: PassphraseConsole = StdinPassphrase(java.io.FileInputStream(java.io.FileDescriptor.`in`)),
)

/** The `update-signer` commands (updater spec §3.4). Each throws [SignerException]/[UsageException] on failure. */
internal class Commands(private val env: SignerEnvironment) {
    private val out = env.stdout

    fun keygen(args: List<String>) {
        val options = Options.parse(args, single = setOf("out"))
        val keyFile = path(options.required("out"))
        if (Files.exists(keyFile, LinkOption.NOFOLLOW_LINKS)) failure("refusing to overwrite $keyFile")
        val first = env.console.readPassword("New passphrase: ")
        val second = try {
            env.console.readPassword("Repeat passphrase: ")
        } catch (e: SignerException) {
            first.fill(0.toChar())
            throw e
        }
        val seed = Crypto.randomBytes(KeyFile.SEED_BYTES)
        try {
            if (!first.contentEquals(second)) failure("the passphrases do not match")
            if (first.size < MinPassphraseChars) {
                failure("the passphrase must have at least $MinPassphraseChars characters")
            }
            val publicKey = Ed25519Keys.publicKey(seed)
            writeNewPrivateFile(keyFile, KeyFile.encode(seed, first).encodeToByteArray())
            out.println("Wrote encrypted key file $keyFile (mode 600 where supported)")
            printPublicKey(publicKey)
        } finally {
            seed.fill(0)
            first.fill(0.toChar())
            second.fill(0.toChar())
        }
    }

    fun pubkey(args: List<String>) {
        val options = Options.parse(args, single = setOf("key"))
        val seed = loadSeed(path(options.required("key")))
        try {
            printPublicKey(Ed25519Keys.publicKey(seed))
        } finally {
            seed.fill(0)
        }
    }

    fun manifest(args: List<String>) {
        val options = Options.parse(
            args,
            single = setOf("version", "notes-en", "notes-ru", "apk-package", "apk-version-code", "out", "released-at"),
            repeatable = setOf("artifact", "apk-cert-sha256"),
        )
        val outFile = path(options.required("out"))
        val notes = buildMap {
            put("en", readNotes(path(options.required("notes-en"))))
            options.optional("notes-ru")?.let { put("ru", readNotes(path(it))) }
        }
        val bytes = ManifestBuilder.build(
            version = options.required("version"),
            releasedAt = ManifestBuilder.parseReleasedAt(options.optional("released-at"), env.clock.instant()),
            notes = notes,
            artifacts = options.all("artifact").map { ManifestBuilder.parseArtifact(it, env.workingDir) },
            apk = ManifestBuilder.parseApk(
                options.optional("apk-package"),
                options.optional("apk-version-code"),
                options.all("apk-cert-sha256"),
            ),
        )
        Files.write(outFile, bytes)
        out.println("Wrote $outFile (${bytes.size} bytes); transfer it to the offline machine and run `sign`")
    }

    fun sign(args: List<String>) {
        val options = Options.parse(args, single = setOf("key", "manifest"), flags = setOf("passphrase-stdin"))
        val passphraseSource = if (options.flag("passphrase-stdin")) env.stdinPassphrase else env.console
        val keyFile = path(options.required("key"))
        val manifestFile = path(options.required("manifest"))
        val signatureFile = manifestFile.resolveSibling("${manifestFile.fileName}.sig")
        val manifest = readManifest(manifestFile)
        val seed = loadSeed(keyFile, passphraseSource)
        val publicKey: ByteArray
        val signature: ByteArray
        try {
            publicKey = Ed25519Keys.publicKey(seed)
            signature = signatureFileOf(
                Ed25519Keys.sign(seed, publicKey, UpdateTrust.DOMAIN.encodeToByteArray() + manifest),
            )
        } finally {
            seed.fill(0)
        }
        // Exactly the app's check (signature + V3 validation) before anything is written.
        val result = ManifestVerifier.verify(manifest, signature, listOf(publicKey))
        if (result is AppResult.Failure) {
            failure("the signed manifest does not verify: ${result.error.message}")
        }
        Files.write(signatureFile, signature)
        out.println("Wrote $signatureFile")
        out.println("Public key fingerprint (compare with the embedded key): ${Ed25519Keys.fingerprint(publicKey)}")
    }

    fun verify(args: List<String>) {
        val options = Options.parse(
            args,
            single = setOf("public-key", "manifest", "sig", "artifacts"),
            flags = setOf("embedded"),
        )
        val keys = publicKeys(options.optional("public-key"), options.flag("embedded"))
        val manifest = readManifest(path(options.required("manifest")))
        val signature = readSmallFile(path(options.required("sig")), ManifestVerifier.MAX_SIGNATURE_BYTES.toLong() + 1)
        val parsed = when (val result = ManifestVerifier.verify(manifest, signature, keys)) {
            is AppResult.Failure -> failure("manifest verification failed: ${result.error.message}")
            is AppResult.Success -> result.value
        }
        val signer = keys.first { ManifestVerifier.verify(manifest, signature, listOf(it)) is AppResult.Success }
        out.println("Signature and manifest OK: version ${parsed.version}, key ${Ed25519Keys.fingerprint(signer)}")
        options.optional("artifacts")?.let { verifyArtifacts(parsed.artifacts, path(it)) }
    }

    private fun verifyArtifacts(artifacts: List<UpdateManifest.Artifact>, dir: Path) {
        val failures = artifacts.count { artifact ->
            val name = artifact.url.substringAfterLast('/')
            val file = dir.resolve(name)
            val problem = when {
                !Files.isRegularFile(file) -> "missing"
                Files.size(file) != artifact.size -> "size mismatch"
                sha256Hex(file) != artifact.sha256 -> "SHA-256 mismatch"
                else -> null
            }
            out.println("${problem ?: "OK"}: $name")
            problem != null
        }
        if (failures > 0) failure("$failures artifact(s) do not match the manifest")
    }

    private fun publicKeys(publicKey: String?, embedded: Boolean): List<ByteArray> {
        val texts = when {
            embedded == (publicKey != null) -> usageError("give exactly one of --public-key or --embedded")
            publicKey != null -> listOf(publicKey)
            env.embeddedPublicKeys.isEmpty() -> failure(
                "no embedded public key: UpdateTrust.PUBLIC_KEYS is empty (see docs/updates.md)",
            )
            else -> env.embeddedPublicKeys
        }
        return texts.map { text ->
            runCatching { Base64.decode(text) }.getOrNull()?.takeIf { it.size == KeyFile.SEED_BYTES }
                ?: failure("a public key is not Base64 of 32 bytes")
        }
    }

    private fun printPublicKey(publicKey: ByteArray) {
        out.println("Public key (Base64, for UpdateTrust.PUBLIC_KEYS): ${Base64.encode(publicKey)}")
        out.println("Public key fingerprint (SHA-256): ${Ed25519Keys.fingerprint(publicKey)}")
    }

    /** Decrypts the seed after checking the file's permissions; the caller zeroes the result. */
    private fun loadSeed(keyFile: Path, passphraseSource: PassphraseConsole = env.console): ByteArray {
        if (!Files.isRegularFile(keyFile)) failure("key file not found: $keyFile")
        requireOwnerOnly(keyFile)
        val text = readSmallFile(keyFile, KeyFile.MAX_FILE_BYTES).decodeToString()
        val passphrase = passphraseSource.readPassword("Passphrase: ")
        try {
            return KeyFile.decode(text, passphrase)
        } finally {
            passphrase.fill(0.toChar())
        }
    }

    private fun path(text: String): Path = env.workingDir.resolve(text)

    private companion object {
        const val MinPassphraseChars = 16
    }
}
