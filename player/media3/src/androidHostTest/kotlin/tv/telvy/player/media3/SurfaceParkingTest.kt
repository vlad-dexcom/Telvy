package tv.telvy.player.media3

import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.media3.common.Player
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import tv.telvy.player.api.PlaybackPreferences
import tv.telvy.player.api.PlaybackStatus
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * A stopped activity (TV standby) destroys the video surface. The player then pauses and releases its decoders: on a
 * Philips/MediaTek TV, decoding with a hardware decoder kept across DDR standby rebooted the TV (kernel
 * `miup_hit_panic`). The item and position are kept; a new surface or play() prepares again.
 */
@RunWith(AndroidJUnit4::class)
class SurfaceParkingTest {
    @get:Rule
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    private val prefs = PlaybackPreferences(allowSoftwareDecoding = true)

    private fun SurfaceView.callbacks(): List<SurfaceHolder.Callback> =
        shadowOf(this).fakeSurfaceHolder.callbacks.toList()

    @Test
    fun destroyedSurfaceReleasesDecodersAndANewSurfacePreparesAtThePausedPosition() = runWithPlayer { h ->
        val controller = h.newController()
        val view = SurfaceView(ApplicationProvider.getApplicationContext())
        controller.setVideoSurfaceView(view)
        controller.load(Media3Fixtures.item(), prefs, 3.seconds, playWhenReady = false)
        controller.awaitStatus(PlaybackStatus.Ready)
        assertEquals(Player.STATE_READY, controller.exoPlayer.playbackState)

        view.callbacks().forEach { it.surfaceDestroyed(view.holder) }
        assertEquals(Player.STATE_IDLE, controller.exoPlayer.playbackState, "decoders released")
        assertEquals(3.seconds, controller.progress.value.position)
        assertFalse(controller.state.value.playWhenReady)

        view.callbacks().forEach { it.surfaceCreated(view.holder) }
        controller.awaitStatus(PlaybackStatus.Ready)
        assertFalse(controller.state.value.playWhenReady, "still paused")
        assertEquals(3.seconds, controller.progress.value.position)

        controller.play()
        controller.state.first { it.isPlaying }
    }

    @Test
    fun playingIsPausedAndPlayPreparesAgainWithoutASurface() = runWithPlayer { h ->
        val controller = h.newController()
        val view = SurfaceView(ApplicationProvider.getApplicationContext())
        controller.setVideoSurfaceView(view)
        controller.load(Media3Fixtures.item(), prefs, playWhenReady = true)
        controller.state.first { it.isPlaying }

        view.callbacks().forEach { it.surfaceDestroyed(view.holder) }
        assertEquals(Player.STATE_IDLE, controller.exoPlayer.playbackState)
        assertFalse(controller.state.value.playWhenReady)

        controller.play()
        controller.state.first { it.isPlaying }
        assertTrue(controller.exoPlayer.playbackState == Player.STATE_READY)
    }
}
