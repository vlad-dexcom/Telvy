package tv.telvy.feature.settings

import kotlinx.coroutines.test.runTest
import tv.telvy.core.security.Argon2Params
import tv.telvy.core.security.Crypto
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.settings.SettingKey
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class SettingsBackupTest {
    private val password = "correct horse"

    /** Non-default values of every type for every exportable key. */
    private val custom: Map<String, Any> = mapOf(
        "preferred_max_height" to 1080,
        "preferred_codec" to "VP9",
        "playback_speed" to 1.25f,
        "preferred_audio_language" to "ru",
        "subtitle_language" to "pt-BR",
        "software_decoding" to "off",
        "afr_enabled" to true,
        "afr_pause_ms" to 1500,
        "autoplay_next" to false,
        "search_suggestions_enabled" to false,
        "search_history_enabled" to false,
        // voice-search §3.6 / AC-26.
        "tv_global_search_enabled" to false,
        "sponsorblock_enabled" to false,
        "sponsorblock_send_views" to true,
        "return_dislike_enabled" to true,
        "dearrow_enabled" to true,
        "dearrow_thumbnails_enabled" to true,
        "botguard_enabled" to false,
        "record_watch_history" to false,
        "ui_language" to "ru",
        "update_auto_check" to false,
    )

    /** AC-3: the registry is exactly the §3.6 table; validators accept defaults and reject an out-of-range value. */
    @Test
    fun ac3RegistryMatchesSpecTable() {
        assertEquals(custom.keys, SettingsRegistry.exportable().map { it.key.name }.toSet())
        assertEquals(21, SettingsRegistry.exportable().size)
        assertEquals(
            // remote-control §3.11 / AC-55: both remote-control keys are edited but never exported or imported.
            setOf(
                "crash_reporting_enabled",
                "local_crash_logs_enabled",
                "remote_control_enabled",
                "remote_discovery_enabled",
            ),
            SettingsRegistry.entries.filterNot { it.exportable }.map { it.key.name }.toSet(),
        )
        val names = SettingsRegistry.entries.map { it.key.name }
        listOf("update_last_check", "update_highest_seen_version", "update_skipped_version").forEach {
            assertFalse(it in names, it)
        }
        val invalid: Map<String, Any> = mapOf(
            "preferred_max_height" to 1000,
            "preferred_codec" to "XYZ",
            "playback_speed" to 9f,
            "preferred_audio_language" to "not a tag",
            "subtitle_language" to "x",
            "software_decoding" to "maybe",
            "afr_pause_ms" to 5500,
            "ui_language" to "de",
        )
        SettingsRegistry.entries.forEach { entry ->
            assertTrue(entry.accepts(entry.key.default as Any), "default of ${entry.key.name}")
            invalid[entry.key.name]?.let { assertFalse(entry.accepts(it), "invalid ${entry.key.name}") }
            // A boolean key rejects any non-boolean value.
            if (entry.key is SettingKey.BooleanKey) assertFalse(entry.accepts("true"), entry.key.name)
        }
        assertFalse(SettingsRegistry.entryNamed("playback_speed")!!.accepts(0.26f))
        assertTrue(SettingsRegistry.entryNamed("playback_speed")!!.accepts(1.05f))
        assertTrue(SettingsRegistry.entryNamed("preferred_codec")!!.accepts("auto"))
        assertFalse(SettingsRegistry.entryNamed("subtitle_language")!!.accepts("en-" + "a".repeat(40)))
    }

    /** AC-24: export → decode with real Argon2id/AES-GCM round-trips every exportable key, non-default values. */
    @Test
    fun ac24RoundTripsEveryExportableKey() = runTest {
        val backup = SettingsBackup()
        val file = backup.export(custom, password.toCharArray())
        val result = assertIs<BackupResult.Ok>(backup.decode(file, password.toCharArray()))
        assertEquals(custom, result.values.mapKeys { it.key.name })
        assertTrue(result.values.keys.all { key -> SettingsRegistry.exportable().any { it.key === key } })
    }

    /** AC-25: the plaintext holds exactly the exportable keys; consent and unknown values are never exported. */
    @Test
    fun ac25PlaintextHoldsOnlyExportableKeys() = runTest {
        val crypto = RecordingBackupCrypto()
        val stored = custom + mapOf(
            "crash_reporting_enabled" to true,
            "local_crash_logs_enabled" to false,
            "update_highest_seen_version" to "9.9.9",
            "secret_like" to "ya29.token-value",
        )
        SettingsBackup(crypto).export(stored, password.toCharArray())
        val plaintext = crypto.plaintexts.single().decodeToString()
        val parsed = StrictJson.parse(plaintext) as JsonValue.Obj
        assertEquals(setOf("schema", "settings"), parsed.fields.keys)
        val settings = parsed.fields.getValue("settings") as JsonValue.Obj
        assertEquals(custom.keys, settings.fields.keys)
        listOf("crash_reporting", "local_crash_logs", "update_highest", "ya29", "sponsorblock_category").forEach {
            assertFalse(it in plaintext, it)
        }
    }

    /** AC-25: missing or invalid stored values are exported as defaults (a file this app always accepts back). */
    @Test
    fun ac25ExportsDefaultsForMissingOrInvalidValues() = runTest {
        val crypto = RecordingBackupCrypto()
        val backup = SettingsBackup(crypto)
        val file = backup.export(mapOf("preferred_codec" to "XYZ", "playback_speed" to 9f), password.toCharArray())
        val values = assertIs<BackupResult.Ok>(backup.decode(file, password.toCharArray())).values
        assertEquals(SettingsRegistry.exportable().associate { it.key to it.key.default }, values)
    }

    /** AC-26: fresh salt and IV per export; the header has exactly the §3.6 fields with Argon2Params.DEFAULT. */
    @Test
    fun ac26ExportsDifferAndHeaderIsExact() = runTest {
        val backup = SettingsBackup(RecordingBackupCrypto())
        val first = backup.export(custom, password.toCharArray())
        val second = backup.export(custom, password.toCharArray())
        assertFalse(first.contentEquals(second))
        val a = header(first)
        val b = header(second)
        assertEquals(setOf("format", "version", "kdf", "cipher", "data"), a.fields.keys)
        assertEquals(JsonValue.Str("telvy-settings"), a.fields["format"])
        assertEquals(JsonValue.Num("1"), a.fields["version"])
        assertEquals(JsonValue.Str("aes-256-gcm"), a.fields["cipher"])
        val kdf = a.fields.getValue("kdf") as JsonValue.Obj
        assertEquals(setOf("name", "m", "t", "p", "salt"), kdf.fields.keys)
        assertEquals(JsonValue.Str("argon2id"), kdf.fields["name"])
        val d = Argon2Params.DEFAULT
        assertEquals(
            listOf("${d.memoryKiB}", "${d.iterations}", "${d.parallelism}"),
            listOf("m", "t", "p").map {
                (kdf.fields.getValue(it) as JsonValue.Num).text
            }
        )
        assertEquals(16, Base64.decode((kdf.fields.getValue("salt") as JsonValue.Str).value).size)
        val saltB = ((b.fields.getValue("kdf") as JsonValue.Obj).fields.getValue("salt") as JsonValue.Str).value
        assertFalse((kdf.fields.getValue("salt") as JsonValue.Str).value == saltB)
        val dataA = Base64.decode((a.fields.getValue("data") as JsonValue.Str).value)
        val dataB = Base64.decode((b.fields.getValue("data") as JsonValue.Str).value)
        assertFalse(dataA.copyOfRange(1, 13).contentEquals(dataB.copyOfRange(1, 13)), "fresh IV")
    }

    /** AC-27: wrong password, any flipped data byte, and any changed header field give WrongPasswordOrDamaged. */
    @Test
    fun ac27WrongPasswordTamperingAndHeaderChanges() = runTest {
        val backup = SettingsBackup(RecordingBackupCrypto())
        val file = backup.export(custom, password.toCharArray())
        assertEquals(BackupResult.WrongPasswordOrDamaged, backup.decode(file, "wrong password".toCharArray()))
        val root = header(file)
        val data = Base64.decode((root.fields.getValue("data") as JsonValue.Str).value)
        data.indices.forEach { i ->
            val flipped = data.copyOf().also { it[i] = (it[i].toInt() xor 0x01).toByte() }
            val tampered = rewrite(root) { put("data", JsonValue.Str(Base64.encode(flipped))) }
            assertEquals(
                BackupResult.WrongPasswordOrDamaged,
                backup.decode(tampered, password.toCharArray()),
                "byte $i"
            )
        }
        val otherSalt = JsonValue.Str(Base64.encode(Crypto.randomBytes(16)))
        listOf(
            "salt" to otherSalt,
            "m" to JsonValue.Num("19457"),
            "t" to JsonValue.Num("3")
        ).forEach { (field, value) ->
            val changed = rewriteKdf(root) { put(field, value) }
            assertEquals(BackupResult.WrongPasswordOrDamaged, backup.decode(changed, password.toCharArray()), field)
        }
    }

    /** AC-27: the header is authenticated even when the key does not depend on it (AAD alone rejects changes). */
    @Test
    fun ac27HeaderIsBoundByAad() = runTest {
        val constantKey = object : BackupCrypto by DefaultBackupCrypto {
            override fun deriveKey(password: CharArray, salt: ByteArray, params: Argon2Params) = ByteArray(32)
        }
        val backup = SettingsBackup(constantKey)
        val root = header(backup.export(custom, password.toCharArray()))
        val changed = rewriteKdf(root) { put("m", JsonValue.Num("20000")) }
        assertEquals(BackupResult.WrongPasswordOrDamaged, backup.decode(changed, password.toCharArray()))
    }

    /** AC-28: malformed files are NotASettingsFile/NewerFormat/UnsupportedKdf, and Argon2 never runs for them. */
    @Test
    fun ac28MalformedFilesAreRejectedBeforeKdf() = runTest {
        val crypto = RecordingBackupCrypto()
        val backup = SettingsBackup(crypto)
        val root = header(backup.export(custom, password.toCharArray()))
        crypto.derivations = 0
        val notAFile = listOf(
            ByteArray(0),
            "not json".encodeToByteArray(),
            byteArrayOf(0xC3.toByte(), 0x28),
            "[1]".encodeToByteArray(),
            rewrite(root) { put("format", JsonValue.Str("other-settings")) },
            rewrite(root) { remove("cipher") },
            rewrite(root) { put("extra", JsonValue.Bool(true)) },
            rewrite(root) { put("data", JsonValue.Str("@@not base64@@")) },
            rewrite(root) { put("data", JsonValue.Str(Base64.encode(ByteArray(20)))) },
            rewrite(root) { put("version", JsonValue.Str("1")) },
            rewrite(root) { put("cipher", JsonValue.Str("aes-128-cbc")) },
            rewriteKdf(root) { put("salt", JsonValue.Str(Base64.encode(ByteArray(15)))) },
            rewriteKdf(root) { put("salt", JsonValue.Str("%%%")) },
            rewriteKdf(root) { remove("p") },
            rewriteKdf(root) { put("m", JsonValue.Num("19456.5")) },
            (StrictJson.write(root).dropLast(1) + ",\"format\":\"telvy-settings\"}").encodeToByteArray(),
        )
        notAFile.forEachIndexed { i, file ->
            assertEquals(BackupResult.NotASettingsFile, backup.decode(file, password.toCharArray()), "case $i")
        }
        assertEquals(
            BackupResult.NewerFormat,
            backup.decode(rewrite(root) { put("version", JsonValue.Num("2")) }, pw())
        )
        val unsupported = listOf(
            rewriteKdf(root) { put("name", JsonValue.Str("argon2i")) },
            rewriteKdf(root) { put("m", JsonValue.Num("65537")) },
            rewriteKdf(root) { put("m", JsonValue.Num("19455")) },
            rewriteKdf(root) { put("t", JsonValue.Num("1")) },
            rewriteKdf(root) { put("t", JsonValue.Num("5")) },
            rewriteKdf(root) { put("p", JsonValue.Num("2")) },
        )
        unsupported.forEachIndexed { i, file ->
            assertEquals(BackupResult.UnsupportedKdf, backup.decode(file, pw()), "kdf case $i")
        }
        assertEquals(0, crypto.derivations)
        assertEquals(BackupResult.NewerFormat, backup.decode(sealed("""{"schema":2,"settings":{}}"""), pw()))
    }

    /** AC-29: an authentic payload with any bad entry is InvalidContent. */
    @Test
    fun ac29InvalidPayloadsAreRejected() = runTest {
        val backup = SettingsBackup(RecordingBackupCrypto())
        val cases = listOf(
            """{"unknown_key":true}""",
            """{"crash_reporting_enabled":true}""",
            """{"update_highest_seen_version":"1.0"}""",
            """{"autoplay_next":"true"}""",
            """{"preferred_max_height":1080.0}""",
            """{"playback_speed":"1.5"}""",
            """{"preferred_max_height":1000}""",
            """{"preferred_codec":"XYZ"}""",
            """{"playback_speed":9}""",
            """{"subtitle_language":"not a tag"}""",
            """{"software_decoding":"maybe"}""",
            """{"afr_pause_ms":700}""",
            """{"ui_language":"de"}""",
            """{"autoplay_next":true,"autoplay_next":false}""",
            """{"preferred_audio_language":"${"a".repeat(65)}"}""",
            """{"autoplay_next":{"nested":true}}""",
            "{" + (1..257).joinToString(",") { "\"k$it\":true" } + "}",
        )
        cases.forEachIndexed { i, settings ->
            val result = backup.decode(sealed("""{"schema":1,"settings":$settings}"""), pw())
            assertIs<BackupResult.InvalidContent>(result, "case $i")
        }
        assertIs<BackupResult.InvalidContent>(backup.decode(sealed("""{"schema":1}"""), pw()))
        assertIs<BackupResult.InvalidContent>(backup.decode(sealed("""{"schema":1,"settings":{},"x":1}"""), pw()))
        val ok = backup.decode(sealed("""{"schema":1,"settings":{"playback_speed":1.5,"afr_pause_ms":500}}"""), pw())
        assertEquals(
            mapOf<SettingKey<*>, Any>(AppSettings.PlaybackSpeed to 1.5f, AppSettings.AfrPauseMs to 500),
            assertIs<BackupResult.Ok>(ok).values
        )
    }

    /** AC-30: files over 64 KiB are TooLarge without parsing or deriving. */
    @Test
    fun ac30OversizedFilesAreTooLarge() = runTest {
        val crypto = RecordingBackupCrypto()
        val backup = SettingsBackup(crypto)
        assertEquals(BackupResult.TooLarge, backup.decode(ByteArray(64 * 1024 + 1) { '{'.code.toByte() }, pw()))
        val bigPayload = """{"schema":1,"settings":{}}""" + " ".repeat(33 * 1024)
        assertEquals(BackupResult.TooLarge, backup.decode(sealed(bigPayload), pw()))
        assertEquals(0, crypto.derivations)
    }

    private fun pw() = password.toCharArray()

    private fun header(file: ByteArray) = StrictJson.parse(file.decodeToString()) as JsonValue.Obj

    private fun rewrite(root: JsonValue.Obj, change: MutableMap<String, JsonValue>.() -> Unit): ByteArray =
        StrictJson.write(JsonValue.Obj(root.fields.toMutableMap().apply(change))).encodeToByteArray()

    private fun rewriteKdf(root: JsonValue.Obj, change: MutableMap<String, JsonValue>.() -> Unit): ByteArray =
        rewrite(
            root
        ) { put("kdf", JsonValue.Obj((getValue("kdf") as JsonValue.Obj).fields.toMutableMap().apply(change))) }

    /** A correctly encrypted file around an arbitrary [payload] (fast KDF of [RecordingBackupCrypto]). */
    private fun sealed(payload: String): ByteArray {
        val crypto = RecordingBackupCrypto()
        val salt = Crypto.randomBytes(16)
        val params = Argon2Params.DEFAULT
        val saltText = Base64.encode(salt)
        val key = crypto.deriveKey(pw(), salt, params)
        val aad = "telvy-settings|1|argon2id|${params.memoryKiB}|${params.iterations}|${params.parallelism}|" +
            "$saltText|aes-256-gcm"
        val data = Crypto.aesGcmEncrypt(key, payload.encodeToByteArray(), aad.encodeToByteArray())
        val kdf = """{"name":"argon2id","m":${params.memoryKiB},"t":${params.iterations},"p":1,"salt":"$saltText"}"""
        return """{"format":"telvy-settings","version":1,"kdf":$kdf,"cipher":"aes-256-gcm","data":"${Base64.encode(
            data
        )}"}"""
            .encodeToByteArray()
    }
}
