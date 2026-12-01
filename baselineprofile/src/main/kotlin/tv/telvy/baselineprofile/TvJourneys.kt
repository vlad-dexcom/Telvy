package tv.telvy.baselineprofile

import android.view.KeyEvent
import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until

/** App under test: the producer plugin passes the target's application ID (foss: `tv.telvy.foss`). */
internal val targetPackage: String =
    InstrumentationRegistry.getArguments().getString("targetAppId") ?: "tv.telvy.foss"

private const val StartTimeoutMs = 20_000L
private const val HomeSettleMs = 1_500L
private const val ContentWaitMs = 8_000L
private const val KeyGapMs = 350L
private const val ScreenWaitMs = 2_500L
private const val PlaybackWaitMs = 8_000L
private const val CardsAcross = 8
private const val RowsDown = 8
private const val DrawerItems = 3
private const val ResultsAcross = 4
private const val ResultsDown = 4
private const val OverlayToggles = 3
private const val OverlayControls = 3

/** A public VOD (Big Buck Bunny, Blender Foundation): DASH playback, SponsorBlock and resume paths. */
private const val VodId = "aqz-KE-bpKQ"

/**
 * TV journeys driven by the D-pad, as a user moves through the app (tv-performance §3.2). Every key batch first
 * checks that Telvy is in the foreground, so a journey that leaves the app fails instead of pressing keys in the
 * system UI.
 */
internal class TvJourneys(private val scope: MacrobenchmarkScope) {
    private val device = scope.device

    /** Cold start to Home, then waits for the first content. */
    fun startToHome() {
        // The HOME key is delivered asynchronously: without the wait, a slow launcher can come up after the app
        // has started and cover it.
        scope.pressHome(HomeSettleMs)
        scope.startActivityAndWait()
        device.wait(Until.hasObject(By.pkg(targetPackage).depth(0)), StartTimeoutMs)
        Thread.sleep(ContentWaitMs)
        requireForeground()
    }

    /** Down one row (initial focus is the first card of the first row), across cards and back, down the rows and up. */
    fun browseHome() {
        keys(KeyEvent.KEYCODE_DPAD_DOWN, 1)
        keys(KeyEvent.KEYCODE_DPAD_RIGHT, CardsAcross)
        keys(KeyEvent.KEYCODE_DPAD_LEFT, CardsAcross)
        keys(KeyEvent.KEYCODE_DPAD_DOWN, RowsDown)
        keys(KeyEvent.KEYCODE_DPAD_UP, RowsDown)
    }

    /** Opens the navigation drawer from the first column, moves through it and closes it. */
    fun useDrawer() {
        keys(KeyEvent.KEYCODE_DPAD_LEFT, 1)
        keys(KeyEvent.KEYCODE_DPAD_DOWN, DrawerItems)
        keys(KeyEvent.KEYCODE_DPAD_UP, DrawerItems)
        keys(KeyEvent.KEYCODE_DPAD_RIGHT, 1)
    }

    /** Drawer → Search, types a query, submits it and moves through the results. */
    fun search() {
        keys(KeyEvent.KEYCODE_DPAD_LEFT, 1)
        keys(KeyEvent.KEYCODE_DPAD_DOWN, 1)
        keys(KeyEvent.KEYCODE_DPAD_CENTER, 1)
        Thread.sleep(ScreenWaitMs)
        requireForeground()
        device.executeShellCommand("input text blender")
        keys(KeyEvent.KEYCODE_ENTER, 1)
        Thread.sleep(ScreenWaitMs)
        if (device.executeShellCommand("dumpsys input_method").contains("mInputShown=true")) {
            keys(KeyEvent.KEYCODE_BACK, 1)
        }
        keys(KeyEvent.KEYCODE_DPAD_DOWN, 1)
        keys(KeyEvent.KEYCODE_DPAD_RIGHT, ResultsAcross)
        keys(KeyEvent.KEYCODE_DPAD_DOWN, ResultsDown)
    }

    /** Moves down one row, opens its first card in the player, hides/shows the overlay and moves focus in it. */
    fun watch() {
        keys(KeyEvent.KEYCODE_DPAD_DOWN, 1)
        keys(KeyEvent.KEYCODE_DPAD_CENTER, 1)
        Thread.sleep(PlaybackWaitMs)
        useOverlay()
    }

    /**
     * Opens a fixed VOD through the global-search deep link (video detail screen, Play focused), plays it and uses the
     * overlay. Home's first card is often a live stream (HLS), so this keeps the VOD player paths in the profile. No
     * BACK here: if playback failed, BACK would leave the player, the detail screen and then the app.
     */
    fun watchVod() {
        requireForeground()
        device.executeShellCommand(
            "am start -n $targetPackage/tv.telvy.ExternalSearchActivity -a android.intent.action.VIEW " +
                "-d telvy://video/$VodId",
        )
        Thread.sleep(ScreenWaitMs)
        keys(KeyEvent.KEYCODE_DPAD_CENTER, 1)
        Thread.sleep(PlaybackWaitMs)
        keys(KeyEvent.KEYCODE_DPAD_DOWN, 1)
        moveInOverlay()
    }

    /** DOWN shows the overlay when it is hidden and only moves focus inside it when it is shown. */
    private fun useOverlay() {
        keys(KeyEvent.KEYCODE_DPAD_DOWN, 1)
        repeat(OverlayToggles) {
            keys(KeyEvent.KEYCODE_BACK, 1)
            keys(KeyEvent.KEYCODE_DPAD_DOWN, 1)
        }
        moveInOverlay()
    }

    private fun moveInOverlay() {
        keys(KeyEvent.KEYCODE_DPAD_RIGHT, OverlayControls)
        keys(KeyEvent.KEYCODE_DPAD_LEFT, OverlayControls)
    }

    private fun keys(code: Int, times: Int) {
        repeat(times) {
            requireForeground()
            device.pressKeyCode(code)
            Thread.sleep(KeyGapMs)
        }
        device.waitForIdle()
    }

    private fun requireForeground() {
        check(device.currentPackageName == targetPackage) {
            "Telvy left the foreground (now ${device.currentPackageName}); stopping before pressing more keys"
        }
    }
}
