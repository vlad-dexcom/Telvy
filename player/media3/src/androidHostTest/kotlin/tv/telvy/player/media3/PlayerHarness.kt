package tv.telvy.player.media3

import android.os.HandlerThread
import android.os.Looper
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.test.utils.FakeClock
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import org.robolectric.Shadows.shadowOf
import tv.telvy.player.api.DecoderCapabilities
import tv.telvy.player.api.PlaybackItem
import tv.telvy.player.api.PlaybackPreferences
import tv.telvy.player.api.SelectionResult
import tv.telvy.player.api.StreamSelector
import tv.telvy.player.testing.FakeDecoderCapabilities
import tv.telvy.player.testing.RecordedRequest
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Drives a real [Media3PlayerController] under Robolectric on virtual time (spec §7 decision 9): a looper pump started
 * in a test's backgroundScope advances the Media3 [FakeClock] and Robolectric's clock by 10 ms per 10 ms of
 * coroutine virtual time and idles the main and playback loopers. While a load is in flight (real loader threads),
 * the pump waits in real time without advancing virtual time, so I/O never races playback.
 */
internal class PlayerHarness(
    val config: Media3Config = Media3Config(isTv = false),
    val decoders: DecoderCapabilities = FakeDecoderCapabilities(),
) {
    val clock = FakeClock(0, false)
    val upstream = FakeUpstream().also(Media3Fixtures::install)
    val requests: MutableList<RecordedRequest> = CopyOnWriteArrayList()
    val manifests: MutableList<String> = CopyOnWriteArrayList()
    private val playbackThread = HandlerThread("TestPlayback").apply { start() }
    val playbackLooper: Looper = playbackThread.looper
    private val controllers = mutableListOf<Media3PlayerController>()

    @Volatile private var loadsInFlight = 0

    fun newController(
        context: android.content.Context = ApplicationProvider.getApplicationContext(),
        selector: (PlaybackItem, PlaybackPreferences, DecoderCapabilities) -> SelectionResult = StreamSelector::select,
    ): Media3PlayerController {
        val controller = Media3PlayerController(
            context = context,
            upstream = upstream,
            decoders = decoders,
            config = config,
            hooks = Media3Hooks(
                clock = clock,
                playbackLooper = playbackLooper,
                recorder = { url, headers -> requests += RecordedRequest(url, headers) },
                onManifest = { manifests += it },
                selector = selector,
            ),
        )
        controller.exoPlayer.addAnalyticsListener(LoadCounter())
        controllers += controller
        return controller
    }

    /** Fails the loaded item's next reads with an IOException until [heal] (AC-1 `induceFailure`). */
    fun fail() {
        upstream.failing = true
    }

    fun heal() {
        upstream.failing = false
    }

    fun startPump(scope: TestScope) {
        scope.backgroundScope.launch {
            while (true) {
                delay(STEP_MS)
                step(STEP_MS)
            }
        }
    }

    fun step(ms: Long) {
        clock.advanceTime(ms)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
        settle()
    }

    /** Idles the loopers until nothing is pending and no load is in flight (bounded in real time). */
    fun settle() {
        val deadline = System.nanoTime() + SETTLE_TIMEOUT_NS
        while (true) {
            if (playbackThread.isAlive) shadowOf(playbackLooper).idle()
            shadowOf(Looper.getMainLooper()).idle()
            val busy = loadsInFlight > 0 || upstream.openCount > 0 || controllers.any { it.isProbing }
            val pending = !shadowOf(Looper.getMainLooper()).isIdle ||
                (playbackThread.isAlive && !shadowOf(playbackLooper).isIdle)
            if (!busy && !pending) return
            if (System.nanoTime() > deadline) return
            if (busy) Thread.sleep(1)
        }
    }

    fun release() {
        controllers.forEach { if (!it.isReleased) it.release() }
        playbackThread.quitSafely()
    }

    private inner class LoadCounter : AnalyticsListener {
        override fun onLoadStarted(
            eventTime: AnalyticsListener.EventTime,
            loadEventInfo: LoadEventInfo,
            mediaLoadData: MediaLoadData,
            retryCount: Int,
        ) {
            loadsInFlight++
        }

        override fun onLoadCompleted(
            eventTime: AnalyticsListener.EventTime,
            loadEventInfo: LoadEventInfo,
            mediaLoadData: MediaLoadData,
        ) {
            loadsInFlight--
        }

        override fun onLoadCanceled(
            eventTime: AnalyticsListener.EventTime,
            loadEventInfo: LoadEventInfo,
            mediaLoadData: MediaLoadData,
        ) {
            loadsInFlight--
        }

        override fun onLoadError(
            eventTime: AnalyticsListener.EventTime,
            loadEventInfo: LoadEventInfo,
            mediaLoadData: MediaLoadData,
            error: IOException,
            wasCanceled: Boolean,
        ) {
            loadsInFlight--
        }
    }

    private companion object {
        const val STEP_MS = 10L
        const val SETTLE_TIMEOUT_NS = 5_000_000_000L
    }
}
