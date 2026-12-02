@file:Suppress("InjectDispatcher")
@file:OptIn(LoopbackForTestsOnly::class)

package tv.telvy.data.remote.sender

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import tv.telvy.data.remote.LanInterfaces
import tv.telvy.data.remote.LanSocketKind
import tv.telvy.data.remote.LanSocketObserver
import tv.telvy.data.remote.LanSockets
import tv.telvy.data.remote.LoopbackForTestsOnly
import tv.telvy.data.remote.RealDispatchers
import tv.telvy.data.remote.api.sender.DiscoveredScreen
import tv.telvy.data.remote.api.sender.DiscoveryState
import tv.telvy.data.remote.api.sender.ScreenKind
import tv.telvy.data.remote.testing.FakeDialScreen
import java.net.InetSocketAddress
import java.net.SocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** remote-sender §3.4 on real loopback sockets: the phone's DIAL client against a scriptable [FakeDialScreen]. */
@Suppress("TooManyFunctions")
class DialDiscoveryTest {
    private val sockets = CopyOnWriteArrayList<Pair<LanSocketKind, SocketAddress>>()
    private val tv = FakeDialScreen(friendlyName = "Living room")

    @AfterTest
    fun tearDown() {
        tv.close()
    }

    private fun discovery(window: Duration = 3.seconds) = DialDiscovery(
        dispatchers = RealDispatchers,
        interfaces = LanInterfaces.loopbackForTests(),
        networkChanges = kotlinx.coroutines.flow.emptyFlow(),
        socketObserver = LanSocketObserver { kind, address -> sockets += kind to address },
        clock = Clock.System,
        random = Random,
        searchWindow = window,
    )

    /** Runs one search window and returns the final list. */
    private fun search(
        discovery: DialDiscovery = discovery()
    ): List<DiscoveredScreen> = runBlocking(Dispatchers.Default) {
        withTimeout(20.seconds) {
            val last = discovery.discover().first { it is DiscoveryState.Found && !it.searching }
            (last as DiscoveryState.Found).screens
        }
    }

    @Test
    fun senderAcS9SocketsAreBoundToTheLanAddressWithTtl1() {
        val found = search()
        assertEquals(1, found.size)
        assertEquals("Living room", found.single().name)
        assertEquals(ScreenKind.Telvy, found.single().kind)
        val search = sockets.filter { it.first == LanSocketKind.SsdpSearch }
        val clients = sockets.filter { it.first == LanSocketKind.DialClient }
        assertEquals(1, search.size)
        assertEquals(2, clients.size, "device description + app check")
        (search + clients).forEach { (_, address) ->
            val local = (address as InetSocketAddress).address
            assertFalse(local.isAnyLocalAddress, "never the wildcard")
            assertEquals("127.0.0.1", local.hostAddress)
        }
        assertEquals(setOf(LanSocketKind.SsdpSearch, LanSocketKind.DialClient), sockets.map { it.first }.toSet())
        val lan = LanInterfaces.loopbackForTests().select().first()
        LanSockets(null).ssdpSearch(lan).use { assertEquals(1, it.multicastTtl) }
    }

    @Test
    fun senderAcS10MSearchIsSentThreeTimesAndTheWindowEnds() {
        val states = runBlocking(Dispatchers.Default) {
            withTimeout(20.seconds) {
                val all = mutableListOf<DiscoveryState>()
                discovery(window = 3.seconds).discover().takeWhile {
                    all += it
                    !(it is DiscoveryState.Found && !it.searching)
                }.toList()
                all
            }
        }
        assertEquals(DiscoveryState.Searching, states.first())
        assertTrue(states.any { it is DiscoveryState.Found && it.searching })
        assertEquals(3, tv.mSearches.size)
        tv.mSearches.forEach { assertEquals(DialParsing.mSearch, it) }
        assertEquals(
            "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 1\r\n" +
                "ST: urn:dial-multiscreen-org:service:dial:1\r\n\r\n",
            DialParsing.mSearch,
        )
    }

    @Test
    @Suppress("LanSocketApi")
    fun senderAcS10SocketsCloseWhenTheCollectorCancels() {
        val discovery = discovery(window = 30.seconds)
        runBlocking(Dispatchers.Default) {
            withTimeout(10.seconds) { discovery.discover().first { it is DiscoveryState.Found } }
        }
        val search = sockets.first { it.first == LanSocketKind.SsdpSearch }.second as InetSocketAddress
        // The port is free again: the search socket was closed.
        java.nio.channels.DatagramChannel.open().use { it.bind(search) }
    }

    @Test
    fun senderAcS11LocationsAreCappedAt16() {
        tv.ssdpReplies = { (1..20).map { FakeDialScreen.reply("http://127.0.0.1:${tv.port}/dd$it.xml") } }
        val found = search()
        assertEquals(16, found.size)
        assertEquals(16, tv.requests.count { it.requestLine.startsWith("GET /dd") })
    }

    @Test
    fun senderAcS11HostMustBeTheReplySource() {
        tv.ssdpReplies = { listOf(FakeDialScreen.reply("http://127.0.0.2:${tv.port}/dd.xml")) }
        assertEquals(emptyList(), search())
        assertTrue(tv.requests.isEmpty())
    }

    private fun skipped(configure: FakeDialScreen.() -> Unit, window: Duration = 3.seconds) {
        configure(tv)
        assertEquals(emptyList(), search(discovery(window)).map { it.name })
    }

    @Test
    fun senderAcS12DeviceDescriptionChecks() {
        val ok = { body: String ->
            FakeDialScreen.response(
                200,
                body,
                "Application-URL: http://127.0.0.1:${tv.port}/apps/"
            )
        }
        skipped({ description = { FakeDialScreen.response(200, descriptionXml()) } })
        skipped({
            description = {
                FakeDialScreen.response(200, descriptionXml(), "Application-URL: http://127.0.0.2:$port/apps/")
            }
        })
        skipped({
            description = {
                FakeDialScreen.response(200, descriptionXml(), "Application-URL: http://127.0.0.1:$port/other/")
            }
        })
        skipped({ description = { FakeDialScreen.response(302, "", "Location: http://192.168.1.1/") } })
        skipped({
            description = {
                "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n" +
                    "Application-URL: http://127.0.0.1:$port/apps/\r\n\r\n" +
                    "5\r\nhello\r\n0\r\n\r\n"
            }
        })
        skipped({ description = { ok(descriptionXml(extra = "<x>${"a".repeat(17 * 1024)}</x>")) } })
        skipped({
            description = {
                ok(
                    "<?xml version=\"1.0\"?><!DOCTYPE root [<!ENTITY x SYSTEM \"file:///etc/passwd\">]>" +
                        descriptionXml().substringAfter("?>"),
                )
            }
        })
        skipped({ description = { ok(descriptionXml(name = "&x;").replace("<root", "<!ENTITY x \"y\"><root")) } })
        skipped({ app = { FakeDialScreen.response(200, FakeDialScreen.APP_XML.replace("YouTube", "Netflix")) } })
        skipped({ app = { FakeDialScreen.response(404, "") } })
    }

    @Test
    fun senderAcS12SlowResponsesAreSkipped() {
        skipped({ responseDelayMs = 6_000 }, window = 9.seconds)
    }

    @Test
    fun senderAcS12NameIsSanitizedAndAdditionalDataIgnored() {
        tv.manufacturer = "Samsung"
        tv.friendlyName = "TV\u202E evil\u0000 &amp; more"
        tv.app = {
            FakeDialScreen.response(
                200,
                FakeDialScreen.APP_XML.replace(
                    "</service>",
                    "<additionalData><screenId>synthscreenADDITIONAL01</screenId></additionalData></service>",
                ),
            )
        }
        val found = search().single()
        assertEquals("TV evil & more", found.name)
        assertEquals(ScreenKind.YouTube, found.kind)
        assertFalse("synthscreenADDITIONAL01" in found.toString() + found.handle)
    }

    @Test
    fun senderAcS13LaunchBodyIsExactlyThePairingCode() {
        val discovery = discovery()
        val screen = search(discovery).single()
        val code = DefaultRemoteSender.pairingCode()
        assertEquals(DialLaunchOutcome.Launched, runBlocking { discovery.launch(screen, code) })
        val launch = tv.requests.single { it.requestLine.startsWith("POST") }
        assertEquals("POST /apps/YouTube HTTP/1.1", launch.requestLine)
        assertEquals("pairingCode=$code&theme=cl&v=2", launch.body)
        assertEquals("application/x-www-form-urlencoded", launch.header("Content-Type"))
        assertEquals("127.0.0.1:${tv.port}", launch.header("Host"))
        assertEquals("Telvy", launch.header("User-Agent"))
        listOf("Origin", "Cookie", "Authorization").forEach { assertEquals(null, launch.header(it), it) }
        assertTrue(UuidV4.matches(code))
        // A second launch to the same TV within 5 s: no request.
        assertEquals(
            DialLaunchOutcome.RateLimited,
            runBlocking { discovery.launch(screen, DefaultRemoteSender.pairingCode()) }
        )
        assertEquals(1, tv.requests.count { it.requestLine.startsWith("POST") })
        tv.launch = { FakeDialScreen.response(403, "") }
        Thread.sleep(5_100)
        assertEquals(
            DialLaunchOutcome.Failed,
            runBlocking { discovery.launch(screen, DefaultRemoteSender.pairingCode()) }
        )
    }

    @Test
    fun senderAcS13PairingCodesAreFreshUuidV4() {
        val codes = (1..50).map { DefaultRemoteSender.pairingCode() }
        assertEquals(50, codes.toSet().size)
        codes.forEach { assertTrue(UuidV4.matches(it), it) }
    }

    private companion object {
        val UuidV4 = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
    }
}
