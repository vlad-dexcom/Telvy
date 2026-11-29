package tv.telvy.player.media3

import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Rule
import org.junit.runner.RunWith
import tv.telvy.player.api.PlaybackItem
import tv.telvy.player.api.PlaybackStatus
import tv.telvy.player.api.PlayerController
import tv.telvy.player.testing.PlayerControllerContract
import tv.telvy.player.testing.RecordedRequest
import kotlin.test.assertTrue

/**
 * AC-1: the shared player-api contract (AC-17…AC-23, AC-38) against a real [Media3PlayerController] under Robolectric,
 * offline (AC-2), on virtual time.
 */
@RunWith(AndroidJUnit4::class)
class Media3PlayerControllerContractTest : PlayerControllerContract() {
    @get:Rule
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    private val harness = PlayerHarness()

    @After
    fun tearDown() {
        harness.release()
        // AC-2: nothing outside the fixture routes was ever requested.
        assertTrue(harness.upstream.unknown.isEmpty(), "unknown URLs requested: ${harness.upstream.unknown.size}")
    }

    override fun createController(): PlayerController = harness.newController()

    override fun playableItem(): PlaybackItem = Media3Fixtures.item()

    override fun itemWithRequestHeaders(): PlaybackItem {
        // One stream (VP9 240p) redirects from the stream host to a second googlevideo-like host.
        val redirected = Media3Fixtures.videoFiles.first()
        val original = Media3Fixtures.url(redirected.file, itag = 9_999)
        val target = Media3Fixtures.url(redirected.file, host = Media3Fixtures.REDIRECT_HOST)
        harness.upstream.routes[original] = Route.Redirect(target)
        harness.upstream.routes[target] = Route.Bytes(Media3Fixtures.resource(redirected.file))
        val video = Media3Fixtures.videoFiles.map {
            if (it == redirected) Media3Fixtures.video(it, url = original) else Media3Fixtures.video(it)
        }
        return Media3Fixtures.item(video = video, headers = Media3Fixtures.headers)
    }

    override fun recordedRequests(controller: PlayerController): List<RecordedRequest> = harness.requests.toList()

    override suspend fun induceFailure(controller: PlayerController) {
        harness.fail()
        // Every fixture is buffered already; a re-selection rebuilds the source so the next reads hit the failure.
        val prefs = checkNotNull(controller.state.value.preferences)
        controller.setVideoQuality(prefs.quality)
        controller.state.first { it.status == PlaybackStatus.Error }
        harness.heal()
    }

    override fun runPlayerTest(body: suspend TestScope.() -> Unit): TestResult =
        runTest(StandardTestDispatcher(testScheduler)) {
            harness.startPump(this)
            body()
        }
}
