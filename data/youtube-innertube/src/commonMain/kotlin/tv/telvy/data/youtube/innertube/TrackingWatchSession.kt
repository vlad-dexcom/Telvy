package tv.telvy.data.youtube.innertube

import io.ktor.http.URLBuilder
import io.ktor.http.Url
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.model.VideoId
import tv.telvy.core.security.Crypto
import tv.telvy.data.youtube.api.WatchSession
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

/** Runs [block] as the pinned account of a session (lifecycle steps 2–4); see InnerTubeAuthenticatedYouTube. */
internal typealias PinnedCall = suspend (
    name: String,
    block: suspend AccountScope.() -> AppResult<Unit>
) -> AppResult<Unit>

/**
 * §3.3 "Watch history writes". One playback ping on the first `onProgress(isPlaying = true)`, then watch-time pings
 * at most every [interval] while playing, plus an immediate ping on pause, seek and finish (`final=1`).
 * A failed ping keeps the open segment, so the next ping covers the cumulative watched time. Calls are serialised.
 */
@Suppress("LongParameterList")
internal class TrackingWatchSession(
    override val video: VideoId,
    private val playbackUrl: Url,
    private val watchtimeUrl: Url,
    private val length: Duration?,
    private val interval: Duration,
    private val clock: Clock,
    /** Whether the session's account is still the active one (checked by every call, step 6). */
    private val accountActive: () -> Boolean,
    private val pinned: PinnedCall,
) : WatchSession {
    private val mutex = Mutex()
    private val cpn: String = newCpn()
    private var playbackSent = false
    private var playing = false
    private var finished = false

    /** Start of the watched segment not yet reported; null when nothing is pending. */
    private var segmentStart: Duration? = null
    private var lastPing: Instant? = null

    /** Whether the last [send] got a 2xx from the server, even if the call then failed the account check. */
    private var delivered = false

    override suspend fun onProgress(position: Duration, isPlaying: Boolean): AppResult<Unit> = mutex.withLock {
        when {
            finished -> ok
            !accountActive() -> notSignedIn()
            isPlaying -> playing(position)
            playing -> {
                // Pause transition: report the segment up to here immediately (if playback was ever reported).
                playing = false
                if (playbackSent) watchtime(position, state = "paused") else ok
            }
            else -> ok
        }
    }

    override suspend fun onSeek(from: Duration, to: Duration): AppResult<Unit> = mutex.withLock {
        if (finished) return@withLock ok
        if (!accountActive()) return@withLock notSignedIn()
        val result = if (playbackSent) watchtime(from, state = if (playing) "playing" else "paused") else ok
        // The next segment starts at the seek target whatever the result: a segment never spans a seek (if this ping
        // failed, its watched time is lost rather than reported across the gap). Paused segments start on resume.
        segmentStart = if (playing) to else null
        result
    }

    override suspend fun finish(position: Duration): AppResult<Unit> = mutex.withLock {
        if (finished) return@withLock ok
        if (!accountActive()) return@withLock notSignedIn()
        if (!playbackSent) {
            finished = true
            return@withLock ok
        }
        val result = watchtime(position, state = "paused", final = true)
        // A switched account keeps the session open but silent; any attempted send ends it.
        if (delivered || result !is AppResult.Failure || result.error !is AppError.AuthRequired) finished = true
        result
    }

    @Suppress("ReturnCount")
    private suspend fun playing(position: Duration): AppResult<Unit> {
        playing = true
        if (segmentStart == null) segmentStart = position
        // Attempts (not only successes) are throttled, so a failing host is not pinged on every player tick.
        val last = lastPing
        if (last != null && clock.now() - last < interval) return ok
        if (!playbackSent) {
            lastPing = clock.now()
            val result = send("playback", playbackUrl, listOf("cmt" to seconds(position)))
            if (delivered) playbackSent = true
            return result
        }
        return watchtime(position, state = "playing")
    }

    /**
     * Reports [segmentStart]..[position]; on success the next segment starts at [position], on failure the open
     * segment is kept so the next ping carries the cumulative watched time.
     */
    private suspend fun watchtime(position: Duration, state: String, final: Boolean = false): AppResult<Unit> {
        val start = segmentStart ?: position
        val params = buildList {
            add("cmt" to seconds(position))
            add("st" to seconds(start))
            add("et" to seconds(position))
            add("state" to state)
            if (final) add("final" to "1")
        }
        lastPing = clock.now()
        val result = send("watchtime", watchtimeUrl, params)
        // Advance whenever the ping reached the server (also if its result was discarded after an account switch),
        // so a segment is never reported twice.
        if (delivered) segmentStart = if (playing && !final) position else null
        return result
    }

    private suspend fun send(name: String, base: Url, params: List<Pair<String, String>>): AppResult<Unit> {
        val url = URLBuilder(base).apply {
            parameters["ver"] = "2"
            parameters["cpn"] = cpn
            parameters["c"] = TvClient.NAME
            parameters["cver"] = TvClient.Player.VERSION
            length?.let { parameters["len"] = seconds(it) }
            params.forEach { (key, value) -> parameters[key] = value }
        }.build()
        delivered = false
        val result = pinned("stats/$name") {
            ping(url, "stats/$name").also { delivered = it is AppResult.Success }
        }
        if (result is AppResult.Failure) Log.w(TAG) { "stats/$name ping failed: ${result.error::class.simpleName}" }
        return result
    }

    private companion object {
        val ok = AppResult.Success(Unit)
        const val CPN_LENGTH = 16
        const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        const val SIX_BITS = 0x3F
        const val MILLIS = 1000
        const val MILLIS_DIGITS = 3

        /** 16 characters of `[A-Za-z0-9_-]`; 256 is a multiple of 64, so `byte & 63` is uniform. */
        fun newCpn(): String =
            Crypto.randomBytes(CPN_LENGTH).map { ALPHABET[it.toInt() and SIX_BITS] }.joinToString("")

        /** Seconds with millisecond precision, e.g. `12.345`. */
        fun seconds(duration: Duration): String {
            val ms = duration.inWholeMilliseconds.coerceAtLeast(0)
            return "${ms / MILLIS}.${(ms % MILLIS).toString().padStart(MILLIS_DIGITS, '0')}"
        }
    }
}
