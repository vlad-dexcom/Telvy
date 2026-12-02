package tv.telvy.data.remote.testing

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockEngineConfig
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.ktor.http.parseUrlEncodedParameters
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.writeStringUtf8
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import tv.telvy.core.common.Redactor
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.decrementAndFetch
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days

/** One request seen by [FakeLoungeServer]. [toString] is redacted; the raw values are for assertions only. */
public data class RecordedLoungeRequest(
    val method: String,
    /** Path below `/api/lounge/`, e.g. `bc/bind`. */
    val path: String,
    val url: String,
    val query: Map<String, String>,
    val form: Map<String, String>,
    val headers: Map<String, List<String>>,
) {
    override fun toString(): String = "RecordedLoungeRequest($method $path ${Redactor.redact(query.toString())})"
}

/** One outgoing message the screen posted (`req<N>__sc` + fields). */
public data class OutgoingMessage(val name: String, val fields: Map<String, String>)

/**
 * In-process Lounge on a Ktor MockEngine (remote-control spec §3.10): scripted streaming bind responses, request
 * recording and fault injection. Pass the test [CoroutineDispatcher] so requests run in virtual time. Thread-safe
 * enough for tests (one lock around all state).
 */
@OptIn(ExperimentalAtomicApi::class)
@Suppress("TooManyFunctions")
public class FakeLoungeServer(private val clock: Clock, dispatcher: CoroutineDispatcher? = null) {
    private val lockFlag = AtomicInt(0)
    private val recorded = mutableListOf<RecordedLoungeRequest>()
    private val sent = mutableListOf<OutgoingMessage>()

    // Lounge members per screen ID: a new screen identity (Deny / Reset pairing) starts with an empty lounge.
    // One entry per remote bind session: the same ID may be in the lounge twice (P1).
    private val lounges = HashMap<String, MutableList<Map<String, String>>>()
    private val tokenScreens = HashMap<String, String>()
    private var currentScreen = ""

    // The screen's own lounge `device_id` (the bind `id`), listed in every loungeStatus like the real Lounge does.
    private var screenDeviceId = "screen"
    private val remotes: MutableList<Map<String, String>>
        get() = lounges.getOrPut(currentScreen) { mutableListOf() }
    private val failures = ArrayDeque<Int>()
    private val polls = AtomicInt(0)
    private var screenCounter = 0
    private var tokenCounter = 0
    private var sessionCounter = 0
    private var nextArrayId = 0L
    private var poll: Channel<String>? = null
    private val pending = mutableListOf<String>()
    private var sessionExpired = false
    private val revokedTokens = mutableSetOf<String>()
    private val seenTokens = mutableSetOf<String>()

    /** Body of the next link code (`get_pairing_code`). */
    public var issuedLinkCode: String = "123456789012"

    /** Overrides the next `generate_screen_id` body (V1 tests). */
    public var screenIdOverride: String? = null

    /** Overrides the next lounge token (V1 tests). */
    public var tokenOverride: String? = null

    /** When true, new bind sessions open without the initial `loungeStatus` (the screen must stay blocked). */
    public var omitLoungeStatusOnBind: Boolean = false

    /** Lifetime of issued lounge tokens. */
    public var tokenLifetime: Duration = 14.days

    public val requests: List<RecordedLoungeRequest> get() = locked { recorded.toList() }

    public val outgoing: List<OutgoingMessage> get() = locked { sent.toList() }

    /** Number of long polls currently open (a request in flight). */
    public val openPolls: Int get() = polls.load()

    public val engine: HttpClientEngine = MockEngine(
        MockEngineConfig().apply {
            dispatcher?.let { this.dispatcher = it }
            addHandler { request -> handle(request) }
        },
    )

    // ---- Remote side (remote-sender spec §3.10): the same lounges, seen by a sender (`device=REMOTE_CONTROL`). ----

    private class RemoteSession(
        val sid: String,
        val gsid: String,
        val screenId: String,
        val device: Map<String, String>,
    ) {
        var nextArrayId = 0L
        var poll: Channel<String>? = null
        val pending = mutableListOf<String>()
        var expired = false
    }

    private val remoteRecorded = mutableListOf<RecordedLoungeRequest>()
    private val remoteSentMessages = mutableListOf<OutgoingMessage>()
    private val remoteSessions = LinkedHashMap<String, RemoteSession>()
    private val codeScreens = HashMap<String, String>()
    private val screenNames = HashMap<String, String>()
    private val revokedScreens = mutableSetOf<String>()
    private val remoteFailures = ArrayDeque<Int>()
    private val remotePolls = AtomicInt(0)
    private var remoteSessionCounter = 0
    private var screenOnline = true
    private var everBoundScreen = false

    /** Name `get_screen` returns for screens registered without one. */
    public var defaultScreenName: String = "Telvy (macOS)"

    /** Every request of the remote side ([remoteEngine]); [RecordedLoungeRequest.toString] is redacted. */
    public val remoteRequests: List<RecordedLoungeRequest> get() = locked { remoteRecorded.toList() }

    /** Messages remotes posted (`req<N>__sc` + fields). */
    public val remoteOutgoing: List<OutgoingMessage> get() = locked { remoteSentMessages.toList() }

    /** Number of remote long polls currently open. */
    public val openRemotePolls: Int get() = remotePolls.load()

    /** The Lounge as a remote (a sender's HttpClient) sees it. */
    public val remoteEngine: HttpClientEngine = MockEngine(
        MockEngineConfig().apply {
            dispatcher?.let { this.dispatcher = it }
            addHandler { request -> handleRemote(request) }
        },
    )

    /** What `register_pairing_code` does: `get_screen` with [pairingCode] now returns [screenId]. */
    public fun registerScreenForPairingCode(screenId: String, pairingCode: String, name: String? = null) {
        locked {
            codeScreens[pairingCode] = screenId
            name?.let { screenNames[screenId] = it }
        }
    }

    /** A message from the screen to every bound remote (unattributed, as the Lounge relays it). */
    public fun screenSend(name: String, args: Map<String, String>) {
        val sessions = locked { remoteSessions.values.toList() }
        sessions.forEach { deliverRemote(it, name, if (args.isEmpty()) null else jsonArgs(args)) }
    }

    /** `get_screen_availability` answer and a `loungeStatus` / `loungeScreenDisconnected` to every remote. */
    public fun setScreenOnline(online: Boolean) {
        locked { screenOnline = online }
        locked { remoteSessions.values.toList() }.forEach {
            if (online) {
                deliverRemote(it, "loungeStatus", remoteLoungeStatus(it.screenId))
            } else {
                deliverRemote(it, "loungeScreenDisconnected", null)
            }
        }
    }

    /** The screen forgot / rotated: the token batch returns nothing for it, its tokens fail with `401`. */
    public fun revokeScreen(screenId: String) {
        locked {
            revokedScreens += screenId
            revokedTokens += tokenScreens.filterValues { it == screenId }.keys
        }
        endRemotePolls()
    }

    /** The next [times] remote-side requests fail with [status]. */
    public fun failNextRemote(status: Int, times: Int = 1) {
        locked { repeat(times) { remoteFailures.addLast(status) } }
    }

    /** Every open remote poll ends normally. */
    public fun endRemotePolls() {
        locked {
            remoteSessions.values.forEach {
                it.poll?.close()
                it.poll = null
            }
        }
    }

    /** Every remote session is unknown from now on (`400 Unknown SID`); open polls end. */
    public fun expireRemoteSessions() {
        locked { remoteSessions.values.forEach { it.expired = true } }
        endRemotePolls()
    }

    /** Sends raw framing to every open remote poll (AC-S20 framing limits). */
    public fun sendRawToRemotes(chunk: String) {
        locked { remoteSessions.values.toList() }.forEach { writeRemote(it, chunk) }
    }

    public fun connectRemote(id: String, name: String, kind: String = "REMOTE_CONTROL") {
        val device = mapOf("id" to id, "name" to name, "type" to kind, "app" to "android-phone-19.0")
        locked { remotes += device }
        deliver("remoteConnected", JsonObject(device.mapValues { JsonPrimitive(it.value) }))
    }

    public fun disconnectRemote(id: String) {
        val device = locked {
            remotes.lastOrNull { it["id"] == id }?.also { remotes.remove(it) }
        } ?: mapOf("id" to id)
        deliver("remoteDisconnected", JsonObject(device.mapValues { JsonPrimitive(it.value) }))
    }

    /** Delivers a `loungeStatus` with the current remotes (plus the screen itself, as the real Lounge does). */
    public fun sendLoungeStatus() {
        deliver("loungeStatus", loungeStatusArgs())
    }

    /** Delivered on the open bind stream (or on the next poll). */
    public fun sendCommand(name: String, args: Map<String, String>) {
        deliver(name, if (args.isEmpty()) null else JsonObject(args.mapValues { JsonPrimitive(it.value) }))
    }

    /** Malformed framing / oversized chunks: written verbatim to the open stream. */
    public fun sendRaw(chunk: String) {
        write(chunk)
    }

    /** The open poll ends normally (the screen polls again in the same session). */
    public fun endPoll() {
        locked { poll?.close().also { poll = null } }
    }

    /** Next poll → `400 Unknown SID`; the open poll ends. */
    public fun expireSession() {
        locked { sessionExpired = true }
        endPoll()
    }

    /** Every token seen so far becomes invalid: the next bind or poll → `401`. */
    public fun expireToken() {
        locked { revokedTokens += seenTokens }
        endPoll()
    }

    /** The next [times] requests fail with [status]. */
    public fun failNext(status: Int, times: Int = 1) {
        locked { repeat(times) { failures.addLast(status) } }
    }

    private fun deliver(name: String, args: JsonObject?) {
        val chunk = locked {
            val body = JsonArray(listOfNotNull(JsonPrimitive(name), args))
            val entry = JsonArray(listOf(JsonPrimitive(nextArrayId++), body))
            frame("[$entry]\n")
        }
        write(chunk)
    }

    private fun write(chunk: String) {
        locked {
            val open = poll
            if (open == null || open.trySend(chunk).isFailure) pending += chunk
        }
    }

    private fun loungeStatusArgs(): JsonObject {
        val (devices, own) = locked { remotes.toList() to screenDeviceId }
        val screen = JsonObject(mapOf("type" to JsonPrimitive("LOUNGE_SCREEN"), "id" to JsonPrimitive(own)))
        val list = JsonArray(
            listOf(screen) +
                devices.map { d -> JsonObject(d.mapValues { JsonPrimitive(it.value) }) },
        )
        return JsonObject(mapOf("devices" to JsonPrimitive(list.toString())))
    }

    @Suppress("CyclomaticComplexMethod", "ReturnCount")
    private suspend fun MockRequestHandleScope.handle(request: HttpRequestData): HttpResponseData {
        val record = record(request)
        locked { failures.removeFirstOrNull() }?.let { return text(HttpStatusCode.fromValue(it), "") }
        return when (record.path) {
            "pairing/generate_screen_id" -> text(HttpStatusCode.OK, nextScreenId())
            "pairing/get_lounge_token_batch" -> tokenBatch(record.form["screen_ids"].orEmpty())
            "pairing/get_pairing_code" -> {
                record.form["screen_id"]?.let {
                    registerScreenForPairingCode(
                        it,
                        issuedLinkCode,
                        record.form["screen_name"]
                    )
                }
                text(HttpStatusCode.OK, issuedLinkCode)
            }
            "pairing/register_pairing_code" -> {
                val screenId = record.form["screen_id"]
                val code = record.form["pairing_code"]
                if (screenId != null && code != null) {
                    registerScreenForPairingCode(
                        screenId,
                        code,
                        record.form["screen_name"]
                    )
                }
                text(HttpStatusCode.OK, "")
            }
            "bc/bind" -> when {
                record.method == "GET" -> openPoll(record, request)
                record.query["SID"] == null -> openSession(record)
                else -> {
                    val messages = parseOutgoing(record.form)
                    locked { sent += messages }
                    relayToRemotes(messages)
                    text(HttpStatusCode.OK, "8\n[0,-1,0]")
                }
            }
            else -> text(HttpStatusCode.NotFound, "")
        }
    }

    private fun MockRequestHandleScope.openSession(record: RecordedLoungeRequest): HttpResponseData {
        if (!authorized(record)) return text(HttpStatusCode.Unauthorized, "<HTML>Invalid lounge id token</HTML>")
        val previous = locked { currentScreen.takeIf { everBoundScreen } }
        locked {
            currentScreen = tokenScreens[record.query["loungeIdToken"]].orEmpty()
            screenDeviceId = record.query["id"].orEmpty()
            everBoundScreen = true
        }
        if (previous != null && previous != locked { currentScreen }) {
            // The screen left this lounge for another identity (Deny / Reset pairing): its remotes see it go.
            locked { remoteSessions.values.filter { it.screenId == previous } }
                .forEach { deliverRemote(it, "loungeScreenDisconnected", null) }
        }
        val status = loungeStatusArgs()
        val body = locked {
            sessionCounter++
            sessionExpired = false
            nextArrayId = 0
            pending.clear()
            val sid = "SIDSYNTH$sessionCounter"
            val gsid = "GSESSIONSYNTH$sessionCounter"
            frame("[[${nextArrayId++},[\"c\",\"$sid\",\"\",8]]\n]\n") +
                frame("[[${nextArrayId++},[\"S\",\"$gsid\"]]]\n") +
                if (omitLoungeStatusOnBind) "" else frame("[[${nextArrayId++},[\"loungeStatus\",$status]]]\n")
        }
        return text(HttpStatusCode.OK, body)
    }

    private fun authorized(record: RecordedLoungeRequest): Boolean {
        val token = record.query["loungeIdToken"] ?: return false
        return locked {
            seenTokens += token
            token !in revokedTokens
        }
    }

    @Suppress("ReturnCount")
    private fun MockRequestHandleScope.openPoll(
        record: RecordedLoungeRequest,
        request: HttpRequestData,
    ): HttpResponseData {
        if (!authorized(record)) return text(HttpStatusCode.Unauthorized, "<HTML>Invalid lounge id token</HTML>")
        val outbox = Channel<String>(Channel.UNLIMITED)
        locked {
            if (sessionExpired || record.query["SID"] != "SIDSYNTH$sessionCounter") {
                return text(HttpStatusCode.BadRequest, "Unknown SID")
            }
            poll?.close()
            poll = outbox
            pending.forEach { outbox.trySend(it) }
            pending.clear()
        }
        val body = ByteChannel(autoFlush = true)
        polls.incrementAndFetch()
        // The client cancelling or finishing the call ends the stream (no request stays in flight).
        request.executionContext.invokeOnCompletion { outbox.close() }
        CoroutineScope(Dispatchers.Unconfined + Job()).launch {
            try {
                for (chunk in outbox) body.writeStringUtf8(chunk)
            } finally {
                polls.decrementAndFetch()
                body.flushAndClose()
            }
        }
        return respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/plain; charset=utf-8"))
    }

    private fun MockRequestHandleScope.tokenBatch(screenId: String): HttpResponseData {
        if (locked { screenId in revokedScreens }) return text(HttpStatusCode.OK, """{"screens":[]}""")
        val token = locked {
            (tokenOverride ?: "AGdO5pSYNTHETICLOUNGETOKEN${++tokenCounter}xxxxxxxx").also {
                tokenOverride = null
                tokenScreens[it] = screenId
            }
        }
        val expiration = (clock.now() + tokenLifetime).toEpochMilliseconds()
        val json = """{"screens":[{"screenId":"$screenId","loungeToken":"$token","expiration":$expiration}]}"""
        return text(HttpStatusCode.OK, json)
    }

    private fun nextScreenId(): String = locked {
        (screenIdOverride ?: "synthscreen${++screenCounter}abcdefghij").also { screenIdOverride = null }
    }

    @Suppress("CyclomaticComplexMethod", "ReturnCount")
    private suspend fun MockRequestHandleScope.handleRemote(request: HttpRequestData): HttpResponseData {
        val record = parse(request)
        locked { remoteRecorded += record }
        locked { remoteFailures.removeFirstOrNull() }?.let { return text(HttpStatusCode.fromValue(it), "") }
        return when (record.path) {
            "pairing/get_screen" -> getScreen(record.form["pairing_code"].orEmpty())
            "pairing/get_lounge_token_batch" -> tokenBatch(record.form["screen_ids"].orEmpty())
            "pairing/get_screen_availability" -> availability(record.form["lounge_token"].orEmpty())
            "bc/bind" -> when {
                !authorized(record) -> text(HttpStatusCode.Unauthorized, "<HTML>Invalid lounge id token</HTML>")
                record.query["SID"] == null -> openRemoteSession(record)
                record.method == "GET" -> openRemotePoll(record, request)
                else -> remotePost(record)
            }
            else -> text(HttpStatusCode.NotFound, "")
        }
    }

    private fun MockRequestHandleScope.getScreen(code: String): HttpResponseData {
        val screenId = locked { codeScreens[code] } ?: return text(HttpStatusCode.NotFound, "")
        val token = locked {
            (tokenOverride ?: "AGdO5pSYNTHETICREMOTETOKEN${++tokenCounter}xxxxxxxx").also {
                tokenOverride = null
                tokenScreens[it] = screenId
            }
        }
        val name = locked { screenNames[screenId] } ?: defaultScreenName
        val expiration = (clock.now() + tokenLifetime).toEpochMilliseconds()
        val screen = JsonObject(
            mapOf(
                "screenId" to JsonPrimitive(screenId),
                "loungeToken" to JsonPrimitive(token),
                "name" to JsonPrimitive(name),
                "expiration" to JsonPrimitive(expiration),
                "accessType" to JsonPrimitive("permanent"),
            ),
        )
        return text(HttpStatusCode.OK, JsonObject(mapOf("screen" to screen)).toString())
    }

    private fun MockRequestHandleScope.availability(token: String): HttpResponseData {
        val screenId = locked { tokenScreens[token] }
        val status = if (screenId != null && isOnline(screenId)) "online" else "offline"
        return text(HttpStatusCode.OK, """{"screens":[{"loungeToken":"$token","status":"$status"}]}""")
    }

    private fun isOnline(screenId: String): Boolean = locked {
        screenOnline && screenId !in revokedScreens && (!everBoundScreen || currentScreen == screenId)
    }

    private fun MockRequestHandleScope.openRemoteSession(record: RecordedLoungeRequest): HttpResponseData {
        val screenId = locked { tokenScreens[record.query["loungeIdToken"]] }.orEmpty()
        val device = mapOf(
            "id" to record.query["id"].orEmpty(),
            "name" to record.query["name"].orEmpty(),
            "type" to record.query["device"].orEmpty(),
            "app" to record.query["app"].orEmpty(),
        )
        val session = locked {
            remoteSessionCounter++
            RemoteSession("RSIDSYNTH$remoteSessionCounter", "RGSESSIONSYNTH$remoteSessionCounter", screenId, device)
                .also {
                    remoteSessions[it.sid] = it
                    lounges.getOrPut(screenId) { mutableListOf() } += device
                }
        }
        val status = remoteLoungeStatus(screenId)
        val body = locked {
            frame("[[${session.nextArrayId++},[\"c\",\"${session.sid}\",\"\",8]]\n]\n") +
                frame("[[${session.nextArrayId++},[\"S\",\"${session.gsid}\"]]]\n") +
                frame("[[${session.nextArrayId++},[\"loungeStatus\",$status]]]\n")
        }
        if (locked { currentScreen == screenId }) deliver("remoteConnected", jsonArgs(device))
        return text(HttpStatusCode.OK, body)
    }

    @Suppress("ReturnCount")
    private fun MockRequestHandleScope.remotePost(record: RecordedLoungeRequest): HttpResponseData {
        val session = locked { remoteSessions[record.query["SID"]]?.takeIf { !it.expired } }
            ?: return text(HttpStatusCode.BadRequest, "Unknown SID")
        if (record.form["TYPE"] == "terminate") {
            locked {
                remoteSessions.remove(session.sid)
                session.poll?.close()
                lounges[session.screenId]?.remove(session.device)
            }
            if (locked { currentScreen == session.screenId }) {
                deliver("remoteDisconnected", jsonArgs(mapOf("id" to session.device["id"].orEmpty())))
            }
            return text(HttpStatusCode.OK, "")
        }
        val messages = parseOutgoing(record.form)
        locked { remoteSentMessages += messages }
        if (isOnline(session.screenId) && locked { currentScreen == session.screenId }) {
            messages.forEach { deliver(it.name, if (it.fields.isEmpty()) null else jsonArgs(it.fields)) }
        }
        return text(HttpStatusCode.OK, "8\n[0,-1,0]")
    }

    @Suppress("ReturnCount")
    private fun MockRequestHandleScope.openRemotePoll(
        record: RecordedLoungeRequest,
        request: HttpRequestData,
    ): HttpResponseData {
        val outbox = Channel<String>(Channel.UNLIMITED)
        locked {
            val session = remoteSessions[record.query["SID"]]
            if (session == null || session.expired) return text(HttpStatusCode.BadRequest, "Unknown SID")
            session.poll?.close()
            session.poll = outbox
            session.pending.forEach { outbox.trySend(it) }
            session.pending.clear()
        }
        val body = ByteChannel(autoFlush = true)
        remotePolls.incrementAndFetch()
        request.executionContext.invokeOnCompletion { outbox.close() }
        CoroutineScope(Dispatchers.Unconfined + Job()).launch {
            try {
                for (chunk in outbox) body.writeStringUtf8(chunk)
            } finally {
                remotePolls.decrementAndFetch()
                body.flushAndClose()
            }
        }
        return respond(body, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "text/plain; charset=utf-8"))
    }

    /** A screen's outgoing messages reach the remotes bound to its lounge. */
    private fun relayToRemotes(messages: List<OutgoingMessage>) {
        val sessions = locked { remoteSessions.values.filter { it.screenId == currentScreen } }
        sessions.forEach { s ->
            messages.forEach {
                deliverRemote(s, it.name, if (it.fields.isEmpty()) null else jsonArgs(it.fields))
            }
        }
    }

    private fun deliverRemote(session: RemoteSession, name: String, args: JsonObject?) {
        val chunk = locked {
            val body = JsonArray(listOfNotNull(JsonPrimitive(name), args))
            frame("[${JsonArray(listOf(JsonPrimitive(session.nextArrayId++), body))}]\n")
        }
        writeRemote(session, chunk)
    }

    private fun writeRemote(session: RemoteSession, chunk: String) {
        locked {
            val open = session.poll
            if (open == null || open.trySend(chunk).isFailure) session.pending += chunk
        }
    }

    /** What a remote sees: the screen (when online, with its lounge `device_id` and name) and every remote. */
    private fun remoteLoungeStatus(screenId: String): JsonObject {
        val online = isOnline(screenId)
        val (devices, own, name) = locked {
            Triple(lounges[screenId].orEmpty().toList(), screenDeviceId, screenNames[screenId] ?: defaultScreenName)
        }
        val screen = mapOf("type" to "LOUNGE_SCREEN", "id" to own, "name" to name)
        val list = (listOfNotNull(screen.takeIf { online }) + devices).map { jsonArgs(it) }
        return JsonObject(mapOf("devices" to JsonPrimitive(JsonArray(list).toString())))
    }

    private fun jsonArgs(args: Map<String, String>): JsonObject = JsonObject(args.mapValues { JsonPrimitive(it.value) })

    private fun record(request: HttpRequestData): RecordedLoungeRequest {
        val record = parse(request)
        locked { recorded += record }
        return record
    }

    private fun parse(request: HttpRequestData): RecordedLoungeRequest {
        val form = when (val body = request.body) {
            is TextContent -> body.text.parseUrlEncodedParameters()
            is OutgoingContent.ByteArrayContent -> body.bytes().decodeToString().parseUrlEncodedParameters()
            else -> null
        }
        val path = request.url.encodedPath.removePrefix("/api/lounge/")
        val record = RecordedLoungeRequest(
            method = request.method.value,
            path = path,
            url = request.url.toString(),
            query = request.url.parameters.entries().associate { it.key to it.value.first() },
            form = form?.entries()?.associate { it.key to it.value.first() }.orEmpty(),
            headers = request.headers.entries().associate { it.key to it.value },
        )
        return record
    }

    private fun MockRequestHandleScope.text(status: HttpStatusCode, body: String): HttpResponseData =
        respond(body, status, headersOf(HttpHeaders.ContentType, "text/plain; charset=utf-8"))

    /** Minimal non-reentrant lock usable from common code (test helper; never nested). */
    private inline fun <T> locked(block: () -> T): T {
        while (!lockFlag.compareAndSet(0, 1)) {
            // spin: critical sections are tiny and never suspend
        }
        try {
            return block()
        } finally {
            lockFlag.store(0)
        }
    }

    private companion object {
        fun frame(json: String): String = "${json.encodeToByteArray().size}\n$json"

        fun parseOutgoing(form: Map<String, String>): List<OutgoingMessage> {
            val count = form["count"]?.toIntOrNull() ?: 0
            return (0 until count).map { i ->
                val prefix = "req${i}_"
                OutgoingMessage(
                    name = form["${prefix}_sc"].orEmpty(),
                    fields = form.filterKeys { it.startsWith(prefix) && it != "${prefix}_sc" }
                        .mapKeys { it.key.removePrefix(prefix) },
                )
            }
        }
    }
}
