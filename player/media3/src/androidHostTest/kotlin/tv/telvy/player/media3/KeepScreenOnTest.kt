package tv.telvy.player.media3

import android.view.SurfaceView
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import tv.telvy.player.api.PlaybackPreferences
import tv.telvy.player.api.PlaybackStatus
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The video view keeps the display awake only while playback is intended (no TV screensaver mid-video). */
@RunWith(AndroidJUnit4::class)
class KeepScreenOnTest {
    @get:Rule
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    private val prefs = PlaybackPreferences(allowSoftwareDecoding = true)

    @Test
    fun surfaceKeepsScreenOnWhilePlayingAndLetsItSleepOtherwise() = runWithPlayer { h ->
        val controller = h.newController()
        val view = SurfaceView(ApplicationProvider.getApplicationContext())
        controller.setVideoSurfaceView(view)
        assertFalse(view.keepScreenOn, "idle")

        controller.load(Media3Fixtures.item(), prefs, playWhenReady = true)
        assertTrue(view.keepScreenOn, "loading with play intent")
        controller.awaitStatus(PlaybackStatus.Ready)
        assertTrue(view.keepScreenOn, "playing")

        controller.pause()
        controller.state.first { !it.playWhenReady }
        assertFalse(view.keepScreenOn, "paused")

        controller.play()
        controller.state.first { it.isPlaying }
        assertTrue(view.keepScreenOn, "resumed")

        controller.stop()
        assertFalse(view.keepScreenOn, "stopped")

        controller.load(Media3Fixtures.item(), prefs, playWhenReady = true)
        controller.awaitStatus(PlaybackStatus.Ready)
        val replacement = SurfaceView(ApplicationProvider.getApplicationContext())
        controller.setVideoSurfaceView(replacement)
        assertFalse(view.keepScreenOn, "replaced view")
        assertTrue(replacement.keepScreenOn, "new view while playing")

        controller.release()
        assertFalse(replacement.keepScreenOn, "released")
        controller.clearVideoSurfaceView(replacement)
        assertFalse(replacement.keepScreenOn, "detached")
    }

    @Test
    fun detachedSurfaceStopsKeepingScreenOn() = runWithPlayer { h ->
        val controller = h.newController()
        val view = SurfaceView(ApplicationProvider.getApplicationContext())
        controller.setVideoSurfaceView(view)
        controller.load(Media3Fixtures.item(), prefs, playWhenReady = true)
        controller.awaitStatus(PlaybackStatus.Ready)
        assertTrue(view.keepScreenOn)
        controller.clearVideoSurfaceView(view)
        assertFalse(view.keepScreenOn)
        controller.pause()
        controller.play()
        controller.state.first { it.isPlaying }
        assertFalse(view.keepScreenOn, "a detached view is no longer updated")
    }
}
