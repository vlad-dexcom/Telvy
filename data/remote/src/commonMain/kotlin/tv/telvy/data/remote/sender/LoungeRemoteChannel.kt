package tv.telvy.data.remote.sender

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import tv.telvy.core.common.Log
import tv.telvy.data.remote.BindSession
import tv.telvy.data.remote.LoungeHttpException
import tv.telvy.data.remote.LoungeMessage
import tv.telvy.data.remote.LoungeProtocolException
import tv.telvy.data.remote.LoungeToken
import tv.telvy.data.remote.OutgoingMessage
import tv.telvy.data.remote.api.sender.LostReason
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The lounge token of the connected TV; [refresh] fetches one through `get_lounge_token_batch` (path R). */
internal interface SenderTokens {
    /** The token to bind with; refreshes first when it is within 1 h of its expiration (§3.3). */
    suspend fun current(): LoungeToken

    /** Exactly one `get_lounge_token_batch`; throws [LinkRevokedException] when it returns no token for the screen. */
    suspend fun refresh(): LoungeToken
}

/** The token batch had no token for the stored screen ID: the TV rotated its identity or forgot it (§3.3). */
internal class LinkRevokedException : Exception("Link revoked")

/** Events of a [LoungeRemoteChannel], delivered in order on the channel's coroutine. */
internal sealed interface ChannelEvent {
    /** A bind session opened (first time or after a reconnect). */
    data object Bound : ChannelEvent

    data class Reconnecting(val attempt: Int) : ChannelEvent

    class Message(val message: LoungeMessage) : ChannelEvent

    /** The channel gave up; [run] returns after this. */
    data class Lost(val reason: LostReason) : ChannelEvent
}

/**
 * The phone's bind channel to one TV's lounge (remote-sender §3.3): opens a session, long-polls, tracks `AID`/`RID`/
 * `ofs`, reconnects with backoff (1, 2, 4 … 60 s ± 20 %), opens a new session on `400`/`404`/`410`, refreshes the
 * token once on `401`/`403`, and is lost after [MAX_PROTOCOL_ERRORS] consecutive protocol errors or when the token
 * batch revokes the link. Logs only error classes, never URLs, bodies or identifiers.
 */
@Suppress("TooManyFunctions")
internal class LoungeRemoteChannel(
    private val api: LoungeRemoteApi,
    private val identity: SenderIdentity,
    private val tokens: SenderTokens,
    private val random: Random,
    private val onEvent: suspend (ChannelEvent) -> Unit,
) {
    private val sendMutex = Mutex()
    private var session: BindSession? = null
    private var token: LoungeToken? = null
    private var aid = -1L
    private var rid = random.nextLong(RID_START, RID_END)
    private var ofs = 0L
    private var pendingSid: String? = null
    private var pendingGsid: String? = null
    private val wakeups = Channel<Unit>(Channel.CONFLATED)
    private var attempt: Job? = null
    private var restart = false

    val isBound: Boolean get() = session != null

    /**
     * remote-sender §3.13: a background command found the channel unusable. Skips the current backoff, or drops a
     * bound session whose POST failed (a poll cut by Doze may hang until its timeout), and binds again at once.
     * Called on the sender's lane, like [run].
     */
    fun reconnectNow() {
        wakeups.trySend(Unit)
        if (session != null) {
            restart = true
            attempt?.cancel()
        }
    }

    /** Posts [messages] in the current session. False when there is none or the request failed. */
    suspend fun send(messages: List<OutgoingMessage>): Boolean = sendMutex.withLock {
        val current = session ?: return@withLock false
        val currentToken = token ?: return@withLock false
        try {
            api.send(identity, currentToken, current, rid++, aid, ofs, messages)
            if (session === current) ofs += messages.size
            true
        } catch (e: CancellationException) {
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            Log.d(TAG) { "Outgoing message failed: ${e::class.simpleName}" }
            false
        }
    }

    /** Best-effort `TYPE=terminate` of the current session (user disconnect). */
    suspend fun terminate() {
        sendMutex.withLock {
            val current = session ?: return@withLock
            val currentToken = token ?: return@withLock
            session = null
            try {
                api.terminate(identity, currentToken, current, rid++, aid)
            } catch (e: CancellationException) {
                throw e
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                Log.d(TAG) { "Terminate failed: ${e::class.simpleName}" }
            }
        }
    }

    /** Runs until cancelled, or returns after [ChannelEvent.Lost]. */
    @Suppress("CyclomaticComplexMethod", "LoopWithTooManyJumpStatements", "ReturnCount", "NestedBlockDepth")
    suspend fun run() {
        var protocolErrors = 0
        var failures = 0
        var refreshedAfterAuthError = false
        while (true) {
            wakeups.tryReceive()
            restart = false
            val outcome = try {
                coroutineScope {
                    val job = launch {
                        connectAndPoll(onHealthy = {
                            protocolErrors = 0
                            failures = 0
                            refreshedAfterAuthError = false
                        })
                    }
                    attempt = job
                    job.join()
                }
                if (restart) Outcome.Restart else Outcome.Reconnect
            } catch (e: CancellationException) {
                throw e
            } catch (_: LinkRevokedException) {
                Outcome.Revoked
            } catch (e: LoungeHttpException) {
                when (e.status) {
                    in SESSION_GONE -> Outcome.NewSession
                    in AUTH_ERRORS -> if (refreshedAfterAuthError) Outcome.Backoff else Outcome.RefreshToken
                    else -> Outcome.Backoff
                }
            } catch (_: LoungeProtocolException) {
                if (++protocolErrors >= MAX_PROTOCOL_ERRORS) Outcome.Protocol else Outcome.Backoff
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                Log.d(TAG) { "Bind failed: ${e::class.simpleName}" }
                Outcome.Backoff
            }
            attempt = null
            sendMutex.withLock { session = null }
            when (outcome) {
                Outcome.Revoked -> return onEvent(ChannelEvent.Lost(LostReason.LinkRevoked))
                Outcome.Protocol -> return onEvent(ChannelEvent.Lost(LostReason.Protocol))
                Outcome.Reconnect -> Unit
                Outcome.Restart -> onEvent(ChannelEvent.Reconnecting(1))
                Outcome.RefreshToken -> {
                    refreshedAfterAuthError = true
                    onEvent(ChannelEvent.Reconnecting(failures + 1))
                    if (!refreshToken()) return onEvent(ChannelEvent.Lost(LostReason.LinkRevoked))
                }
                Outcome.NewSession, Outcome.Backoff -> {
                    onEvent(ChannelEvent.Reconnecting(failures + 1))
                    withTimeoutOrNull(backoff(failures++)) { wakeups.receive() }
                }
            }
        }
    }

    /** False when the link was revoked. */
    private suspend fun refreshToken(): Boolean = try {
        token = tokens.refresh()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (_: LinkRevokedException) {
        false
    } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
        Log.d(TAG) { "Token refresh failed: ${e::class.simpleName}" }
        true
    }

    private suspend fun connectAndPoll(onHealthy: () -> Unit) {
        val currentToken = tokens.current().also { token = it }
        aid = -1
        pendingSid = null
        pendingGsid = null
        val initial = api.openBind(identity, currentToken, rid++)
        initial.forEach { if (it.name == "c" || it.name == "S") handleSession(it) }
        val opened = BindSession(
            pendingSid ?: throw LoungeProtocolException("No SID"),
            pendingGsid ?: throw LoungeProtocolException("No gsessionid"),
        )
        sendMutex.withLock {
            ofs = 0
            session = opened
        }
        onEvent(ChannelEvent.Bound)
        initial.forEach { handle(it) }
        while (true) {
            // The early (1 h before expiration) refresh is checked before every poll; a new token rebinds.
            if (tokens.current() !== currentToken) return
            api.poll(identity, currentToken, opened, aid) { chunk ->
                chunk.forEach { handle(it) }
                onHealthy()
            }
        }
    }

    private fun handleSession(message: LoungeMessage) {
        val value = (message.payload.firstOrNull() as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (value == null || !SessionValue.matches(value)) throw LoungeProtocolException("Invalid session value")
        if (message.name == "c") pendingSid = value else pendingGsid = value
        if (message.arrayId > aid) aid = message.arrayId
    }

    private suspend fun handle(message: LoungeMessage) {
        if (message.arrayId > aid) aid = message.arrayId
        when (message.name) {
            // Only the bind-open response sets the session; later `c`/`S` (relayable) are ignored.
            "c", "S", "noop" -> Unit
            else -> onEvent(ChannelEvent.Message(message))
        }
    }

    private fun backoff(attempt: Int): Duration {
        val base = (1L shl attempt.coerceIn(0, MAX_SHIFT)).seconds.coerceAtMost(MAX_BACKOFF)
        return base * (1.0 - JITTER + random.nextDouble() * 2 * JITTER)
    }

    private enum class Outcome { Revoked, Protocol, NewSession, RefreshToken, Backoff, Reconnect, Restart }

    companion object {
        const val MAX_PROTOCOL_ERRORS: Int = 5
        val MAX_BACKOFF: Duration = 60.seconds
        const val JITTER: Double = 0.2
        private const val MAX_SHIFT = 6
        private const val RID_START = 10_000L
        private const val RID_END = 90_000L
        private val SESSION_GONE = setOf(400, 404, 410)
        private val AUTH_ERRORS = setOf(401, 403)
        private val SessionValue = Regex("[A-Za-z0-9_-]{1,256}")
        private const val TAG = "RemoteSender"
    }
}
