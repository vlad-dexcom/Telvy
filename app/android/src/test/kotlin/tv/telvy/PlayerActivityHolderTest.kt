package tv.telvy

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import org.junit.runner.RunWith
import org.koin.android.ext.koin.androidContext
import org.koin.core.Koin
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import tv.telvy.app.PlayerActivityHolder
import tv.telvy.app.appModules
import tv.telvy.feature.player.PlayerEngine
import tv.telvy.player.api.PlaybackStatus
import tv.telvy.player.api.PlayerState
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * features-public §3.10 / §7 decisions 12 and 18: the MainActivity-scoped Media3 holder. PiP auto-enter follows the
 * visible, playing player; phones go immersive while the player is shown; MediaSession/PiP survive re-creation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class PlayerActivityHolderTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @AfterTest
    fun tearDown() {
        stopKoin()
    }

    private fun koin(tv: Boolean): Koin {
        val pm = shadowOf(context.packageManager)
        pm.setSystemFeature(PackageManager.FEATURE_LEANBACK, tv)
        pm.setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE, true)
        return startKoin {
            androidContext(context)
            modules(appModules(flavorModule))
        }.koin
    }

    private fun activity(): ComponentActivity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()

    private fun state(playWhenReady: Boolean, status: PlaybackStatus) =
        PlayerState.Initial.copy(playWhenReady = playWhenReady, status = status)

    /** Should-fix 2: auto-enter only while a PlayerRoute is visible and the controller actually plays. */
    @Test
    fun pipAutoEnterNeedsAVisiblePlayingPlayer() {
        val playing = state(playWhenReady = true, status = PlaybackStatus.Ready)
        assertTrue(PlayerActivityHolder.autoEnterWanted(playerVisible = true, state = playing))
        assertTrue(PlayerActivityHolder.autoEnterWanted(true, state(true, PlaybackStatus.Buffering)))
        assertFalse(PlayerActivityHolder.autoEnterWanted(playerVisible = false, state = playing))
        assertFalse(PlayerActivityHolder.autoEnterWanted(true, state(false, PlaybackStatus.Ready)))
        assertFalse(PlayerActivityHolder.autoEnterWanted(true, state(true, PlaybackStatus.Ended)))
        assertFalse(PlayerActivityHolder.autoEnterWanted(true, state(true, PlaybackStatus.Idle)))
        assertFalse(PlayerActivityHolder.autoEnterWanted(true, null))
    }

    /** Should-fix 2: a controller that exists but is idle (e.g. paused, or Details on top) never enables it. */
    @Test
    fun pipAutoEnterStaysOffForAnIdleController() {
        val koin = koin(tv = true)
        val holder = koin.get<PlayerActivityHolder>()
        holder.attach(activity())
        val controller = koin.get<PlayerEngine>().createController()
        holder.setPlayerVisible(visible = true, immersive = false)
        assertFalse(holder.isAutoEnterEnabled)
        holder.setPlayerVisible(visible = false, immersive = false)
        assertFalse(holder.isAutoEnterEnabled)
        controller.release()
    }

    /** Nit: after Activity re-creation the PiP helper (and MediaSession) are rebuilt for the surviving controller. */
    @Test
    fun recreatedActivityGetsPipBack() {
        val koin = koin(tv = true)
        val holder = koin.get<PlayerActivityHolder>()
        val engine = koin.get<PlayerEngine>()
        val first = activity()
        holder.attach(first)
        val controller = engine.createController()
        assertEquals(true, engine.pictureInPicture?.isSupported)
        holder.detach(first)
        assertEquals(false, engine.pictureInPicture?.isSupported)
        holder.attach(activity())
        assertEquals(true, engine.pictureInPicture?.isSupported)
        controller.release()
        assertEquals(false, engine.pictureInPicture?.isSupported)
    }

    /** Should-fix 4 (§7 decision 12): phones hide the system bars while the player is shown, and after re-creation. */
    @Test
    fun phoneIsImmersiveWhilePlayerIsShown() {
        val holder = koin(tv = false).get<PlayerActivityHolder>()
        val first = activity()
        holder.attach(first)
        assertFalse(holder.isImmersive)
        holder.setPlayerVisible(visible = true, immersive = true)
        assertTrue(holder.isImmersive)
        holder.detach(first)
        holder.attach(activity())
        assertTrue(holder.isImmersive)
        holder.setPlayerVisible(visible = false, immersive = true)
        assertFalse(holder.isImmersive)
    }

    /** §7 decision 12: TV and Desktop-like callers (immersive = false) never touch the system bars. */
    @Test
    fun tvIsNeverImmersive() {
        val holder = koin(tv = true).get<PlayerActivityHolder>()
        holder.attach(activity())
        holder.setPlayerVisible(visible = true, immersive = false)
        assertFalse(holder.isImmersive)
    }
}
