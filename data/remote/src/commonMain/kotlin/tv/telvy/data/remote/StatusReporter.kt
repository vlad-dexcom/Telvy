package tv.telvy.data.remote

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import tv.telvy.data.remote.api.RemotePlayState
import tv.telvy.data.remote.api.RemotePlaybackStatus
import tv.telvy.data.remote.api.RemoteQueue
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * Outgoing state (§3.3): `nowPlaying` / `onStateChange` / `onVolumeChanged` / `onHasPreviousNextChanged` on every
 * change, coalesced to ≤ 4/s, plus `onStateChange` every 5 s while playing. Only the fields listed in §3.3 are sent.
 */
internal class StatusReporter(
    private val hub: DefaultRemotePlaybackHub,
    private val clock: Clock,
    private val send: (List<OutgoingMessage>) -> Unit,
) {
    @Volatile
    private var latest: Snapshot = Snapshot(null, null)
    private var reported: Snapshot? = null
    private var reportedAt: Instant = Instant.DISTANT_PAST

    private class Snapshot(val status: RemotePlaybackStatus?, val queue: RemoteQueue?)

    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun run(): Unit = coroutineScope {
        launch {
            while (true) {
                delay(POSITION_INTERVAL)
                val status = latest.status
                if (status?.state == RemotePlayState.Playing && clock.now() - reportedAt >= POSITION_INTERVAL) {
                    report(listOf(stateChange(status)))
                }
            }
        }
        hub.target.flatMapLatest { it?.status ?: flowOf(null) }
            .combine(hub.queue) { status, queue -> Snapshot(status, queue) }
            .conflate()
            .collect { snapshot ->
                latest = snapshot
                val messages = changes(reported, snapshot)
                if (messages.isNotEmpty()) {
                    report(messages)
                    delay(COALESCE)
                }
                reported = snapshot
            }
    }

    /** `getNowPlaying` answer from the last status. */
    fun nowPlaying(): List<OutgoingMessage> = listOf(nowPlaying(latest))

    /** `getVolume` answer from the last status. */
    fun volume(): List<OutgoingMessage> = listOfNotNull(latest.status?.let(::volumeChanged))

    private fun report(messages: List<OutgoingMessage>) {
        reportedAt = clock.now()
        send(messages)
    }

    private fun changes(old: Snapshot?, new: Snapshot): List<OutgoingMessage> {
        val o = old?.status
        val n = new.status
        val messages = mutableListOf<OutgoingMessage>()
        when {
            old == null || o?.videoId != n?.videoId -> messages += nowPlaying(new)
            n != null && (o?.state != n.state || o.duration != n.duration || jumped(o, n)) -> messages += stateChange(n)
        }
        if (n != null && (o?.volume != n.volume || o.muted != n.muted)) messages += volumeChanged(n)
        val q = new.queue
        if (old == null || old.queue?.previous() != q?.previous() || old.queue?.next() != q?.next()) {
            messages += OutgoingMessage(
                "onHasPreviousNextChanged",
                mapOf("hasPrevious" to (q?.previous() != null).toString(), "hasNext" to (q?.next() != null).toString()),
            )
        }
        return messages
    }

    /** A seek: the position moved by more than [SEEK_THRESHOLD] relative to where playback should be. */
    private fun jumped(old: RemotePlaybackStatus, new: RemotePlaybackStatus): Boolean {
        val elapsed = if (old.state == RemotePlayState.Playing) clock.now() - reportedAt else Duration.ZERO
        val expected = old.position + elapsed.coerceIn(Duration.ZERO, POSITION_INTERVAL * 2)
        return (new.position - expected).absoluteValue > SEEK_THRESHOLD
    }

    private fun nowPlaying(snapshot: Snapshot): OutgoingMessage {
        val s = snapshot.status
        val queue = snapshot.queue?.takeIf { s?.videoId != null && it.current == s.videoId }
        return OutgoingMessage(
            "nowPlaying",
            mapOf(
                "videoId" to (s?.videoId?.value ?: ""),
                "currentTime" to seconds(s?.position),
                "duration" to seconds(s?.duration),
                "state" to stateCode(s?.takeIf { it.videoId != null }?.state ?: RemotePlayState.Idle),
                "listId" to (queue?.playlistId?.value ?: ""),
                "currentIndex" to (queue?.currentIndex?.toString() ?: ""),
                "loadedTime" to seconds(s?.buffered),
            ),
        )
    }

    private fun stateChange(s: RemotePlaybackStatus) = OutgoingMessage(
        "onStateChange",
        mapOf(
            "currentTime" to seconds(s.position),
            "duration" to seconds(s.duration),
            "state" to stateCode(s.state),
            "loadedTime" to seconds(s.buffered),
        ),
    )

    private fun volumeChanged(s: RemotePlaybackStatus) = OutgoingMessage(
        "onVolumeChanged",
        mapOf("volume" to s.volume.coerceIn(0, MAX_VOLUME).toString(), "muted" to s.muted.toString()),
    )

    companion object {
        val POSITION_INTERVAL: Duration = 5.seconds
        val COALESCE: Duration = 250.milliseconds
        private val SEEK_THRESHOLD = 2.seconds
        private const val MAX_VOLUME = 100
        private const val MS_PER_SECOND = 1000
        private const val MS_DIGITS = 3

        /** §3.3 state codes. */
        fun stateCode(state: RemotePlayState): String = when (state) {
            RemotePlayState.Unstarted -> "-1"
            RemotePlayState.Ended, RemotePlayState.Idle -> "0"
            RemotePlayState.Playing -> "1"
            RemotePlayState.Paused -> "2"
            RemotePlayState.Buffering -> "3"
        }

        /** Decimal seconds with millisecond precision, e.g. `12.345`. */
        fun seconds(duration: Duration?): String {
            val ms = duration?.inWholeMilliseconds?.coerceAtLeast(0) ?: 0
            val fraction = (ms % MS_PER_SECOND).toString().padStart(MS_DIGITS, '0')
            return "${ms / MS_PER_SECOND}.$fraction"
        }
    }
}
