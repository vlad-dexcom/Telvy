import org.w3c.dom.Element
import org.w3c.dom.Node

/** Plan §3.1 / app-shells AC-19: one `network_security_config.xml`, in `src/main`, HTTPS-only, system trust only. */
object NetworkSecurityConfigRules {
    const val FILE_NAME = "network_security_config.xml"
    const val MAIN_PATH = "main/res/xml/$FILE_NAME"

    /** [relativePaths] are all `network_security_config.xml` files relative to the module's `src` directory. */
    fun checkLocations(relativePaths: Collection<String>): List<String> = buildList {
        val normalized = relativePaths.map { it.replace('\\', '/') }
        normalized.filter { it != MAIN_PATH }.forEach { add("$it overrides the network security config") }
        if (MAIN_PATH !in normalized) add("src/$MAIN_PATH is missing")
    }

    fun check(xml: String): List<String> = buildList {
        val root = parse(xml).documentElement
        val base = root.elements("base-config").singleOrNull()
        if (base == null || base.getAttribute("cleartextTrafficPermitted") != "false") {
            add("base-config must set cleartextTrafficPermitted=\"false\"")
        }
        // Fails closed: the platform parses booleans leniently ("1", "TRUE"), so anything but "false" counts.
        root.descendants("domain-config")
            .filter { it.hasAttribute("cleartextTrafficPermitted") && it.getAttribute("cleartextTrafficPermitted") != "false" }
            .forEach { add("a domain-config sets cleartextTrafficPermitted=\"${it.getAttribute("cleartextTrafficPermitted")}\"") }
        root.descendants("certificates")
            .map { it.getAttribute("src") }
            .filter { it != "system" }
            .forEach { add("trust anchor '$it' is not allowed; only 'system'") }
        if (root.descendants("debug-overrides").isNotEmpty()) add("debug-overrides are not allowed")
    }

    private fun Element.elements(tag: String): List<Element> {
        val nodes = childNodes
        return (0 until nodes.length).map(nodes::item)
            .filter { it.nodeType == Node.ELEMENT_NODE && (it as Element).tagName == tag }
            .map { it as Element }
    }

    private fun Element.descendants(tag: String): List<Element> {
        val nodes = getElementsByTagName(tag)
        return (0 until nodes.length).map { nodes.item(it) as Element }
    }
}
