package tv.telvy.feature.settings

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import tv.telvy.core.security.Argon2Params
import tv.telvy.core.security.Crypto
import tv.telvy.core.security.CryptoException
import tv.telvy.core.settings.SettingKey
import kotlin.io.encoding.Base64

/**
 * The primitives of the backup format (§3.6), a seam so tests can capture the plaintext and count derivations.
 * [open] throws [CryptoException] for a wrong key or tampered data.
 */
public interface BackupCrypto {
    public fun randomBytes(size: Int): ByteArray

    public fun deriveKey(password: CharArray, salt: ByteArray, params: Argon2Params): ByteArray

    public fun seal(key: ByteArray, plaintext: ByteArray, aad: ByteArray): ByteArray

    public fun open(key: ByteArray, data: ByteArray, aad: ByteArray): ByteArray
}

/** [BackupCrypto] over `:core:security` [Crypto]: Argon2id and AES-256-GCM. */
public object DefaultBackupCrypto : BackupCrypto {
    override fun randomBytes(size: Int): ByteArray = Crypto.randomBytes(size)

    override fun deriveKey(password: CharArray, salt: ByteArray, params: Argon2Params): ByteArray =
        Crypto.argon2id(password, salt, params, Crypto.AES_KEY_BYTES)

    override fun seal(key: ByteArray, plaintext: ByteArray, aad: ByteArray): ByteArray =
        Crypto.aesGcmEncrypt(key, plaintext, aad)

    override fun open(key: ByteArray, data: ByteArray, aad: ByteArray): ByteArray =
        Crypto.aesGcmDecrypt(key, data, aad)
}

public sealed interface BackupResult {
    public data class Ok(val values: Map<SettingKey<*>, Any>) : BackupResult

    /** Wrong magic/JSON shape, bad Base64, bad lengths. */
    public data object NotASettingsFile : BackupResult

    /** Format version > 1 or payload schema > 1. */
    public data object NewerFormat : BackupResult

    /** GCM tag failure (one message for both, no oracle). */
    public data object WrongPasswordOrDamaged : BackupResult

    /** Algorithm or params outside Argon2Params.isAllowed. */
    public data object UnsupportedKdf : BackupResult

    /** Unknown key, wrong type, invalid value, duplicate. [reason] never contains a value or key from the file. */
    public data class InvalidContent(val reason: String) : BackupResult

    public data object TooLarge : BackupResult
}

/** Encrypted settings export, format version 1 (§3.6). Pure: never touches Settings or files. */
public class SettingsBackup(private val crypto: BackupCrypto = DefaultBackupCrypto) {
    /**
     * Snapshot of all exportable keys (defaults included), sealed with [password]. [values] maps key names to stored
     * values; missing or invalid values are exported as the key default, other names are ignored. The caller owns and
     * zeroes [password].
     */
    public suspend fun export(values: Map<String, Any>, password: CharArray): ByteArray {
        val settings = SettingsRegistry.exportable().associate { entry ->
            entry.key.name to (entry.effective(values[entry.key.name]) as Any).toJson()
        }
        val plaintext = StrictJson.write(
            JsonValue.Obj(mapOf(SCHEMA to JsonValue.Num("$SCHEMA_VERSION"), SETTINGS to JsonValue.Obj(settings))),
        ).encodeToByteArray()
        val salt = crypto.randomBytes(SALT_BYTES)
        val params = Argon2Params.DEFAULT
        currentCoroutineContext().ensureActive()
        val key = crypto.deriveKey(password, salt, params)
        val sealed = try {
            currentCoroutineContext().ensureActive()
            crypto.seal(key, plaintext, aad(params, Base64.encode(salt)))
        } finally {
            key.fill(0)
            plaintext.fill(0)
        }
        val header = JsonValue.Obj(
            mapOf(
                FORMAT to JsonValue.Str(FORMAT_NAME),
                VERSION to JsonValue.Num("$FORMAT_VERSION"),
                KDF to JsonValue.Obj(
                    mapOf(
                        KDF_NAME to JsonValue.Str(ARGON2ID),
                        KDF_M to JsonValue.Num("${params.memoryKiB}"),
                        KDF_T to JsonValue.Num("${params.iterations}"),
                        KDF_P to JsonValue.Num("${params.parallelism}"),
                        KDF_SALT to JsonValue.Str(Base64.encode(salt)),
                    ),
                ),
                CIPHER to JsonValue.Str(AES_256_GCM),
                DATA to JsonValue.Str(Base64.encode(sealed)),
            ),
        )
        return StrictJson.write(header).encodeToByteArray()
    }

    /** Decrypts and validates; never touches Settings. The caller owns and zeroes [password]. */
    @Suppress("ReturnCount", "SwallowedException") // A CryptoException is the expected wrong-password signal.
    public suspend fun decode(file: ByteArray, password: CharArray): BackupResult {
        if (file.size > MAX_FILE_BYTES) return BackupResult.TooLarge
        val header = when (val parsed = parseHeader(file)) {
            is Header -> parsed
            is BackupResult -> return parsed
            else -> return BackupResult.NotASettingsFile
        }
        currentCoroutineContext().ensureActive()
        val key = crypto.deriveKey(password, header.salt, header.params)
        val plaintext = try {
            currentCoroutineContext().ensureActive()
            crypto.open(key, header.data, aad(header.params, header.saltText))
        } catch (e: CryptoException) {
            return BackupResult.WrongPasswordOrDamaged
        } finally {
            key.fill(0)
        }
        return try {
            parsePayload(plaintext)
        } finally {
            plaintext.fill(0)
        }
    }

    private class Header(val params: Argon2Params, val salt: ByteArray, val saltText: String, val data: ByteArray)

    @Suppress("ReturnCount", "CyclomaticComplexMethod") // One early return per §3.6 rejection rule.
    private fun parseHeader(file: ByteArray): Any {
        val root = parseJson(file) as? JsonValue.Obj ?: return BackupResult.NotASettingsFile
        val fields = root.fields
        if ((fields[FORMAT] as? JsonValue.Str)?.value != FORMAT_NAME) return BackupResult.NotASettingsFile
        val version = (fields[VERSION] as? JsonValue.Num)?.takeIf { it.isInteger }?.text?.toLongOrNull()
            ?: return BackupResult.NotASettingsFile
        if (version > FORMAT_VERSION) return BackupResult.NewerFormat
        if (version != FORMAT_VERSION.toLong() || fields.keys != HeaderFields) return BackupResult.NotASettingsFile
        if ((fields[CIPHER] as? JsonValue.Str)?.value != AES_256_GCM) return BackupResult.NotASettingsFile
        val kdf = fields[KDF] as? JsonValue.Obj ?: return BackupResult.NotASettingsFile
        if (kdf.fields.keys != KdfFields) return BackupResult.NotASettingsFile
        val name = (kdf.fields[KDF_NAME] as? JsonValue.Str)?.value ?: return BackupResult.NotASettingsFile
        val m = kdf.fields[KDF_M].intOrNull() ?: return BackupResult.NotASettingsFile
        val t = kdf.fields[KDF_T].intOrNull() ?: return BackupResult.NotASettingsFile
        val p = kdf.fields[KDF_P].intOrNull() ?: return BackupResult.NotASettingsFile
        val saltText = (kdf.fields[KDF_SALT] as? JsonValue.Str)?.value ?: return BackupResult.NotASettingsFile
        val salt = decodeBase64(saltText)?.takeIf { it.size == SALT_BYTES } ?: return BackupResult.NotASettingsFile
        val dataText = (fields[DATA] as? JsonValue.Str)?.value ?: return BackupResult.NotASettingsFile
        val data = decodeBase64(dataText) ?: return BackupResult.NotASettingsFile
        if (data.size < SEALED_OVERHEAD) return BackupResult.NotASettingsFile
        if (data.size - SEALED_OVERHEAD > MAX_PLAINTEXT_BYTES) return BackupResult.TooLarge
        val params = Argon2Params(m, t, p)
        if (name != ARGON2ID || !Argon2Params.isAllowed(params)) return BackupResult.UnsupportedKdf
        return Header(params, salt, saltText, data)
    }

    @Suppress("ReturnCount", "CyclomaticComplexMethod", "SwallowedException")
    private fun parsePayload(plaintext: ByteArray): BackupResult {
        if (plaintext.size > MAX_PLAINTEXT_BYTES) return BackupResult.TooLarge
        val root = try {
            StrictJson.parse(plaintext.decodeToString(throwOnInvalidSequence = true))
        } catch (e: JsonFormatException) {
            return BackupResult.InvalidContent(e.message ?: "malformed payload")
        } catch (e: CharacterCodingException) {
            return BackupResult.InvalidContent("malformed payload")
        }
        val fields = (root as? JsonValue.Obj)?.fields ?: return BackupResult.InvalidContent("malformed payload")
        val schema = (fields[SCHEMA] as? JsonValue.Num)?.takeIf { it.isInteger }?.text?.toLongOrNull()
            ?: return BackupResult.InvalidContent("missing schema")
        if (schema > SCHEMA_VERSION) return BackupResult.NewerFormat
        if (schema != SCHEMA_VERSION.toLong() || fields.keys != PayloadFields) {
            return BackupResult.InvalidContent("malformed payload")
        }
        val settings = fields[SETTINGS] as? JsonValue.Obj ?: return BackupResult.InvalidContent("malformed payload")
        if (settings.fields.size > MAX_ENTRIES) return BackupResult.InvalidContent("too many entries")
        val values = LinkedHashMap<SettingKey<*>, Any>()
        for ((name, json) in settings.fields) {
            val entry = SettingsRegistry.entryNamed(name)?.takeIf { it.exportable }
                ?: return BackupResult.InvalidContent("unknown key")
            val value = entry.key.fromJson(json) ?: return BackupResult.InvalidContent("wrong type")
            if (!entry.accepts(value)) return BackupResult.InvalidContent("invalid value")
            values[entry.key] = value
        }
        return BackupResult.Ok(values)
    }

    @Suppress("SwallowedException") // Malformed input is a result, not an error.
    private fun parseJson(bytes: ByteArray): JsonValue? = try {
        StrictJson.parse(bytes.decodeToString(throwOnInvalidSequence = true))
    } catch (e: JsonFormatException) {
        null
    } catch (e: CharacterCodingException) {
        null
    }

    @Suppress("SwallowedException")
    private fun decodeBase64(text: String): ByteArray? = try {
        Base64.decode(text)
    } catch (e: IllegalArgumentException) {
        null
    }

    private fun JsonValue?.intOrNull(): Int? =
        (this as? JsonValue.Num)?.takeIf { it.isInteger }?.text?.toIntOrNull()

    private fun aad(params: Argon2Params, salt: String): ByteArray =
        listOf(
            FORMAT_NAME,
            FORMAT_VERSION,
            ARGON2ID,
            params.memoryKiB,
            params.iterations,
            params.parallelism,
            salt,
            AES_256_GCM,
        ).joinToString("|").encodeToByteArray()

    internal companion object {
        const val MAX_FILE_BYTES: Int = 64 * 1024
        const val MAX_PLAINTEXT_BYTES: Int = 32 * 1024
        const val MAX_ENTRIES: Int = 256
        const val MAX_STRING_CHARS: Int = 64
        const val SALT_BYTES: Int = 16
        const val FORMAT_NAME: String = "telvy-settings"
        const val FORMAT_VERSION: Int = 1
        const val SCHEMA_VERSION: Int = 1
        const val ARGON2ID: String = "argon2id"
        const val AES_256_GCM: String = "aes-256-gcm"
        const val FORMAT: String = "format"
        const val VERSION: String = "version"
        const val KDF: String = "kdf"
        const val CIPHER: String = "cipher"
        const val DATA: String = "data"
        const val KDF_NAME: String = "name"
        const val KDF_M: String = "m"
        const val KDF_T: String = "t"
        const val KDF_P: String = "p"
        const val KDF_SALT: String = "salt"
        const val SCHEMA: String = "schema"
        const val SETTINGS: String = "settings"
        val HeaderFields: Set<String> = setOf(FORMAT, VERSION, KDF, CIPHER, DATA)
        val KdfFields: Set<String> = setOf(KDF_NAME, KDF_M, KDF_T, KDF_P, KDF_SALT)
        val PayloadFields: Set<String> = setOf(SCHEMA, SETTINGS)

        /** `Crypto.aesGcmEncrypt` output: version(1) || IV(12) || ciphertext || tag(16). */
        private const val SEALED_OVERHEAD = 1 + 12 + 16
    }
}

private fun Any.toJson(): JsonValue = when (this) {
    is Boolean -> JsonValue.Bool(this)
    is Int -> JsonValue.Num(toString())
    is Float -> JsonValue.Num(toString())
    is String -> JsonValue.Str(this)
    else -> error("Unsupported setting type")
}

private fun SettingKey<*>.fromJson(json: JsonValue): Any? = when (this) {
    is SettingKey.BooleanKey -> (json as? JsonValue.Bool)?.value
    is SettingKey.IntKey -> (json as? JsonValue.Num)?.takeIf { it.isInteger }?.text?.toIntOrNull()
    is SettingKey.FloatKey -> (json as? JsonValue.Num)?.text?.toFloatOrNull()?.takeIf { it.isFinite() }
    is SettingKey.StringKey ->
        (json as? JsonValue.Str)?.value?.takeIf { it.length <= SettingsBackup.MAX_STRING_CHARS }
}
