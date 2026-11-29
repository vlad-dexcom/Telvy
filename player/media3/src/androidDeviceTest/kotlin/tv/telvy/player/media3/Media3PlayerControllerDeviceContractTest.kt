package tv.telvy.player.media3

import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.runner.RunWith
import tv.telvy.player.api.PlaybackItem
import tv.telvy.player.api.PlaybackStatus
import tv.telvy.player.api.PlayerController
import tv.telvy.player.testing.PlayerControllerContract
import tv.telvy.player.testing.RecordedRequest
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Manual check §4.1 item 1: the AC-1 contract on a device or emulator with real decoders and the real clock, same
 * fixtures and fake upstream as the Robolectric run (`./gradlew :player:media3:connectedAndroidDeviceTest`).
 */
@RunWith(AndroidJUnit4::class)
class Media3PlayerControllerDeviceContractTest : PlayerControllerContract() {
    private val upstream = FakeUpstream().also(Media3Fixtures::install)
    private val requests = CopyOnWriteArrayList<RecordedRequest>()

    override fun createController(): PlayerController = Media3PlayerController(
        context = ApplicationProvider.getApplicationContext(),
        upstream = upstream,
        decoders = MediaCodecDecoderCapabilities(ApplicationProvider.getApplicationContext()),
        config = Media3Config(isTv = false),
        hooks = Media3Hooks(recorder = { url, headers -> requests += RecordedRequest(url, headers) }),
    )

    override fun playableItem(): PlaybackItem = Media3Fixtures.item()

    override fun itemWithRequestHeaders(): PlaybackItem {
        val redirected = Media3Fixtures.videoFiles.first()
        val original = Media3Fixtures.url(redirected.file, itag = 9_999)
        val target = Media3Fixtures.url(redirected.file, host = Media3Fixtures.REDIRECT_HOST)
        upstream.routes[original] = Route.Redirect(target)
        upstream.routes[target] = Route.Bytes(Media3Fixtures.resource(redirected.file))
        val video = Media3Fixtures.videoFiles.map {
            if (it == redirected) Media3Fixtures.video(it, url = original) else Media3Fixtures.video(it)
        }
        return Media3Fixtures.item(video = video, headers = Media3Fixtures.headers)
    }

    override fun recordedRequests(controller: PlayerController): List<RecordedRequest> = requests.toList()

    override suspend fun induceFailure(controller: PlayerController) {
        upstream.failing = true
        controller.setVideoQuality(checkNotNull(controller.state.value.preferences).quality)
        controller.state.first { it.status == PlaybackStatus.Error }
        upstream.failing = false
    }

    // Real time on the main thread: commands must run there, and delays are real.
    override fun runPlayerTest(body: suspend TestScope.() -> Unit): TestResult = runTest(timeout = 120.seconds) {
        val scope = this
        withContext(Dispatchers.Main) { scope.body() }
    }

    override suspend fun advancePlayback(controller: PlayerController, by: Duration) {
        withContext(Dispatchers.Main) { kotlinx.coroutines.delay(by + 100.milliseconds) }
    }

    override fun now(): Duration = SystemClock.elapsedRealtime().milliseconds
}
