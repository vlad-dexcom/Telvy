package tv.telvy.tools.updatesigner

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import tv.telvy.data.updater.UpdateEndpoints
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** AC-38: `manifest` is deterministic and builds artifact URLs from [UpdateEndpoints.ARTIFACT_URL_PREFIX]. */
class ManifestCommandTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val cert = "0f".repeat(32)

    private fun harness(): SignerHarness {
        val dir = temp.root.toPath()
        Files.writeString(dir.resolve("en.txt"), "Fixes.\r\nMore fixes.\n\n")
        Files.writeString(dir.resolve("ru.txt"), "Исправления.\n")
        Files.write(dir.resolve("telvy-2.0.1.apk"), ByteArray(300) { 1 })
        Files.write(dir.resolve("telvy_2.0.1_amd64.deb"), ByteArray(200) { 2 })
        Files.write(dir.resolve("Telvy-2.0.1.dmg"), ByteArray(100) { 3 })
        return SignerHarness(dir)
    }

    private fun SignerHarness.manifest(out: String, artifacts: List<String>, vararg extra: String): Int = run(
        listOf("manifest", "--version", "2.0.1", "--notes-en", "en.txt", "--notes-ru", "ru.txt", "--out", out) +
            artifacts.flatMap { listOf("--artifact", it) } +
            listOf("--apk-package", "tv.telvy", "--apk-version-code", "20001", "--apk-cert-sha256", cert) +
            extra,
    )

    private val artifacts = listOf(
        "linux:deb:x64:telvy_2.0.1_amd64.deb",
        "android:apk:universal:telvy-2.0.1.apk",
        "macos:dmg:arm64:Telvy-2.0.1.dmg",
    )

    private fun SignerHarness.run(args: List<String>) = run(*args.toTypedArray())

    @Test
    fun ac38ManifestIsByteIdenticalForIdenticalInputs() {
        val harness = harness()
        val releasedAt = arrayOf("--released-at", "2026-01-31T12:00:00Z")
        assertEquals(0, harness.manifest("a.json", artifacts, *releasedAt), harness.stderr)
        assertEquals(0, harness.manifest("b.json", artifacts.reversed(), *releasedAt), harness.stderr)
        val a = Files.readAllBytes(harness.dir.resolve("a.json"))
        assertContentEquals(a, Files.readAllBytes(harness.dir.resolve("b.json")))

        val text = a.decodeToString()
        assertTrue(text.endsWith("}\n") && !text.endsWith("\n\n") && '\r' !in text)
        val json = Json.parseToJsonElement(text).jsonObject
        assertEquals(listOf("schema", "version", "releasedAt", "notes", "artifacts"), json.keys.toList())
        assertEquals("2026-01-31T12:00:00Z", json.getValue("releasedAt").jsonPrimitive.content)
        assertEquals("Fixes.\nMore fixes.", json.getValue("notes").jsonObject.getValue("en").jsonPrimitive.content)
        val entries = json.getValue("artifacts").jsonArray.map { it.jsonObject }
        // Sorted by platform (ANDROID, WINDOWS, MACOS, LINUX), fixed key order, APK fields only on the APK.
        assertEquals(listOf("ANDROID", "MACOS", "LINUX"), entries.map { it.getValue("platform").jsonPrimitive.content })
        val common = listOf("platform", "kind", "arch", "url", "size", "sha256")
        assertEquals(common + listOf("packageName", "versionCode", "signingCertSha256"), entries[0].keys.toList())
        assertEquals(common, entries[1].keys.toList())
        assertFalse("null" in text)
        val prefix = "${UpdateEndpoints.ARTIFACT_URL_PREFIX}v2.0.1/"
        assertEquals(
            listOf("telvy-2.0.1.apk", "Telvy-2.0.1.dmg", "telvy_2.0.1_amd64.deb").map { prefix + it },
            entries.map { it.getValue("url").jsonPrimitive.content },
        )
        val apkHash = sha256Hex(harness.dir.resolve("telvy-2.0.1.apk"))
        assertEquals(apkHash, entries[0].getValue("sha256").jsonPrimitive.content)
        assertEquals("300", entries[0].getValue("size").jsonPrimitive.content)
    }

    @Test
    fun ac38ReleasedAtDefaultsToCurrentUtcSecond() {
        val harness = harness()
        assertEquals(0, harness.manifest("a.json", artifacts), harness.stderr)
        val json = Json.parseToJsonElement(Files.readString(harness.dir.resolve("a.json"))).jsonObject
        assertEquals("2026-11-29T15:23:39Z", json.getValue("releasedAt").jsonPrimitive.content)
    }

    @Test
    fun ac38InvalidInputsWriteNoManifest() {
        val harness = harness()
        // APK without --apk-* options, a kind the platform does not allow, an invalid version.
        val base = listOf("manifest", "--notes-en", "en.txt", "--out", "x.json")
        val apkOnly = listOf("--version", "2.0.1", "--artifact", "android:apk:universal:telvy-2.0.1.apk")
        assertEquals(2, harness.run(base + apkOnly))
        assertEquals(1, harness.manifest("x.json", artifacts + "windows:exe:x64:en.txt"))
        assertEquals(2, harness.run(base + listOf("--version", "2.0", "--artifact", "macos:dmg:arm64:Telvy-2.0.1.dmg")))
        assertFalse(Files.exists(harness.dir.resolve("x.json")))
    }
}
