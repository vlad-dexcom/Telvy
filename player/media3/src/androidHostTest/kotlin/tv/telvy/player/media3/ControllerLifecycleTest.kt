package tv.telvy.player.media3

import androidx.media3.common.util.Log
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.util.ReflectionHelpers
import tv.telvy.player.api.AudioPreference
import tv.telvy.player.api.CodecPreference
import tv.telvy.player.api.PlaybackPreferences
import tv.telvy.player.api.PlaybackProgress
import tv.telvy.player.api.PlaybackStatus
import tv.telvy.player.api.SubtitlePreference
import tv.telvy.player.api.VideoQualityPreference
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** AC-21 (logging), AC-22 (threading and release). */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class ControllerLifecycleTest {
    @get:Rule
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    @Test
    fun ac21Media3LoggingIsOffUnlessVerbose() = runWithPlayer { h ->
        Log.setLogLevel(Log.LOG_LEVEL_ALL)
        h.newController()
        assertEquals(Log.LOG_LEVEL_OFF, Log.getLogLevel())
        PlayerHarness(Media3Config(isTv = false, verboseLogging = true)).apply {
            newController()
            assertEquals(Log.LOG_LEVEL_ALL, Log.getLogLevel())
            release()
        }
        Log.setLogLevel(Log.LOG_LEVEL_OFF)
    }

    @Test
    fun ac22CommandsFromABackgroundThreadThrow() = runWithPlayer { h ->
        val controller = h.newController()
        val prefs = PlaybackPreferences(allowSoftwareDecoding = true)
        val commands: List<() -> Unit> = listOf(
            { controller.load(Media3Fixtures.item(), prefs) },
            { controller.play() },
            { controller.pause() },
            { controller.seekTo(1.seconds) },
            { controller.seekBy(1.seconds) },
            { controller.stop() },
            { controller.release() },
            { controller.setSpeed(1f) },
            { controller.setVolume(1f) },
            { controller.setVideoQuality(VideoQualityPreference.Auto()) },
            { controller.setCodecPreference(CodecPreference.Auto) },
            { controller.setAudio(AudioPreference.Default) },
            { controller.setSubtitles(SubtitlePreference.Off) },
        )
        commands.forEachIndexed { i, command ->
            var error: Throwable? = null
            thread { error = runCatching(command).exceptionOrNull() }.join()
            assertTrue(error is IllegalStateException, "command #$i: $error")
        }
        assertTrue(!controller.isReleased)
    }

    @Test
    fun ac22ReleaseFreesThePlayerAndSessionAndStopsProgress() = runWithPlayer { h ->
        val controller = h.newController()
        val session = Media3MediaSession(ApplicationProvider.getApplicationContext(), controller, null)
        controller.load(Media3Fixtures.item(), PlaybackPreferences(allowSoftwareDecoding = true), playWhenReady = true)
        controller.awaitStatus(PlaybackStatus.Ready)
        delay(1.seconds)
        val updates = mutableListOf<PlaybackProgress>()
        backgroundScope.launch(
            UnconfinedTestDispatcher(testScheduler)
        ) { controller.progress.collect { updates += it } }
        controller.release()
        val afterRelease = updates.size
        delay(3.seconds)
        assertEquals(afterRelease, updates.size, "progress after release")
        assertTrue(controller.exoPlayer.isReleased)
        assertTrue(ReflectionHelpers.callInstanceMethod<Boolean>(session.session, "isReleased"))
        assertEquals(PlaybackStatus.Idle, controller.state.value.status)
        session.close() // idempotent after the controller released it
    }
}
