@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class) // Telvy pins one Media3 version

package tv.telvy.player.media3

import android.app.PendingIntent
import android.content.Context
import android.os.Build
import android.os.Looper
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommands
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import tv.telvy.player.api.SeekReason
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * Activity-scoped Media3 MediaSession over the controller (no service, spec §7 decision 7). Connected controllers get
 * transport commands only; every command is routed through the PlayerController.
 */
public class Media3MediaSession(
    context: Context,
    private val controller: Media3PlayerController,
    sessionActivity: PendingIntent?,
) : AutoCloseable {
    private val bitmapLoader = StreamBitmapLoader(controller.dataSourceFactory)
    private var closed = false

    internal val session: MediaSession

    init {
        check(Looper.myLooper() == Looper.getMainLooper()) { "Media3MediaSession must be created on the main thread" }
        if (sessionActivity != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            require(sessionActivity.isImmutable) { "sessionActivity must be FLAG_IMMUTABLE" }
        }
        val builder = MediaSession.Builder(context, TransportOnlyPlayer(controller))
            .setId("telvy-${ids.incrementAndGet()}")
            .setCallback(TransportOnlyCallback)
            .setBitmapLoader(bitmapLoader)
        sessionActivity?.let { builder.setSessionActivity(it) }
        session = builder.build()
        controller.attach(this)
    }

    override fun close() {
        if (closed) return
        closed = true
        controller.detach(this)
        session.release()
        bitmapLoader.close()
    }

    internal companion object {
        private val ids = AtomicInteger()

        /** Exactly the transport commands of spec §3.5. */
        val COMMANDS: Player.Commands = Player.Commands.Builder().addAll(
            Player.COMMAND_PLAY_PAUSE,
            Player.COMMAND_PREPARE,
            Player.COMMAND_STOP,
            Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SEEK_BACK,
            Player.COMMAND_SEEK_FORWARD,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
            Player.COMMAND_GET_METADATA,
            Player.COMMAND_GET_TIMELINE,
        ).build()
    }
}

/** Accepts every controller with transport commands only; rejects media-item injection. */
internal object TransportOnlyCallback : MediaSession.Callback {
    override fun onConnect(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
    ): MediaSession.ConnectionResult = MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
        .setAvailablePlayerCommands(Media3MediaSession.COMMANDS)
        .setAvailableSessionCommands(SessionCommands.EMPTY)
        .build()

    override fun onAddMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: MutableList<MediaItem>,
    ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFailedFuture(notSupported())

    override fun onSetMediaItems(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: MutableList<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = Futures.immediateFailedFuture(notSupported())

    override fun onPlaybackResumption(
        mediaSession: MediaSession,
        controller: MediaSession.ControllerInfo,
        isForPlayback: Boolean,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = Futures.immediateFailedFuture(notSupported())

    private fun notSupported() = UnsupportedOperationException("ERROR_NOT_SUPPORTED")
}

/** Session player: transport commands only, each routed through [Media3PlayerController]. */
@Suppress("TooManyFunctions") // one override per transport command of the Player interface
private class TransportOnlyPlayer(private val controller: Media3PlayerController) :
    ForwardingPlayer(controller.exoPlayer) {
    override fun getAvailableCommands(): Player.Commands {
        val available = super.getAvailableCommands()
        val builder = Player.Commands.Builder()
        for (i in 0 until Media3MediaSession.COMMANDS.size()) {
            val command = Media3MediaSession.COMMANDS.get(i)
            if (available.contains(command)) builder.add(command)
        }
        return builder.build()
    }

    override fun isCommandAvailable(command: Int): Boolean =
        Media3MediaSession.COMMANDS.contains(command) && super.isCommandAvailable(command)

    // Media3 prepares an idle player before "play": that must go through the controller (selection, probe, error
    // state), never straight to ExoPlayer.
    override fun prepare() = whenLoaded { controller.prepareFromSession() }

    override fun play() = whenLoaded { controller.play() }

    override fun pause() = whenLoaded { controller.pause() }

    override fun setPlayWhenReady(playWhenReady: Boolean) = if (playWhenReady) play() else pause()

    override fun stop() = whenLoaded { controller.stop() }

    override fun seekToDefaultPosition() = whenLoaded { controller.seekTo(Duration.ZERO, SeekReason.User) }

    override fun seekToDefaultPosition(mediaItemIndex: Int) {
        if (mediaItemIndex == currentMediaItemIndex) seekToDefaultPosition()
    }

    override fun seekTo(positionMs: Long) = whenLoaded { controller.seekTo(positionMs.milliseconds, SeekReason.User) }

    override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
        if (mediaItemIndex == currentMediaItemIndex) seekTo(positionMs)
    }

    override fun seekBack() = whenLoaded { controller.seekBy(-seekBackIncrement.milliseconds) }

    override fun seekForward() = whenLoaded { controller.seekBy(seekForwardIncrement.milliseconds) }

    private inline fun whenLoaded(command: () -> Unit) {
        if (!controller.isReleased && controller.currentItem != null) command()
    }
}
