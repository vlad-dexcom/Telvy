package tv.telvy.data.remote.sender

import tv.telvy.data.remote.InterfaceInfo
import tv.telvy.data.remote.LanAddress
import tv.telvy.data.remote.LanInterfaces
import tv.telvy.data.remote.testing.FakeDialScreen.Companion.reply
import java.net.InetAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** AC-S11 / AC-S12: pure reply, URL and XML checks. */
class DialParsingTest {
    private val lan: LanAddress = LanInterfaces.forTests(
        listOf(
            InterfaceInfo("en0", true, false, false, false, true, listOf(InetAddress.getByName("192.168.1.20") to 24))
        ),
    ).select().single()
    private val tvAddress = InetAddress.getByName("192.168.1.50")

    private fun parse(text: String, source: InetAddress = tvAddress) =
        text.toByteArray().let { DialParsing.reply(it, it.size, source, lan) }

    @Test
    fun senderAcS11ValidReplyIsAccepted() {
        val location = assertNotNull(parse(reply("http://192.168.1.50:8008/dd.xml")))
        assertEquals(tvAddress, location.address)
        assertEquals(8008, location.port)
        assertEquals("/dd.xml", location.path)
    }

    @Test
    fun senderAcS11InvalidRepliesAreIgnored() {
        listOf(
            reply("http://192.168.1.50:8008/dd.xml") + "X: " + "a".repeat(2100) + "\r\n\r\n", // > 2 KiB
            reply("http://192.168.1.50:8008/dd.xml", startLine = "HTTP/1.1 200  OK"),
            reply("http://192.168.1.50:8008/dd.xml", startLine = "NOTIFY * HTTP/1.1"),
            reply("http://192.168.1.50:8008/dd.xml", st = "urn:schemas-upnp-org:device:MediaRenderer:1"),
            reply("https://192.168.1.50:8008/dd.xml"),
            reply("ftp://192.168.1.50/dd.xml"),
            reply("http://tv.local:8008/dd.xml"),
            reply("http://[fe80::1]:8008/dd.xml"),
            reply("http://192.168.1.51:8008/dd.xml"), // host ≠ source
            reply("http://192.168.1.50:0/dd.xml"),
            reply("http://192.168.1.50:65536/dd.xml"),
            reply("http://192.168.1.50:8008/" + "a".repeat(300)),
            reply("http://192.168.1.50:8008/../etc"),
            reply("http://192.168.1.50@10.0.0.1:8008/dd.xml"),
            reply("http://192.168.1.300:8008/dd.xml"),
        ).forEach { assertNull(parse(it), it.lines().take(4).joinToString("|")) }
        // Source outside the interface subnet (and LOCATION equal to it).
        assertNull(parse(reply("http://10.0.0.5:8008/dd.xml"), InetAddress.getByName("10.0.0.5")))
        // Invalid UTF-8.
        val bytes = reply("http://192.168.1.50:8008/dd.xml").toByteArray() + byteArrayOf(0xC3.toByte(), 0x28)
        assertNull(DialParsing.reply(bytes, bytes.size, tvAddress, lan))
    }

    @Test
    fun senderAcS12XmlWithDtdOrEntitiesIsRejected() {
        assertTrue(DialParsing.safeXml("<?xml version=\"1.0\"?><root><!-- c --><a>b</a></root>"))
        listOf(
            "<!DOCTYPE root><root/>",
            "<?xml version=\"1.0\"?><!DOCTYPE r [<!ENTITY x SYSTEM \"file:///etc/passwd\">]><r>&x;</r>",
            "<root><!ENTITY x \"y\"></root>",
            "<?xml version=\"1.0\"?><?xml-stylesheet href=\"x\"?><root/>",
            "<root><![CDATA[x]]></root>",
            "<root><!-- unterminated",
        ).forEach { assertFalse(DialParsing.safeXml(it), it) }
        assertEquals("A & B", DialParsing.tag("<friendlyName>A &amp; B</friendlyName>", "friendlyName"))
        assertNull(DialParsing.tag("<friendlyName>A<b/></friendlyName>", "friendlyName"))
    }
}
