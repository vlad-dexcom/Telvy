package tv.telvy.player.media3

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import tv.telvy.player.api.PlaybackPreferences
import tv.telvy.player.api.PlaybackStatus
import tv.telvy.player.api.PlayerEvent
import tv.telvy.player.api.SeekReason
import java.util.concurrent.ExecutionException
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** AC-23: transport-only MediaSession routed through the controller. */
@RunWith(AndroidJUnit4::class)
class MediaSessionTest {
    @get:Rule
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.withAllDefaultSupportedCodecs()

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    // COMMAND_RELEASE is a controller-local command, always available to the controller itself.
    private val allCommands = (Player.COMMAND_PLAY_PAUSE until Player.COMMAND_RELEASE)

    @Test
    fun ac23ControllersGetTransportCommandsRoutedThroughThePlayerController() = runWithPlayer { h ->
        val player = h.newController()
        val immutable = PendingIntent.getActivity(context, 0, Intent(Intent.ACTION_VIEW), PendingIntent.FLAG_IMMUTABLE)
        val session = Media3MediaSession(context, player, immutable)
        val events = mutableListOf<PlayerEvent>()
        backgroundScope.launch { player.events.toList(events) }
        player.load(Media3Fixtures.item(), PlaybackPreferences(allowSoftwareDecoding = true), playWhenReady = false)
        player.awaitStatus(PlaybackStatus.Ready)

        val future = MediaController.Builder(context, session.session.token).buildAsync()
        while (!future.isDone) delay(10.milliseconds)
        val controller = future.get()
        allCommands.forEach { command ->
            assertEquals(
                Media3MediaSession.COMMANDS.contains(command),
                controller.isCommandAvailable(command),
                "command $command",
            )
        }
        assertFalse(controller.isCommandAvailable(Player.COMMAND_SET_MEDIA_ITEM))
        assertFalse(controller.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS))
        assertFalse(controller.isCommandAvailable(Player.COMMAND_SET_SPEED_AND_PITCH))
        assertEquals(Media3Fixtures.metadata.title, controller.mediaMetadata.title.toString())
        assertEquals(Media3Fixtures.metadata.artist, controller.mediaMetadata.artist.toString())
        assertEquals(Uri.parse(Media3Fixtures.artworkUrl), controller.mediaMetadata.artworkUri)

        controller.play()
        player.state.first { it.isPlaying }
        controller.pause()
        player.state.first { !it.playWhenReady }
        controller.seekTo(6_000)
        player.progress.first { (it.position - 6.seconds).absoluteValue <= 100.milliseconds }
        assertTrue(
            events.any { it is PlayerEvent.PositionDiscontinuity && it.reason == SeekReason.User && it.to == 6.seconds }
        )

        // Media-item injection is not possible even when attempted.
        controller.setMediaItem(androidx.media3.common.MediaItem.fromUri("https://evil.example/x.mp4"))
        controller.setPlaybackSpeed(2f)
        delay(500.milliseconds)
        assertEquals(1f, player.state.value.speed)
        assertEquals(Media3Fixtures.videoId, player.state.value.videoId)
        controller.release()
        session.close()
    }

    @Test
    fun ac23EveryControllerIsAcceptedWithTransportOnlyAndMediaItemsFail() = runWithPlayer { h ->
        val player = h.newController()
        val session = Media3MediaSession(context, player, null)
        val foreign = MediaSession.ControllerInfo.createTestOnlyControllerInfo(
            "com.foreign.remote",
            0,
            12_345,
            0,
            0,
            false,
            Bundle.EMPTY,
            false,
        )
        val result = TransportOnlyCallback.onConnect(session.session, foreign)
        assertTrue(result.isAccepted)
        assertEquals(Media3MediaSession.COMMANDS, result.availablePlayerCommands)
        assertTrue(result.availableSessionCommands.commands.isEmpty())
        val add = TransportOnlyCallback.onAddMediaItems(session.session, foreign, mutableListOf())
        assertFailsWith<ExecutionException> { add.get() }
        val set = TransportOnlyCallback.onSetMediaItems(session.session, foreign, mutableListOf(), 0, 0)
        assertFailsWith<ExecutionException> { set.get() }
        val resume = TransportOnlyCallback.onPlaybackResumption(session.session, foreign, true)
        assertFailsWith<ExecutionException> { resume.get() }
        session.close()
    }

    @Test
    fun ac23MutableSessionActivityIsRejected() = runWithPlayer { h ->
        val player = h.newController()
        val mutable = PendingIntent.getActivity(context, 0, Intent(Intent.ACTION_VIEW), PendingIntent.FLAG_MUTABLE)
        assertFailsWith<IllegalArgumentException> { Media3MediaSession(context, player, mutable) }
    }
}
