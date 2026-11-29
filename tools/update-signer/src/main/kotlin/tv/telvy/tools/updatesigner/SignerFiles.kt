package tv.telvy.tools.updatesigner

import tv.telvy.data.updater.ManifestVerifier
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions

private val OwnerReadWrite: Set<PosixFilePermission> = PosixFilePermissions.fromString("rw-------")
private val OwnerPermissions = setOf(
    PosixFilePermission.OWNER_READ,
    PosixFilePermission.OWNER_WRITE,
    PosixFilePermission.OWNER_EXECUTE,
)

internal fun supportsPosix(path: Path): Boolean = "posix" in path.fileSystem.supportedFileAttributeViews()

/** Refuses a key file that group or others may access (POSIX only). */
internal fun requireOwnerOnly(keyFile: Path) {
    if (!supportsPosix(keyFile)) return
    val permissions = Files.getPosixFilePermissions(keyFile)
    if (permissions.any { it !in OwnerPermissions }) {
        failure(
            "key file $keyFile is accessible by group/others (${PosixFilePermissions.toString(permissions)}); " +
                "run `chmod 600` on it",
        )
    }
}

/** Creates [file] atomically with `rw-------` on POSIX file systems; never overwrites. */
internal fun writeNewPrivateFile(file: Path, bytes: ByteArray) {
    val options = setOf(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
    try {
        val channel = if (supportsPosix(file.toAbsolutePath().parent)) {
            Files.newByteChannel(file, options, PosixFilePermissions.asFileAttribute(OwnerReadWrite))
        } else {
            Files.newByteChannel(file, options)
        }
        channel.use {
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) it.write(buffer)
        }
    } catch (e: FileAlreadyExistsException) {
        failure("refusing to overwrite $file", e)
    }
}

internal fun readManifest(file: Path): ByteArray = readSmallFile(file, ManifestVerifier.MAX_MANIFEST_BYTES.toLong())

internal fun readSmallFile(file: Path, maxBytes: Long): ByteArray {
    if (!Files.isRegularFile(file)) failure("file not found: $file")
    if (Files.size(file) > maxBytes) failure("$file is larger than $maxBytes bytes")
    return Files.readAllBytes(file)
}

/** Release notes: UTF-8, CRLF normalized to LF, trailing whitespace removed (deterministic manifest). */
internal fun readNotes(file: Path): String = try {
    Files.readString(file).replace("\r\n", "\n").trimEnd()
} catch (e: IOException) {
    failure("cannot read release notes $file (must be UTF-8)", e)
}
