package tv.telvy.core.resources

import org.jetbrains.skia.Data
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.Typeface
import org.w3c.dom.Element
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Bundled fonts (designsystem-v2 §3.3): integrity against fonts.lock, licence metadata and glyph coverage. */
class FontsTest {
    private val fontDir = File("src/commonMain/composeResources/font")
    private val provenanceDir = File("fonts")
    private val resourcesDir = File("src/commonMain/composeResources")

    private data class LockedFile(val name: String, val sha256: String, val size: Long)

    private val locked: List<LockedFile> = File(provenanceDir, "fonts.lock").readLines()
        .filter { it.startsWith("file ") }
        .map { line ->
            val parts = line.split(' ')
            LockedFile(name = parts[1], sha256 = parts[2], size = parts[3].toLong())
        }

    private fun fontFiles(): List<File> = fontDir.listFiles().orEmpty().filter { it.isFile }.sortedBy { it.name }

    private fun typeface(file: File): Typeface =
        assertNotNull(FontMgr.default.makeFromData(Data.makeFromBytes(file.readBytes())), "unreadable font $file")

    private fun table(typeface: Typeface, tag: String): ByteBuffer {
        val data = assertNotNull(typeface.getTableData(tag), "missing table $tag")
        return ByteBuffer.wrap(data.bytes)
    }

    /** name table records as (nameID → decoded strings); platform 3 (UTF-16BE) and 1 (Mac Roman ≈ Latin-1). */
    private fun nameRecords(typeface: Typeface): Map<Int, List<String>> {
        val buffer = table(typeface, "name")
        val count = buffer.getShort(2).toInt() and 0xFFFF
        val storage = buffer.getShort(4).toInt() and 0xFFFF
        return (0 until count).map { i ->
            val record = 6 + i * 12
            val platform = buffer.getShort(record).toInt() and 0xFFFF
            val nameId = buffer.getShort(record + 6).toInt() and 0xFFFF
            val length = buffer.getShort(record + 8).toInt() and 0xFFFF
            val offset = buffer.getShort(record + 10).toInt() and 0xFFFF
            val bytes = ByteArray(length).also { buffer.get(storage + offset, it) }
            val charset = if (platform == 1) Charsets.ISO_8859_1 else Charsets.UTF_16BE
            nameId to String(bytes, charset)
        }.groupBy({ it.first }, { it.second })
    }

    /**
     * designsystem-v2 AC-10: the font directory holds exactly the six locked files with matching SHA-256 and size;
     * each has name IDs 0, 13 (SIL Open Font License) and 14, OS/2.fsType 0; total ≤ 512 KiB; OFL texts exist.
     */
    @Test
    fun ac10FontIntegrityAndLicence() {
        assertEquals(6, locked.size, "fonts.lock lists six files")
        assertEquals(locked.map { it.name }.sorted(), fontFiles().map { it.name })
        locked.forEach { entry ->
            val file = File(fontDir, entry.name)
            val sha = MessageDigest.getInstance("SHA-256").digest(file.readBytes())
                .joinToString("") { "%02x".format(it) }
            assertEquals(entry.sha256, sha, "${entry.name} SHA-256")
            assertEquals(entry.size, file.length(), "${entry.name} size")
            val typeface = typeface(file)
            val names = nameRecords(typeface)
            assertTrue(names[0].orEmpty().any { it.contains("Copyright") }, "${entry.name} name ID 0")
            assertTrue(names[13].orEmpty().any { it.contains("SIL Open Font License") }, "${entry.name} name ID 13")
            assertTrue(names[14].orEmpty().any { it.startsWith("http") }, "${entry.name} name ID 14")
            val fsType = table(typeface, "OS/2").getShort(8).toInt() and 0xFFFF
            assertEquals(0, fsType, "${entry.name} OS/2.fsType")
        }
        assertTrue(fontFiles().sumOf { it.length() } <= 512 * 1024, "font budget 512 KiB")
        assertTrue(File(provenanceDir, "Inter-OFL.txt").isFile)
        assertTrue(File(provenanceDir, "Manrope-OFL.txt").isFile)
    }

    private fun stringsCodePoints(dir: File): Set<Int> {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            .parse(File(dir, "strings.xml")).documentElement
        val texts = listOf("string", "item").flatMap { tag ->
            val nodes = root.getElementsByTagName(tag)
            (0 until nodes.length).map { (nodes.item(it) as Element).textContent }
        }
        // Android-style escapes (\n, \', \") are not rendered characters.
        return texts.flatMap { it.replace(Regex("""\\[nt'"@?\\]"""), "").codePoints().toArray().toList() }
            .filterTo(mutableSetOf()) { !Character.isISOControl(it) }
    }

    /**
     * designsystem-v2 AC-9: every bundled font maps every code point of the strings.xml of every values directory
     * (per locale directory) plus Russian letters, digits and typographic signs.
     */
    @Test
    fun ac9GlyphCoverage() {
        val locales = resourcesDir.listFiles { f -> f.isDirectory && f.name.startsWith("values") }.orEmpty()
        assertTrue(locales.size >= 2, "values and values-ru")
        val required = locales.associate { it.name to stringsCodePoints(it) } +
            ("extra" to (EXTRA.codePoints().toArray().toList().toSet()))
        fontFiles().forEach { file ->
            val typeface = typeface(file)
            required.forEach { (source, codePoints) ->
                val list = codePoints.toIntArray()
                val glyphs = typeface.getUTF32Glyphs(list)
                val missing = list.filterIndexed { i, _ -> glyphs[i].toInt() == 0 }
                    .map { "U+%04X".format(it) }
                assertTrue(missing.isEmpty(), "${file.name} misses $missing from $source")
            }
        }
    }

    /** designsystem-v2 AC-11: NOTICE attributes Inter and Manrope under the OFL; designsystem.md links the spec. */
    @Test
    fun ac11NoticeAndDocs() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "NOTICE").isFile }
        val notice = File(root, "NOTICE").readText()
        listOf("Inter", "Manrope").forEach { family ->
            val entry = notice.substringAfter("\n$family (font)", missingDelimiterValue = "")
            assertTrue(entry.isNotEmpty(), "NOTICE entry for $family")
            val block = entry.substringBefore("\n\n")
            assertTrue(block.contains("SIL Open Font License, Version 1.1"), "$family licence")
            assertTrue(block.contains("Copyright"), "$family copyright")
            assertTrue(block.contains("https://github.com/"), "$family upstream URL")
            assertTrue(block.contains("core/resources/src/commonMain/composeResources/font/"), "$family path")
        }
        val designsystem = File(root, "docs/specs/designsystem.md").readText()
        assertTrue("custom fonts (system fonts only)" !in designsystem)
        assertTrue("designsystem-v2.md" in designsystem)
    }

    private companion object {
        const val EXTRA = "АБВГДЕЁЖЗИЙКЛМНОПРСТУФХЦЧШЩЪЫЬЭЮЯабвгдеёжзийклмнопрстуфхцчшщъыьэюя0123456789«»„“—–…№×₽€"
    }
}
