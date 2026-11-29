// Tests use real dispatchers. detekt 1.23 resolves types with its Kotlin 2.0 frontend and misreads
// `?: return`, `synchronized` and inline suspend calls (false UnreachableCode/RedundantSuspendModifier).
@file:Suppress("InjectDispatcher", "RedundantSuspendModifier", "UnreachableCode")

package tv.telvy.player.mpv

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import tv.telvy.player.api.AudioPreference
import tv.telvy.player.api.PlaybackItem
import tv.telvy.player.api.PlaybackStatus
import tv.telvy.player.api.PlayerController
import tv.telvy.player.testing.PlayerControllerContract
import tv.telvy.player.testing.RecordedRequest
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

/**
 * AC-13 (+ AC-23 with `hwdec=no`): the shared player-api contract (AC-17…AC-23, AC-38) against the real libmpv, with
 * fixtures served through the `telvy://` bridge by a Ktor MockEngine on a stream host and a subtitle host. Real time:
 * monotonic clock, each test bounded by 30 s.
 */
class MpvPlayerControllerContractTest : PlayerControllerContract() {
    private val server = FixtureServer()
    private val renderers = mutableListOf<MpvRenderer>()

    private val log = java.util.concurrent.ConcurrentLinkedDeque<String>()

    override fun createController(): PlayerController = testController(server).also { controller ->
        controller.handle.logListener = { level, prefix, text ->
            log.addLast("$level [$prefix] $text")
            while (log.size > LOG_LINES) log.pollFirst()
        }
        // A headless software render context, so video is decoded and rendered like with a VideoSurface.
        renderers += controller.attachRenderer().also { it.setViewport(320, 180, fit = true) }
    }

    override fun playableItem(): PlaybackItem = FixtureServer.item()

    override fun itemWithRequestHeaders(): PlaybackItem =
        FixtureServer.item(FixtureServer.streams(headers = FixtureServer.ITEM_HEADERS))

    override fun recordedRequests(controller: PlayerController): List<RecordedRequest> =
        (controller as MpvPlayerController).requestLog.toList().map { (url, headers) -> RecordedRequest(url, headers) }

    override suspend fun induceFailure(controller: PlayerController) {
        server.mode = FixtureServer.Mode.Forbidden
        // Small fixtures are fully cached after load, so open a new stream: switching audio fetches from the host.
        val current = controller.state.value.current?.audioTrack
        val other = controller.state.value.tracks.audioTracks.first { it.id != current }
        controller.setAudio(AudioPreference.Track(other.id))
        withContext(Dispatchers.Default) {
            withTimeout(TIMEOUT) { controller.state.first { it.status == PlaybackStatus.Error } }
        }
        server.mode = FixtureServer.Mode.Ok
    }

    override fun runPlayerTest(body: suspend TestScope.() -> Unit): TestResult {
        requireRuntime()
        return runTest(StandardTestDispatcher(testScheduler), timeout = TIMEOUT) { body() }
    }

    override suspend fun awaitReady(controller: PlayerController) {
        withContext(Dispatchers.Default) {
            kotlinx.coroutines.withTimeoutOrNull(READY_TIMEOUT) {
                controller.state.first { it.status == PlaybackStatus.Ready }
            } ?: run {
                val file = java.io.File("build/mpv-test-logs/not-ready-${System.nanoTime()}.log")
                file.parentFile.mkdirs()
                file.writeText(log.joinToString("\n"))
                throw AssertionError("not Ready: ${controller.state.value}; mpv log: ${file.absolutePath}")
            }
        }
    }

    override suspend fun advancePlayback(controller: PlayerController, by: Duration) {
        withContext(Dispatchers.Default) { kotlinx.coroutines.delay(by) }
    }

    override fun now(): Duration = System.nanoTime().nanoseconds

    private companion object {
        val TIMEOUT = 30.seconds
        val READY_TIMEOUT = 15.seconds
        const val LOG_LINES = 400
    }
}
