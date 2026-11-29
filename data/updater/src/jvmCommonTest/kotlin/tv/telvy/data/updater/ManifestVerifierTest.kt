package tv.telvy.data.updater

import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ManifestVerifierTest {
    private val key = TestKey()
    private val fixture = manifest()
    private val bytes = fixture.bytes()

    private fun verify(manifest: ByteArray, signature: ByteArray, keys: List<ByteArray> = listOf(key.publicKey)) =
        verifyManifest(manifest, signature, keys)

    private fun assertError(expected: UpdateError, result: VerifyResult) {
        assertIs<VerifyResult.Invalid>(result)
        assertEquals(expected, result.error, result.describe())
    }

    /** AC-1: signed over DOMAIN || bytes with an embedded key → parses into the expected manifest. */
    @Test
    fun ac1ValidManifestVerifiesAndParses() {
        assertEquals(VerifyResult.Valid(fixture), verify(bytes, key.signatureFile(bytes)))
        // Public API: same result, as used by :tools:update-signer; no trailing newline is fine too.
        val noNewline = key.signatureFile(bytes).decodeToString().trimEnd('\n').encodeToByteArray()
        assertEquals(AppResult.Success(fixture), ManifestVerifier.verify(bytes, noNewline, listOf(key.publicKey)))
    }

    /** AC-2: other key, flipped bit, 63/65 bytes, non-Base64, empty, signature without DOMAIN → SignatureInvalid. */
    @Test
    fun ac2BadSignaturesAreRejected() {
        val good = key.sign(UpdateTrust.DOMAIN.encodeToByteArray() + bytes)
        val flipped = good.copyOf().also { it[10] = (it[10].toInt() xor 1).toByte() }
        val cases = mapOf(
            "other key" to TestKey().signatureFile(bytes),
            "flipped bit" to Base64.Default.encode(flipped).encodeToByteArray(),
            "63 bytes" to Base64.Default.encode(good.copyOf(63)).encodeToByteArray(),
            "65 bytes" to Base64.Default.encode(good + 0).encodeToByteArray(),
            "not base64" to "!!!not-base64!!!".encodeToByteArray(),
            "empty" to ByteArray(0),
            "no domain" to key.signatureFile(bytes, domain = false),
            "two newlines" to (Base64.Default.encode(good) + "\n\n").encodeToByteArray(),
        )
        cases.forEach { (name, signature) ->
            val result = verify(bytes, signature)
            assertIs<VerifyResult.Invalid>(result, name)
            assertEquals(UpdateError.SignatureInvalid, result.error, name)
        }
        val failure = ManifestVerifier.verify(bytes, cases.getValue("other key"), listOf(key.publicKey))
        assertIs<AppError.Security>(assertIs<AppResult.Failure>(failure).error)
    }

    /** AC-3: changing one byte (version, sha256, url, signingCertSha256) with the original signature → invalid. */
    @Test
    fun ac3TamperedManifestIsRejected() {
        val signature = key.signatureFile(bytes)
        val text = bytes.decodeToString()
        val apk = fixture.artifacts.first()
        val tampered = listOf(
            text.replace("\"version\":\"1.3.0\"", "\"version\":\"1.4.0\""),
            text.replace(apk.sha256, apk.sha256.replaceRange(0, 1, if (apk.sha256[0] == 'f') "e" else "f")),
            text.replace("telvy-1.3.0.apk", "telvy-1.3.1.apk"),
            text.replace(InstalledCert, "c" + InstalledCert.drop(1)),
        )
        tampered.forEach {
            check(it != text)
            assertError(UpdateError.SignatureInvalid, verify(it.encodeToByteArray(), signature))
        }
    }

    /** AC-4: signature first; signed invalid JSON → ManifestMalformed; signed schema 2 → UnsupportedSchema. */
    @Test
    fun ac4SignatureIsCheckedBeforeParsing() {
        val garbage = "{not json".encodeToByteArray()
        assertError(UpdateError.SignatureInvalid, verify(garbage, TestKey().signatureFile(garbage)))
        assertError(UpdateError.ManifestMalformed, verify(garbage, key.signatureFile(garbage)))
        val schema2 = """{"schema":2,"anything":true}""".encodeToByteArray()
        assertError(UpdateError.UnsupportedSchema, verify(schema2, key.signatureFile(schema2)))
        val failure = ManifestVerifier.verify(schema2, key.signatureFile(schema2), listOf(key.publicKey))
        assertTrue(assertIs<AppError.Parsing>(assertIs<AppResult.Failure>(failure).error).message.startsWith("Unsupp"))
    }

    /** AC-5 (verifier level): oversized manifest or a 257-byte signature → ManifestTooLarge. */
    @Test
    fun ac5SizeCaps() {
        val big = ByteArray(ManifestVerifier.MAX_MANIFEST_BYTES + 1) { ' '.code.toByte() }
        assertError(UpdateError.ManifestTooLarge, verify(big, key.signatureFile(big)))
        assertError(UpdateError.ManifestTooLarge, verify(bytes, ByteArray(257) { 'A'.code.toByte() }))
    }

    /** AC-6: a manifest signed by the second of two embedded keys verifies; embedded keys are 32-byte Base64. */
    @Test
    fun ac6SecondKeyVerifiesAndEmbeddedKeysAreWellFormed() {
        val second = TestKey()
        assertIs<VerifyResult.Valid>(
            verify(bytes, second.signatureFile(bytes), listOf(key.publicKey, second.publicKey))
        )
        // The shipped list: every entry is Base64 of exactly 32 bytes, at most two (empty until the owner adds one).
        assertTrue(decodePublicKeys(UpdateTrust.PUBLIC_KEYS).all { it.size == 32 })
        assertTrue(UpdateTrust.PUBLIC_KEYS.size <= 2)
        assertFailsWith<IllegalArgumentException> { decodePublicKeys(listOf(Base64.Default.encode(ByteArray(31)))) }
        assertFailsWith<IllegalArgumentException> { decodePublicKeys(listOf("not base64")) }
        val k = Base64.Default.encode(key.publicKey)
        assertFailsWith<IllegalArgumentException> { decodePublicKeys(listOf(k, k, k)) }
        assertEquals(1, decodePublicKeys(listOf(k)).size)
    }

    /** AC-7: validly signed but invalid content → ManifestMalformed. */
    @Test
    fun ac7ValidationRejectsInvalidContent() {
        val apk = apkArtifact()
        val dmg = dmgArtifact()
        val prefix = UpdateEndpoints.ARTIFACT_URL_PREFIX
        val invalid = mapOf(
            "non-semver version" to manifest().copy(version = "1.3"),
            "size 0" to manifest(artifacts = listOf(dmg.copy(size = 0))),
            "size too big" to manifest(artifacts = listOf(dmg.copy(size = ManifestVerifier.MAX_ARTIFACT_BYTES + 1))),
            "sha256 upper" to manifest(artifacts = listOf(dmg.copy(sha256 = dmg.sha256.uppercase()))),
            "sha256 short" to manifest(artifacts = listOf(dmg.copy(sha256 = dmg.sha256.drop(1)))),
            "http" to manifest(artifacts = listOf(dmg.copy(url = dmg.url.replace("https://", "http://")))),
            "other host" to manifest(artifacts = listOf(dmg.copy(url = dmg.url.replace("github.com", "evil.example")))),
            "other repo" to manifest(artifacts = listOf(dmg.copy(url = dmg.url.replace("/Telvy/", "/Other/")))),
            "other version path" to manifest(artifacts = listOf(dmg.copy(url = "${prefix}v1.2.0/Telvy-1.3.0.dmg"))),
            "dotdot" to manifest(artifacts = listOf(dmg.copy(url = "${prefix}v1.3.0/..Telvy.dmg"))),
            "dotdot only" to manifest(artifacts = listOf(dmg.copy(url = "${prefix}v1.3.0/.."))),
            "encoded slash" to manifest(artifacts = listOf(dmg.copy(url = "${prefix}v1.3.0/a%2Fb.dmg"))),
            "query" to manifest(artifacts = listOf(dmg.copy(url = "${prefix}v1.3.0/a.dmg?x=1"))),
            "fragment" to manifest(artifacts = listOf(dmg.copy(url = "${prefix}v1.3.0/a.dmg#x"))),
            "subdir" to manifest(artifacts = listOf(dmg.copy(url = "${prefix}v1.3.0/a/b.dmg"))),
            "apk without packageName" to manifest(artifacts = listOf(apk.copy(packageName = null))),
            "apk without versionCode" to manifest(artifacts = listOf(apk.copy(versionCode = null))),
            "apk versionCode 0" to manifest(artifacts = listOf(apk.copy(versionCode = 0))),
            "apk without certs" to manifest(artifacts = listOf(apk.copy(signingCertSha256 = null))),
            "apk empty certs" to manifest(artifacts = listOf(apk.copy(signingCertSha256 = emptyList()))),
            "apk bad cert" to manifest(artifacts = listOf(apk.copy(signingCertSha256 = listOf("xyz")))),
            "dmg with packageName" to manifest(artifacts = listOf(dmg.copy(packageName = "tv.telvy"))),
            "dmg with versionCode" to manifest(artifacts = listOf(dmg.copy(versionCode = 3))),
            "dmg with certs" to manifest(artifacts = listOf(dmg.copy(signingCertSha256 = listOf(InstalledCert)))),
            "kind mismatch" to manifest(artifacts = listOf(dmg.copy(kind = "msi"))),
            "unknown arch" to manifest(artifacts = listOf(dmg.copy(arch = "riscv"))),
            "no artifacts" to manifest(artifacts = emptyList()),
            "missing notes.en" to manifest(notes = mapOf("ru" to "x")),
            "notes too long" to manifest(notes = mapOf("en" to "x".repeat(4001))),
        )
        invalid.forEach { (name, value) ->
            val signed = value.bytes()
            val result = verify(signed, key.signatureFile(signed))
            assertIs<VerifyResult.Invalid>(result, name)
            assertEquals(UpdateError.ManifestMalformed, result.error, name)
        }
        val unknownField = bytes.decodeToString().replaceFirst("{", "{\"extra\":1,").encodeToByteArray()
        assertError(UpdateError.ManifestMalformed, verify(unknownField, key.signatureFile(unknownField)))
        val exactly4000 = manifest(notes = mapOf("en" to "x".repeat(4000))).bytes()
        assertIs<VerifyResult.Valid>(verify(exactly4000, key.signatureFile(exactly4000)))
    }
}
