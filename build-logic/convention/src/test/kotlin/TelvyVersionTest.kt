import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** packaging AC-1: version parsing, versionCode and the macOS bundle version. */
class TelvyVersionTest {
    @Test
    fun packagingAc1VersionCodes() {
        assertEquals(100, TelvyVersion.parse("0.1.0").versionCode)
        assertEquals(10203, TelvyVersion.parse("1.2.3").versionCode)
        assertEquals(999999, TelvyVersion.parse("99.99.99").versionCode)
        assertEquals("1.2.3", TelvyVersion.parse("1.2.3").versionName)
    }

    @Test
    fun packagingAc1InvalidVersionsFail() {
        listOf("1.100.0", "1.2", "1.2.3-rc1", "01.2.3", "1.2.100", "100.0.0", "", "a.b.c", " 1.2.3").forEach {
            assertFailsWith<IllegalArgumentException>(it) { TelvyVersion.parse(it) }
        }
    }

    @Test
    fun packagingAc1MacBundleVersionIsStrictlyIncreasing() {
        assertEquals("1.0.100", TelvyVersion.macBundleVersion("0.1.0"))
        assertEquals("1.0.10203", TelvyVersion.macBundleVersion("1.2.3"))
        val versions = listOf("0.0.9", "0.1.0", "0.1.1", "0.2.0", "0.10.0", "0.99.99", "1.0.0", "1.0.1", "2.0.0", "99.99.99")
        val bundles = versions.map { TelvyVersion.parse(it).macBundleVersion }
        bundles.zipWithNext().forEach { (a, b) -> assertTrue(compareBundle(a, b) < 0, "$a < $b") }
    }

    private fun compareBundle(a: String, b: String): Int {
        val pa = a.split('.').map(String::toInt)
        val pb = b.split('.').map(String::toInt)
        return pa.zip(pb).map { (x, y) -> x.compareTo(y) }.firstOrNull { it != 0 } ?: 0
    }
}
