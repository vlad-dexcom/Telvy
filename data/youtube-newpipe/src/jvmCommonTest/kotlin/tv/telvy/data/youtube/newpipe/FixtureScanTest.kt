package tv.telvy.data.youtube.newpipe

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.URLDecoder
import java.util.zip.GZIPInputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** AC-36: recorded fixtures carry no session identifiers. Also checks the §7 decision 10 size budget. */
class FixtureScanTest {
    private val files =
        FixtureSupport.fixturesRoot.walkTopDown().filter { it.isFile && it.name.endsWith(".gz") }.toList()

    private fun text(file: File) = GZIPInputStream(file.inputStream()).use { it.readBytes().decodeToString() }

    @Test
    fun ac36FixturesContainNoCookiesTokensOrSessionIds() {
        assertTrue(files.size > 20, "fixtures missing")
        val placeholder = FixtureScrubber.PLACEHOLDER
        val violations = files.flatMap { file ->
            val content = text(file)
            buildList {
                // Exchange files: no cookie/auth headers. (_shared bodies are player JS/JSON, not headers.)
                if (file.absoluteFile.parentFile?.name != "_shared") {
                    val headers = Json.parseToJsonElement(content).jsonObject["headers"]?.jsonObject?.keys.orEmpty()
                    headers.filter { it.lowercase() in setOf("set-cookie", "cookie", "authorization") }
                        .forEach { add("${file.path}: header $it") }
                }
                if (Regex("VISITOR_INFO1_LIVE(?!_SCRUBBED)").containsMatchIn(content)) {
                    add("${file.path}: VISITOR_INFO1_LIVE")
                }
                // Visitor IDs in every form: raw file, decoded exchange body (un-escaped JSON) and URL-decoded.
                decodedForms(file, content).forEach { text ->
                    if (FixtureScrubber.VisitorIdToken.containsMatchIn(text)) add("${file.path}: visitor ID token")
                    Regex(""""(?:visitorData|visitor_data|VISITOR_DATA)"\s*:\s*"([^"]*)"""").findAll(text)
                        .filter { it.groupValues[1] != placeholder }.forEach { add("${file.path}: visitorData") }
                    Regex(""""key"\s*:\s*"visitor_data"\s*,\s*"value"\s*:\s*"([^"]*)"""").findAll(text)
                        .filter { it.groupValues[1] != placeholder }.forEach { add("${file.path}: visitor_data") }
                }
                Regex(
                    """(?:[?&]|\\u0026|%26)(ip|pot)(?:=|%3D)([^&\s"'\\%]*)""",
                    RegexOption.IGNORE_CASE
                ).findAll(content)
                    .filter { it.groupValues[2] != placeholder }.forEach { add("${file.path}: ${it.groupValues[1]}=") }
                Regex("""/(ip|pot)/([^/\s"'\\?]+)""").findAll(content)
                    .filter { it.groupValues[2] != placeholder }.forEach { add("${file.path}: /${it.groupValues[1]}/") }
            }
        }
        assertEquals(emptyList(), violations.distinct().take(20))
    }

    private fun decodedForms(file: File, content: String): List<String> {
        val body = if (file.absoluteFile.parentFile?.name == "_shared") {
            content
        } else {
            Json.parseToJsonElement(content).jsonObject["body"]?.jsonPrimitive?.contentOrNull.orEmpty()
        }
        val unescaped = body.replace("\\\"", "\"").replace("\\u003d", "=").replace("\\u0026", "&")
        val urlDecoded = runCatching { URLDecoder.decode(unescaped, Charsets.UTF_8) }.getOrDefault(unescaped)
        return listOf(content, body, unescaped, urlDecoded)
    }

    @Test
    fun ac36ScrubberRemovesEveryVisitorIdForm() {
        val id = "CgtURVNUVklTSVRPUiiAgICABg" // synthetic: field 1 = "TESTVISITOR"
        val samples = listOf(
            """{"key":"visitor_data","value":"$id"}""",
            """{\"key\":\"visitor_data\",\"value\":\"$id%3D%3D\"}""",
            """["$id",null,1]""",
            """visitorData=$id%3D%3D&x=1""",
            """{"visitorData":"$id"}""",
            """%22$id%22""",
        )
        samples.forEach { sample ->
            val scrubbed = FixtureScrubber.scrubText(sample)
            assertFalse("Cgt" in scrubbed, scrubbed)
            assertTrue(FixtureScrubber.PLACEHOLDER in scrubbed, scrubbed)
        }
        // Base64 that merely contains the bytes inside a longer token is left alone.
        assertEquals("-gYNCgtkUXc0dzlXZ1hjUQ", FixtureScrubber.scrubText("-gYNCgtkUXc0dzlXZ1hjUQ"))
    }

    @Test
    fun fixturesStayWithinTheSizeBudget() {
        val bytes = files.sumOf { it.length() }
        assertTrue(bytes < 15L * 1024 * 1024, "fixtures take $bytes bytes")
        assertFalse(File(FixtureSupport.fixturesRoot, "explore-tmp").exists())
    }
}
