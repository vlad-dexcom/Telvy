import kotlin.test.Test
import kotlin.test.assertEquals

/** app-shells AC-21a: the desktop runtime image must link every module jdeps reports. */
class RuntimeModulesRulesTest {
    @Test
    fun `parses the module list jdeps prints last`() {
        val output = "Warning: split package\njava.base,java.desktop,java.sql\n"
        assertEquals(setOf("java.base", "java.desktop", "java.sql"), RuntimeModulesRules.parseJdeps(output))
    }

    @Test
    fun `reports java sql missing from the Compose default modules`() {
        val defaults = listOf("java.base", "java.desktop", "java.logging", "jdk.crypto.ec")
        val required = setOf("java.base", "java.desktop", "java.sql", "java.net.http")
        assertEquals(listOf("java.net.http", "java.sql"), RuntimeModulesRules.missing(required, defaults))
        assertEquals(emptyList(), RuntimeModulesRules.missing(required, defaults + "java.sql" + "java.net.http"))
    }
}
