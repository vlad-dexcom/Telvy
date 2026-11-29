package tv.telvy.player.media3

import android.view.Window
import androidx.activity.ComponentActivity
import androidx.media3.common.C
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import tv.telvy.core.model.VideoCodec
import tv.telvy.player.api.AfrSettings
import tv.telvy.player.api.AutoFrameRate
import tv.telvy.player.api.CodecPreference
import tv.telvy.player.api.DisplayMode
import tv.telvy.player.api.PlaybackPreferences
import tv.telvy.player.api.PlaybackStatus
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** AC-14…AC-16: refresh-rate switching through preferredDisplayModeId. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class FrameRateControllerTest {
    @get:Rule
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    private val tvModes = listOf(
        DisplayShadows.mode(1, 1920, 1080, 60f),
        DisplayShadows.mode(2, 1920, 1080, 59.94f),
        DisplayShadows.mode(3, 1920, 1080, 50f),
        DisplayShadows.mode(4, 1920, 1080, 23.976f),
    )
    private val tv = Media3Config(isTv = true)

    private fun window(): Window = Robolectric.buildActivity(ComponentActivity::class.java).setup().get().window

    private fun tvDisplay() = DisplayShadows.setModes(tvModes, activeId = 1)

    @Test
    fun ac14MapsModesAndReportsSupportOnlyOnTvWithSeveralRates() {
        tvDisplay()
        val window = window()
        DisplayFrameRateController(window, tv).use { controller ->
            assertEquals(
                listOf(
                    DisplayMode(1, 1920, 1080, 60f),
                    DisplayMode(2, 1920, 1080, 59.94f),
                    DisplayMode(3, 1920, 1080, 50f),
                    DisplayMode(4, 1920, 1080, 23.976f),
                ),
                controller.supportedModes.value,
            )
            assertEquals(DisplayMode(1, 1920, 1080, 60f), controller.currentMode.value)
            assertTrue(controller.isSupported)
        }
        DisplayFrameRateController(window, Media3Config(isTv = false)).use { assertFalse(it.isSupported) }
        // One refresh rate at the current resolution (other rates only at another resolution).
        DisplayShadows.setModes(
            listOf(DisplayShadows.mode(1, 1920, 1080, 60f), DisplayShadows.mode(2, 3840, 2160, 30f)),
            1
        )
        DisplayFrameRateController(window, tv).use { assertFalse(it.isSupported) }
    }

    @Test
    fun ac15SwitchWaitsForTheDisplayAndTimesOut() = runTest {
        tvDisplay()
        val window = window()
        val controller = DisplayFrameRateController(window, tv)
        val switched = async { controller.switchTo(DisplayMode(3, 1920, 1080, 50f)) }
        runCurrent()
        assertEquals(3, window.attributes.preferredDisplayModeId)
        assertFalse(switched.isCompleted)
        DisplayShadows.setActiveMode(3)
        runCurrent()
        assertTrue(switched.await())
        assertEquals(3, controller.currentMode.value?.id)

        val ignored = async { controller.switchTo(DisplayMode(4, 1920, 1080, 23.976f)) }
        runCurrent()
        advanceTimeBy(4_999.milliseconds)
        assertFalse(ignored.isCompleted)
        advanceTimeBy(2.milliseconds)
        assertFalse(ignored.await())
        controller.close()
    }

    @Test
    fun ac15RestoreSetsTheOriginalModeOnceAndCloseUnregisters() = runTest {
        tvDisplay()
        val window = window()
        val controller = DisplayFrameRateController(window, tv)
        controller.restore()
        assertEquals(0, window.attributes.preferredDisplayModeId, "no-op without a switch")
        listOf(3, 4).forEach { id ->
            val result = async { controller.switchTo(controller.supportedModes.value.first { it.id == id }) }
            runCurrent()
            DisplayShadows.setActiveMode(id)
            runCurrent()
            assertTrue(result.await())
        }
        controller.restore()
        assertEquals(1, window.attributes.preferredDisplayModeId)
        // Forgotten after the first restore: a second one changes nothing.
        window.attributes = window.attributes.apply { preferredDisplayModeId = 4 }
        controller.restore()
        assertEquals(4, window.attributes.preferredDisplayModeId)

        controller.close()
        DisplayShadows.setActiveMode(2)
        assertEquals(4, controller.currentMode.value?.id, "no updates after close")
    }

    @Test
    fun ac16AutoFrameRateSwitchesTo50HzFor25FpsAndRestoresOnRelease() = runWithPlayer(PlayerHarness(tv)) { h ->
        tvDisplay()
        val window = window()
        val display = DisplayFrameRateController(window, tv)
        val requested = mutableListOf<Int>()
        // The simulated TV applies whatever mode the window prefers.
        backgroundScope.launch {
            while (true) {
                val preferred = window.attributes.preferredDisplayModeId
                if (preferred != 0 && preferred != display.currentMode.value?.id) {
                    requested += preferred
                    DisplayShadows.setActiveMode(preferred)
                }
                delay(10.milliseconds)
            }
        }
        val player = h.newController()
        assertEquals(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF, player.exoPlayer.videoChangeFrameRateStrategy)
        val afr = AutoFrameRate(player, display, MutableStateFlow(AfrSettings(enabled = true)), backgroundScope)
        // Robolectric's codecs are software-only, which the TV guard withholds for VP9/AV1: play the H.264 fixture.
        val prefs = PlaybackPreferences(allowSoftwareDecoding = true, codec = CodecPreference.Prefer(VideoCodec.H264))
        player.load(Media3Fixtures.item(), prefs, playWhenReady = true)
        player.awaitStatus(PlaybackStatus.Ready)
        display.currentMode.first { it?.refreshRate == 50f }
        delay(2.seconds)
        assertEquals(listOf(3), requested, "switched to 50 Hz exactly once")
        player.release()
        display.currentMode.first { it?.id == 1 }
        assertEquals(listOf(3, 1), requested)
        afr.close()
        display.close()
    }
}
