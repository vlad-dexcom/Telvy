import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** AC-19: the network security config lives only in src/main, keeps cleartext off and trusts only system CAs. */
class NetworkSecurityConfigRulesTest {
    // A differently named config referenced from a manifest is rejected by the `cleartext` manifest rule
    // (ManifestSecurityRulesTest.ac15CleartextRuleRejectsOtherNetworkSecurityConfig).

    private val valid = """
        <network-security-config>
            <base-config cleartextTrafficPermitted="false">
                <trust-anchors>
                    <certificates src="system" />
                </trust-anchors>
            </base-config>
        </network-security-config>
    """.trimIndent()

    @Test
    fun ac19ValidConfigPasses() {
        assertEquals(emptyList(), NetworkSecurityConfigRules.check(valid))
        assertEquals(emptyList(), NetworkSecurityConfigRules.checkLocations(listOf("main/res/xml/network_security_config.xml")))
    }

    @Test
    fun ac19OverrideOutsideMainFails() {
        for (path in listOf("debug/res/xml/network_security_config.xml", "foss/res/xml/network_security_config.xml",
            "main/res/xml-v28/network_security_config.xml")) {
            val problems = NetworkSecurityConfigRules.checkLocations(listOf("main/res/xml/network_security_config.xml", path))
            assertEquals(1, problems.size, path)
        }
        assertEquals(1, NetworkSecurityConfigRules.checkLocations(emptyList()).size)
    }

    @Test
    fun ac19CleartextFails() {
        assertEquals(1, NetworkSecurityConfigRules.check(valid.replace("\"false\"", "\"true\"")).size)
        assertEquals(1, NetworkSecurityConfigRules.check(valid.replace(" cleartextTrafficPermitted=\"false\"", "")).size)
        val domain = valid.replace(
            "</network-security-config>",
            "<domain-config cleartextTrafficPermitted=\"true\"><domain>example.com</domain></domain-config>" +
                "</network-security-config>",
        )
        assertEquals(1, NetworkSecurityConfigRules.check(domain).size)
        for (value in listOf("1", "TRUE", "True", "@bool/cleartext")) {
            assertEquals(1, NetworkSecurityConfigRules.check(domain.replace("\"true\"", "\"$value\"")).size, value)
        }
        assertEquals(emptyList(), NetworkSecurityConfigRules.check(domain.replace("\"true\"", "\"false\"")))
    }

    @Test
    fun ac19UserOrCustomTrustAnchorsFail() {
        val user = valid.replace("<certificates src=\"system\" />", "<certificates src=\"system\" /><certificates src=\"user\" />")
        assertTrue(NetworkSecurityConfigRules.check(user).single().contains("user"))
        val raw = valid.replace("src=\"system\"", "src=\"@raw/my_ca\"")
        assertEquals(1, NetworkSecurityConfigRules.check(raw).size)
    }

    @Test
    fun ac19DebugOverridesFail() {
        val xml = valid.replace(
            "</network-security-config>",
            "<debug-overrides><trust-anchors><certificates src=\"system\" /></trust-anchors></debug-overrides>" +
                "</network-security-config>",
        )
        assertEquals(1, NetworkSecurityConfigRules.check(xml).size)
    }
}
