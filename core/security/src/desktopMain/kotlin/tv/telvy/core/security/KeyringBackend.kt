package tv.telvy.core.security

import com.github.javakeyring.Keyring
import com.github.javakeyring.PasswordAccessException

/** Minimal keyring API; a test seam so desktop tests run without an OS keyring. */
internal interface KeyringBackend {
    /** Returns null when no entry exists; throws on any backend failure. */
    fun get(service: String, account: String): String?

    fun set(service: String, account: String, value: String)

    /** No-op when no entry exists; throws on any backend failure. */
    fun delete(service: String, account: String)
}

/** java-keyring adapter: macOS Keychain, Windows Credential Manager, Linux Secret Service / KWallet. */
internal class JavaKeyringBackend(private val keyring: Keyring) : KeyringBackend {
    override fun get(service: String, account: String): String? = try {
        keyring.getPassword(service, account)
    } catch (e: PasswordAccessException) {
        if (isNotFound(e)) null else throw e
    }

    override fun set(service: String, account: String, value: String) {
        keyring.setPassword(service, account, value)
    }

    override fun delete(service: String, account: String) {
        try {
            keyring.deletePassword(service, account)
        } catch (e: PasswordAccessException) {
            if (!isNotFound(e)) throw e
        }
    }
}

/**
 * java-keyring 1.0.4 reports a missing entry only through the exception message; these are the exact messages of its
 * macOS/Secret Service ("No stored credentials match"), KWallet ("Password is not in wallet") and Windows
 * (ERROR_NOT_FOUND = 1168) backends. Anything else is a real backend failure.
 */
internal fun isNotFound(e: PasswordAccessException): Boolean {
    val message = e.message.orEmpty()
    return NOT_FOUND_MESSAGES.any { it in message } || WINDOWS_NOT_FOUND.containsMatchIn(message)
}

private val NOT_FOUND_MESSAGES = listOf("No stored credentials match", "Password is not in wallet")
private val WINDOWS_NOT_FOUND = Regex("""Error code 1168\b""")
