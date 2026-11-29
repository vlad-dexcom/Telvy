package tv.telvy.core.settings

/**
 * Key of a non-secret setting. Constructors throw [IllegalArgumentException] for names that look secret: names
 * containing `token`, `secret`, `password`, `cookie` or `credential`, or with an `auth`/`oauth` word segment
 * (case-insensitive; segments split on non-alphanumerics, camelCase and letter/digit boundaries), so `authState`
 * and `oauth2_state` are rejected but `show_author` is allowed. Secrets belong in `SecureStorage`.
 */
public sealed class SettingKey<T>(public val name: String, public val default: T) {
    init {
        require(name.isNotBlank()) { "Setting name must not be blank" }
        require(!looksSecret(name)) { "Setting '$name' looks like a secret; store secrets in SecureStorage" }
    }

    public class BooleanKey(name: String, default: Boolean) : SettingKey<Boolean>(name, default)

    public class IntKey(name: String, default: Int) : SettingKey<Int>(name, default)

    public class FloatKey(name: String, default: Float) : SettingKey<Float>(name, default)

    public class StringKey(name: String, default: String) : SettingKey<String>(name, default)

    override fun toString(): String = "SettingKey($name)"
}

private val SECRET_SUBSTRINGS = listOf("token", "secret", "password", "cookie", "credential")
private val SECRET_SEGMENTS = setOf("auth", "oauth")

// camelCase (`authState`), acronyms (`OAuthCode`) and letter/digit boundaries (`oauth2`, `Auth2`).
private val WORD_BOUNDARY = Regex(
    "(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])|(?<=[A-Za-z])(?=[0-9])|(?<=[0-9])(?=[A-Za-z])",
)

private val SEPARATORS = Regex("[^A-Za-z0-9]+")

internal fun looksSecret(name: String): Boolean {
    val lower = name.lowercase()
    if (SECRET_SUBSTRINGS.any { it in lower }) return true
    return name.split(SEPARATORS)
        .flatMap { it.split(WORD_BOUNDARY) }
        .any { it.lowercase() in SECRET_SEGMENTS }
}
