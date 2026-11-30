@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package tv.telvy.data.remote

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import tv.telvy.core.security.getString
import tv.telvy.core.testing.InMemorySecureStorage
import tv.telvy.data.remote.api.DiscoveryStatus
import tv.telvy.data.remote.testing.LanTestHarness
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CompletableFuture
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Clock

class DialHttpServerTest {
    private val loopback = InetAddress.getByName("127.0.0.1") as Inet4Address

    /** Runs [block] on a real thread while pumping the test dispatcher (the Lounge fake runs in virtual time). */
    private fun <T> RemoteEnv.io(block: () -> T): T {
        val future = CompletableFuture.supplyAsync(block)
        while (!future.isDone) {
            settle()
            Thread.sleep(2)
        }
        return future.get()
    }

    private fun noCors(reply: HttpReply) {
        assertTrue(reply.headers.keys.none { it.startsWith("access-control-allow") }, reply.raw)
        assertEquals("close", reply.headers["connection"])
        assertEquals("no-store", reply.headers["cache-control"])
    }

    @Test
    fun ac36ListenerIsOnTheLanAddressWithAnOsAssignedPort() = withHarness { harness ->
        val address = assertNotNull(harness.httpAddress)
        assertEquals(loopback, address.address)
        assertTrue(address.port in 1..65535)
        assertEquals(DiscoveryStatus.Advertising, harness.status)
        harness.sockets.forEach { socket ->
            val local = socket.localAddress as InetSocketAddress
            assertFalse(local.address.isAnyLocalAddress, "$socket")
        }
    }

    @Test
    fun ac36PeersOutsideTheSubnetAreClosedWithoutAResponse() {
        // The server only accepts 10.0.0.0/24 peers while it listens on loopback: our 127.0.0.1 client is outside.
        val lan = LanInterfaces.forTests(
            listOf(InterfaceInfo("en0", true, false, false, false, true, listOf(InetAddress.getByName("10.0.0.1") to 24))),
        ).select()
        val listener = LanSockets(null).httpListener(loopback)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val server = DialHttpServer(DialDevice("Telvy", LanTestHarness.UDN), lan, Dispatchers.IO, Clock.System) {
            DialLaunchResult.Created
        }
        scope.launch { server.serve(this, listener, lan.single()) }
        try {
            val reply = rawHttp(InetSocketAddress(loopback, listener.localPort), "GET /dd.xml HTTP/1.1\r\n\r\n")
            assertEquals("", reply.raw)
        } finally {
            listener.close()
            scope.cancel()
        }
    }

    @Test
    fun ac38DescriptionsCarryNoLoungeSecrets() = runTest {
        val harness = LanTestHarness(RealDispatchers)
        val storage = InMemorySecureStorage()
        withRemote(RemoteEnv(this, storage = storage, discovery = harness.discovery)) {
            io { waitFor { harness.httpAddress != null } }
            val address = assertNotNull(harness.httpAddress)
            val dd = io { get(address, "/dd.xml") }
            assertEquals(200, dd.status)
            assertEquals("http://${hostOf(address)}/apps/", dd.headers["application-url"])
            assertTrue("<friendlyName>Telvy (macOS)</friendlyName>" in dd.body)
            assertTrue("urn:dial-multiscreen-org:device:dial:1" in dd.body)
            assertTrue(storage.getString(RemoteStore.DIAL_UDN)!! in dd.body)
            val app = io { get(address, "/apps/YouTube") }
            assertEquals(200, app.status)
            assertTrue("<name>YouTube</name>" in app.body && "allowStop=\"false\"" in app.body)
            assertFalse("additionalData" in app.body)
            val secrets = listOf(
                storage.getString(RemoteStore.SCREEN_ID)!!,
                storage.getString(RemoteStore.DEVICE_ID)!!,
                "AGdO5pSYNTHETIC",
            )
            listOf(dd, app, io { get(address, "/apps/YouTube/run") }).forEach { reply ->
                noCors(reply)
                secrets.forEach { assertFalse(it in reply.raw, "leaked $it") }
            }
        }
    }

    @Test
    fun ac39LaunchRegistersThePairingCodeWithStrictChecks() = runTest {
        val harness = LanTestHarness(RealDispatchers)
        withRemote(RemoteEnv(this, discovery = harness.discovery)) {
            io { waitFor { harness.httpAddress != null } }
            val address = assertNotNull(harness.httpAddress)
            val code = "a1b2c3d4-e5f6-4789-9abc-def012345678"
            val created = io { post(address, "pairingCode=$code&theme=cl&dialLaunch=watch") }
            assertEquals(201, created.status, created.raw)
            assertEquals("http://${hostOf(address)}/apps/YouTube/run", created.headers["location"])
            val registrations = server.requests.filter { it.path == "pairing/register_pairing_code" }
            assertEquals(1, registrations.size)
            assertEquals(code, registrations.single().form["pairing_code"])
            // A second valid POST within 5 s.
            assertEquals(429, io { post(address, "pairingCode=$code") }.status)
            // Invalid code: 400 and no request.
            assertEquals(400, io { post(address, "pairingCode=bad!code") }.status)
            assertEquals(400, io { post(address, "theme=cl") }.status)
            assertEquals(1, count("pairing/register_pairing_code"))
            // DNS rebinding, CSRF and preflight.
            assertEquals(403, io { post(address, "pairingCode=$code", host = "evil.example:80") }.status)
            assertEquals(403, io { get(address, "/dd.xml", host = "localhost:${address.port}") }.status)
            assertEquals(403, io { post(address, "pairingCode=$code", extra = "Origin: https://evil.example\r\n") }.status)
            val options = io { rawHttp(address, "OPTIONS /apps/YouTube HTTP/1.1\r\nHost: ${hostOf(address)}\r\n\r\n") }
            assertEquals(403, options.status)
            listOf(created, options).forEach(::noCors)
            assertEquals(1, count("pairing/register_pairing_code"))
            // A successful launch alone does not unblock commands.
            server.connectRemote("phone-1", "Phone")
            settle()
            assertTrue(running.commandsBlocked)
            assertEquals(1, requests.size)
        }
    }

    @Test
    fun ac39AllowListedOriginsAreAccepted() = withHarness { harness ->
        val address = assertNotNull(harness.httpAddress)
        DialHttpServer.AllowedOrigins.forEachIndexed { i, origin ->
            if (i > 0) Thread.sleep(5_100)
            val reply = post(address, "pairingCode=abcdefgh-$i", extra = "Origin: $origin\r\n")
            assertEquals(201, reply.status, origin)
        }
    }

    @Test
    fun ac40OversizedAndMalformedRequestsAreClosedAndTheServerKeepsServing() = withHarness { harness ->
        val address = assertNotNull(harness.httpAddress)
        val host = "Host: ${hostOf(address)}\r\n"
        val longLine = rawHttp(address, "GET /" + "a".repeat(1100) + " HTTP/1.1\r\n$host\r\n")
        assertTrue((longLine.status ?: 400) >= 400)
        assertEquals(431, rawHttp(address, "GET /dd.xml HTTP/1.1\r\n$host" + "X-A: ${"b".repeat(8300)}\r\n\r\n").status)
        assertEquals(431, rawHttp(address, "GET /dd.xml HTTP/1.1\r\n$host" + (1..33).joinToString("") { "X-$it: v\r\n" } + "\r\n").status)
        assertEquals(413, rawHttp(address, "POST /apps/YouTube HTTP/1.1\r\n${host}Content-Length: 5000\r\n\r\n").status)
        assertEquals(411, rawHttp(address, "POST /apps/YouTube HTTP/1.1\r\n$host\r\npairingCode=abcdefgh").status)
        assertEquals(400, rawHttp(address, "POST /apps/YouTube HTTP/1.1\r\n${host}Transfer-Encoding: chunked\r\n\r\n").status)
        assertEquals(417, rawHttp(address, "POST /apps/YouTube HTTP/1.1\r\n${host}Content-Length: 4\r\nExpect: 100-continue\r\n\r\n").status)
        assertEquals(200, get(address, "/dd.xml").status)
    }

    @Test
    fun ac40SlowClientsAreCutAfterFiveSecondsAndConcurrencyIsCapped() = withHarness { harness ->
        val address = assertNotNull(harness.httpAddress)
        val slow = Socket(address.address, address.port)
        val started = System.currentTimeMillis()
        val dripper = Thread {
            try {
                "GET /dd.xml HTTP/1.1\r\n".forEach {
                    slow.getOutputStream().write(it.code)
                    Thread.sleep(1_000)
                }
            } catch (_: Exception) {
                // Closed by the server.
            }
        }
        dripper.start()
        slow.soTimeout = 10_000
        readAll(slow)
        val elapsed = System.currentTimeMillis() - started
        assertTrue(elapsed in 4_500..7_000, "closed after $elapsed ms")
        dripper.interrupt()
        slow.close()
        // Four idle connections occupy every slot; the fifth is closed immediately.
        val idle = (1..4).map { Socket(address.address, address.port) }
        Thread.sleep(200)
        val fifth = Socket(address.address, address.port)
        fifth.soTimeout = 2_000
        val t0 = System.currentTimeMillis()
        assertEquals(-1, fifth.getInputStream().read())
        assertTrue(System.currentTimeMillis() - t0 < 1_000)
        (idle + fifth).forEach { it.close() }
        Thread.sleep(300)
        assertEquals(200, get(address, "/dd.xml").status)
    }

    @Test
    fun ac40PerSourceRateLimit() = withHarness { harness ->
        val address = assertNotNull(harness.httpAddress)
        val statuses = (1..20).map { get(address, "/dd.xml").status }
        assertEquals(List(10) { 200 }, statuses.take(10))
        assertTrue(statuses.drop(10).all { it == 429 }, "$statuses")
    }
}
