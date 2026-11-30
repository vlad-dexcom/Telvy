package tv.telvy.data.remote

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.serialization.json.JsonPrimitive
import tv.telvy.core.common.Log
import tv.telvy.core.security.SecureStorageUnavailableException
import tv.telvy.data.remote.api.LoungeStatus
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** Supplies the lounge token; [refresh] fetches a new one (V1-validated) and stores it. */
internal interface TokenSource {
    suspend fun current(): LoungeToken

    suspend fun refresh(): LoungeToken
}

/** The screen ID or token failed V1: nothing was stored and the lounge goes Offline (AC-7). */
internal class InvalidCredentialException : Exception("Invalid lounge credential")

/**
 * The bind channel of one screen identity (§3.3): opens a session, long-polls, tracks `AID`/`RID`/`ofs`, reconnects
 * with backoff (1, 2, 4 … 60 s ± 20 %), goes [LoungeStatus.Offline] after [MAX_PROTOCOL_ERRORS] consecutive protocol
 * errors, and sends outgoing messages. Logs only error classes, never URLs, bodies or identifiers.
 */
@Suppress("LongParameterList", "TooManyFunctions")
internal class LoungeChannel(
    private val api: LoungeApi,
    private val identity: ScreenIdentity,
    private val tokens: TokenSource,
    private val random: Random,
    private val onStatus: (LoungeStatus) -> Unit,
    private val onSessionStart: suspend () -> Unit,
    /** `authoritative` = the message came in the bind-open response, which only the Lounge server writes (P1). */
    private val onMessage: suspend (message: LoungeMessage, authoritative: Boolean) -> Unit,
    /** Called once the bind-open response was processed, before the first poll. */
    private val onSessionOpened: suspend () -> Unit = {},
) {
    private val rebinds = Channel<Unit>(Channel.CONFLATED)
    private var rebindCooldown = false
    private val outgoing = Channel<List<OutgoingMessage>>(OUTGOING_BUFFER, BufferOverflow.DROP_OLDEST)
    private var session: BindSession? = null
    private var token: LoungeToken? = null
    private var aid = -1L
    private var rid = random.nextLong(RID_START, RID_END)
    private var ofs = 0L
    private var pendingSid: String? = null
    private var pendingGsid: String? = null

    /** Queues [messages] for the current session; dropped when no session is open. Never suspends. */
    fun send(messages: List<OutgoingMessage>) {
        if (messages.isNotEmpty()) outgoing.trySend(messages)
    }

    /**
     * Asks for a new bind session (P1): senders can relay `loungeStatus` / `remoteDisconnected`, so a member leaves
     * only through the `loungeStatus` of a bind-open response. Requests are coalesced; after a requested re-bind the
     * next one waits [REBIND_COOLDOWN]. Never suspends.
     */
    fun requestRebind() {
        rebinds.trySend(Unit)
    }

    /** Runs until cancelled, or returns when the lounge went Offline. */
    suspend fun run(): Unit = coroutineScope {
        val sender = launch { sendLoop() }
        bindLoop()
        sender.cancel()
    }

    @Suppress("LoopWithTooManyJumpStatements")
    private suspend fun sendLoop() {
        for (batch in outgoing) {
            val current = session ?: continue
            val currentToken = token ?: continue
            try {
                api.send(identity, currentToken, current, rid++, aid, ofs, batch)
                // A new session started meanwhile has its own ofs (reset in connectAndPoll).
                if (session === current) ofs += batch.size
            } catch (e: CancellationException) {
                throw e
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                Log.d(TAG) { "Outgoing message failed: ${e::class.simpleName}" }
            }
        }
    }

    @Suppress("CyclomaticComplexMethod", "LoopWithTooManyJumpStatements", "NestedBlockDepth")
    private suspend fun bindLoop() {
        var protocolErrors = 0
        var failures = 0
        var first = true
        var refreshedAfterAuthError = false
        while (true) {
            onStatus(if (first) LoungeStatus.Connecting else LoungeStatus.Reconnecting)
            first = false
            val outcome = try {
                connectAndPoll(onHealthy = {
                    protocolErrors = 0
                    failures = 0
                    refreshedAfterAuthError = false
                })
                // Normal return: the token was refreshed early; reconnect with it right away.
                Outcome.Reconnect
            } catch (e: CancellationException) {
                throw e
            } catch (e: SecureStorageUnavailableException) {
                throw e
            } catch (_: InvalidCredentialException) {
                Outcome.Offline
            } catch (e: LoungeHttpException) {
                when (e.status) {
                    in SESSION_GONE -> Outcome.NewSession
                    in AUTH_ERRORS -> if (refreshedAfterAuthError) Outcome.Backoff else Outcome.RefreshToken
                    else -> Outcome.Backoff
                }
            } catch (_: LoungeProtocolException) {
                if (++protocolErrors >= MAX_PROTOCOL_ERRORS) Outcome.Offline else Outcome.Backoff
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
                Log.d(TAG) { "Bind failed: ${e::class.simpleName}" }
                Outcome.Backoff
            }
            session = null
            if (outcome != Outcome.Offline) onStatus(LoungeStatus.Reconnecting)
            when (outcome) {
                Outcome.Offline -> {
                    onStatus(LoungeStatus.Offline)
                    return
                }
                // 400 Unknown SID / 404 / 410: a new bind session with the same screen ID and token (AC-12).
                Outcome.NewSession -> delay(backoff(failures++))
                Outcome.RefreshToken -> {
                    refreshedAfterAuthError = true
                    token = null
                    refreshToken()
                }
                Outcome.Backoff -> delay(backoff(failures++))
                Outcome.Reconnect -> Unit
            }
        }
    }

    @Suppress("ThrowsCount")
    private suspend fun refreshToken() {
        try {
            token = tokens.refresh()
        } catch (e: CancellationException) {
            throw e
        } catch (e: InvalidCredentialException) {
            throw e
        } catch (e: SecureStorageUnavailableException) {
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) {
            Log.d(TAG) { "Token refresh failed: ${e::class.simpleName}" }
        }
    }

    private suspend fun connectAndPoll(onHealthy: () -> Unit) {
        val currentToken = tokens.current().also { token = it }
        aid = -1
        ofs = 0
        pendingSid = null
        pendingGsid = null
        // This session's open response answers every re-bind request made so far.
        rebinds.tryReceive()
        val initial = api.openBind(identity, currentToken, rid++)
        onSessionStart()
        initial.forEach { handle(it, authoritative = true) }
        val opened = BindSession(
            pendingSid ?: throw LoungeProtocolException("No SID"),
            pendingGsid ?: throw LoungeProtocolException("No gsessionid"),
        )
        session = opened
        onStatus(LoungeStatus.Connected)
        onSessionOpened()
        val cooldown = rebindCooldown
        rebindCooldown = false
        val rebind = coroutineScope {
            val polling = async { pollLoop(currentToken, opened, onHealthy) }
            val requested = async {
                if (cooldown) delay(REBIND_COOLDOWN)
                rebinds.receive()
            }
            val result = select {
                polling.onAwait { false }
                requested.onAwait { true }
            }
            polling.cancel()
            requested.cancel()
            result
        }
        // Returning normally reconnects at once (Outcome.Reconnect).
        if (rebind) rebindCooldown = true
    }

    private suspend fun pollLoop(currentToken: LoungeToken, opened: BindSession, onHealthy: () -> Unit) {
        // Only a successfully processed poll chunk resets the error counters, so backoff keeps growing and
        // consecutive protocol errors are counted across reconnects (AC-11).
        while (true) {
            // The early (1 h before expiration) refresh happens before every poll, not only on reconnect.
            if (tokens.current() !== currentToken) return
            api.poll(identity, currentToken, opened, aid) { chunk ->
                chunk.forEach { handle(it, authoritative = false) }
                onHealthy()
            }
        }
    }

    private suspend fun handle(message: LoungeMessage, authoritative: Boolean) {
        when (message.name) {
            "c" -> if (authoritative) pendingSid = sessionValue(message)
            "S" -> if (authoritative) pendingGsid = sessionValue(message)
            "noop" -> Unit
            else -> onMessage(message, authoritative)
        }
        if (message.arrayId > aid) aid = message.arrayId
    }

    private fun sessionValue(message: LoungeMessage): String {
        val value = (message.payload.firstOrNull() as? JsonPrimitive)
            ?.takeIf { it.isString }?.content
        if (value == null || !SessionValue.matches(value)) throw LoungeProtocolException("Invalid session value")
        return value
    }

    private fun backoff(attempt: Int): Duration {
        val base = (1L shl attempt.coerceIn(0, MAX_SHIFT)).seconds.coerceAtMost(MAX_BACKOFF)
        return base * (1.0 - JITTER + random.nextDouble() * 2 * JITTER)
    }

    private enum class Outcome { Offline, NewSession, RefreshToken, Backoff, Reconnect }

    companion object {
        const val MAX_PROTOCOL_ERRORS: Int = 5
        val MAX_BACKOFF: Duration = 60.seconds
        const val JITTER: Double = 0.2
        private const val MAX_SHIFT = 6
        private const val OUTGOING_BUFFER = 16
        private const val RID_START = 10_000L
        private const val RID_END = 90_000L
        private val SESSION_GONE = setOf(400, 404, 410)
        private val AUTH_ERRORS = setOf(401, 403)
        private val SessionValue = Regex("[A-Za-z0-9_-]{1,256}")
        private const val TAG = "Remote"

        /** Minimum gap between two requested re-binds (P1). */
        val REBIND_COOLDOWN: Duration = 3.seconds
    }
}
