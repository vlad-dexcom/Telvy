package tv.telvy.tools.updatesigner

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * The only source of passphrases: never argv or environment variables (updater spec §3.4). Production: the terminal
 * ([SystemPassphraseConsole]), or a piped stdin for `sign --passphrase-stdin` only ([StdinPassphrase]).
 */
internal fun interface PassphraseConsole {
    /** Reads a passphrase without echo; the caller zeroes it. Throws [SignerException] if unavailable. */
    fun readPassword(prompt: String): CharArray
}

/** Production console: `System.console().readPassword()`; no interactive console → error. */
internal object SystemPassphraseConsole : PassphraseConsole {
    override fun readPassword(prompt: String): CharArray {
        val console = System.console()
            ?: throw SignerException("no interactive console: the passphrase can only be entered on a terminal")
        return console.readPassword("%s", prompt) ?: throw SignerException("no passphrase entered")
    }
}

/** An expected failure; [message] is printed to stderr and never contains secrets. */
internal class SignerException(message: String, cause: Throwable? = null) : Exception(message, cause)

internal fun failure(message: String, cause: Throwable? = null): Nothing = throw SignerException(message, cause)

/**
 * release-ci §3.3: `sign --passphrase-stdin` reads the passphrase from a **non-terminal** standard input (the CI
 * `sign` job pipes it with the shell builtin `printf`). Reads up to the first `\n` (a trailing `\r` is dropped) or
 * EOF; refuses a terminal stdin and an empty value. Every intermediate buffer is zeroed; the caller zeroes the
 * result. Never reads an environment variable.
 */
internal class StdinPassphrase(
    private val input: InputStream,
    private val isTerminal: () -> Boolean = ::stdinIsTerminal,
) : PassphraseConsole {
    override fun readPassword(prompt: String): CharArray {
        if (isTerminal()) {
            failure("--passphrase-stdin refuses a terminal: pipe the passphrase in (without it, type it at the prompt)")
        }
        val bytes = ByteArray(MaxBytes)
        var length = 0
        try {
            while (true) {
                val next = input.read()
                if (next == -1 || next == '\n'.code) break
                if (length == MaxBytes) failure("the passphrase on stdin is longer than $MaxBytes bytes")
                bytes[length++] = next.toByte()
            }
            if (length > 0 && bytes[length - 1] == '\r'.code.toByte()) length--
            if (length == 0) failure("--passphrase-stdin got an empty passphrase")
            return decode(bytes, length)
        } finally {
            bytes.fill(0)
        }
    }

    private fun decode(bytes: ByteArray, length: Int): CharArray {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val chars = try {
            decoder.decode(ByteBuffer.wrap(bytes, 0, length))
        } catch (e: CharacterCodingException) {
            failure("the passphrase on stdin is not valid UTF-8", e)
        }
        val heap = chars.array()
        try {
            return heap.copyOfRange(chars.arrayOffset() + chars.position(), chars.arrayOffset() + chars.limit())
        } finally {
            heap.fill(0.toChar())
        }
    }

    private companion object {
        const val MaxBytes = 1024
    }
}

/** True when this process's stdin is a terminal (`test -t 0` on the inherited stdin). */
private fun stdinIsTerminal(): Boolean = try {
    ProcessBuilder("/bin/sh", "-c", "test -t 0")
        .redirectInput(ProcessBuilder.Redirect.INHERIT)
        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
        .redirectError(ProcessBuilder.Redirect.DISCARD)
        .start()
        .waitFor() == 0
} catch (e: java.io.IOException) {
    throw SignerException("cannot check whether stdin is a terminal", e)
}
