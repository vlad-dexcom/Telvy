package tv.telvy.data.remote.sender

import tv.telvy.data.remote.LanAddress
import tv.telvy.data.remote.SsdpResponder
import java.net.Inet4Address
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** A validated DIAL location: an IPv4 literal in the receiving interface's subnet, a port and a path. */
internal class DialLocation(val address: Inet4Address, val port: Int, val path: String) {
    val key: String get() = "${address.hostAddress}:$port"

    /** Distinct locations (host, port and path) are what the per-search cap counts. */
    val id: String get() = "$key$path"

    override fun toString(): String = "DialLocation(***)"
}

/**
 * Pure checks of remote-sender §3.4: SSDP search replies, `LOCATION`/`Application-URL` URLs and the device/app XML
 * documents (read by a minimal tag extractor; any DTD, entity declaration or processing instruction other than the
 * XML declaration rejects the document, so no external entity is ever resolved).
 */
@Suppress("ReturnCount", "MagicNumber")
internal object DialParsing {
    const val MAX_REPLY: Int = 2048
    const val MAX_PATH: Int = 256
    const val MAX_NAME: Int = 256
    private val Ipv4 = Regex("([0-9]{1,3})\\.([0-9]{1,3})\\.([0-9]{1,3})\\.([0-9]{1,3})")
    private val Port = Regex("[0-9]{1,5}")
    private val PathChars = Regex("/[A-Za-z0-9._~!$&'()*+,;=:@%/-]*")

    /** The M-SEARCH of §3.4. */
    val mSearch: String = "M-SEARCH * HTTP/1.1\r\n" +
        "HOST: 239.255.255.250:1900\r\n" +
        "MAN: \"ssdp:discover\"\r\n" +
        "MX: 1\r\n" +
        "ST: ${SsdpResponder.DIAL_ST}\r\n\r\n"

    /** A valid reply from [source] received on [lan], or null (AC-S11). */
    fun reply(data: ByteArray, length: Int, source: InetAddress, lan: LanAddress): DialLocation? {
        if (length > MAX_REPLY || source !is Inet4Address || !lan.contains(source)) return null
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(data, 0, length)).toString()
        } catch (_: CharacterCodingException) {
            return null
        }
        val lines = text.split("\r\n")
        if (lines.firstOrNull() != "HTTP/1.1 200 OK") return null
        val headers = headers(lines.drop(1).takeWhile { it.isNotEmpty() })
        if (headers["ST"] != SsdpResponder.DIAL_ST) return null
        val location = url(headers["LOCATION"] ?: return null) ?: return null
        return location.takeIf { it.address == source }
    }

    /** `http://<IPv4 literal>:<port><path>` with the §3.4 limits, or null. */
    fun url(value: String): DialLocation? {
        if (!value.startsWith("http://")) return null
        val rest = value.removePrefix("http://")
        val slash = rest.indexOf('/')
        if (slash <= 0) return null
        val authority = rest.substring(0, slash)
        val path = rest.substring(slash)
        if (path.length > MAX_PATH || !PathChars.matches(path) || ".." in path) return null
        val host = authority.substringBefore(':')
        val port = if (':' in authority) authority.substringAfter(':') else "80"
        val ip = ipv4(host) ?: return null
        val portNumber = port.takeIf { Port.matches(it) }?.toInt()?.takeIf { it in 1..65_535 } ?: return null
        return DialLocation(ip, portNumber, path)
    }

    private fun ipv4(host: String): Inet4Address? {
        val match = Ipv4.matchEntire(host) ?: return null
        val bytes = match.groupValues.drop(1).map { it.toInt() }
        if (bytes.any { it > 255 }) return null
        return InetAddress.getByAddress(bytes.map { it.toByte() }.toByteArray()) as Inet4Address
    }

    fun headers(lines: List<String>): Map<String, String> = lines.mapNotNull { line ->
        val colon = line.indexOf(':')
        if (colon <= 0) null else line.substring(0, colon).trim().uppercase() to line.substring(colon + 1).trim()
    }.toMap()

    /** False for any `<!DOCTYPE`, `<!ENTITY`, other `<!` declaration or processing instruction but the XML one. */
    fun safeXml(body: String): Boolean {
        val withoutDeclaration = body.trimStart('\uFEFF', ' ', '\t', '\r', '\n').let {
            if (it.startsWith("<?xml ") || it.startsWith("<?xml?")) it.substringAfter("?>", "") else it
        }
        if ("<?" in withoutDeclaration) return false
        // Comments are allowed; every other markup declaration (DOCTYPE, ENTITY, ELEMENT, CDATA tricks) is not.
        var index = withoutDeclaration.indexOf("<!")
        while (index >= 0) {
            if (!withoutDeclaration.startsWith("<!--", index)) return false
            val commentEnd = withoutDeclaration.indexOf("-->", index).takeIf { it >= 0 } ?: return false
            index = withoutDeclaration.indexOf("<!", commentEnd)
        }
        return true
    }

    /** Text of the first `<tag>…</tag>` (no attributes, no nesting), with the five predefined entities decoded. */
    fun tag(body: String, tag: String): String? {
        val start = body.indexOf("<$tag>").takeIf { it >= 0 } ?: return null
        val from = start + tag.length + 2
        val end = body.indexOf("</$tag>", from).takeIf { it >= 0 } ?: return null
        val raw = body.substring(from, end)
        if ('<' in raw || raw.length > MAX_NAME * 6) return null
        return raw.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")
            .replace("&amp;", "&")
    }
}
