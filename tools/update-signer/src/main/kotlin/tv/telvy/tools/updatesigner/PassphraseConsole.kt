package tv.telvy.tools.updatesigner

/** The only source of passphrases: never argv or environment variables (updater spec §3.4). */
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
