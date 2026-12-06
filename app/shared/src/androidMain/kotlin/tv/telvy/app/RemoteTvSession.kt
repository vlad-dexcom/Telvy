package tv.telvy.app

import android.app.PendingIntent
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Looper
import android.os.Process
import androidx.annotation.OptIn
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommands
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import tv.telvy.data.remote.api.sender.TvPlayState
import tv.telvy.feature.remote.sender.positionAt
import kotlin.time.Clock

/**
 * §3.13 `RemoteTvPlayer`: a [SimpleBasePlayer] that mirrors the TV's `TvPlayback` (one item with title, artist =
 * channel, artwork; playing/paused/buffering/ended; position) and turns player commands into [SenderAction]s. Only
 * play/pause, seek back/forward (10 s) and stop (= Disconnect) exist, and only while the controls are enabled
 * (`Active`, screen online); the item, metadata and timeline are read-only. `DeviceInfo` is local without volume
 * control, so the phone's volume keys keep controlling the phone. Main thread only.
 */
@OptIn(UnstableApi::class)
internal class RemoteTvPlayer(
    looper: Looper,
    private val clock: Clock,
    private val onAction: (SenderAction) -> Unit,
) : SimpleBasePlayer(looper) {
    private var content: SenderNotificationContent? = null
    private var artwork: ByteArray? = null
    private var title: String? = null
    private var subtitle: String? = null

    /**
     * [title]/[subtitle]: the notification's lines (the video title and "On ‹TV›", or "Connected to ‹TV›" and
     * "Nothing is playing on the TV"); the artist is the channel when known, else [subtitle].
     */
    fun update(
        content: SenderNotificationContent?,
        artwork: ByteArray?,
        title: String? = content?.title,
        subtitle: String? = null,
    ) {
        this.content = content
        this.artwork = artwork
        this.title = title
        this.subtitle = subtitle
        invalidateState()
    }

    override fun getState(): State {
        val c = content
        val commands = Player.Commands.Builder()
        ReadCommands.forEach(commands::add)
        if (c?.controlsEnabled == true) ControlCommands.forEach(commands::add)
        val builder = State.Builder()
            .setAvailableCommands(commands.build())
            .setSeekBackIncrementMs(SenderSeekStep.inWholeMilliseconds)
            .setSeekForwardIncrementMs(SenderSeekStep.inWholeMilliseconds)
            .setDeviceInfo(LocalDevice)
        if (c == null) return builder.setPlaybackState(STATE_IDLE).build()
        val playback = c.playback
        // Never without an artist: System UI then falls back to the notification text and may show "null".
        val metadata = MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(c.channel ?: subtitle)
            .apply { artwork?.let { setArtworkData(it, MediaMetadata.PICTURE_TYPE_FRONT_COVER) } }
            .build()
        val item = MediaItemData.Builder(ITEM_UID)
            .setMediaItem(MediaItem.Builder().setMediaId(ITEM_UID).setMediaMetadata(metadata).build())
            .setDurationUs(playback?.duration?.inWholeMicroseconds ?: androidx.media3.common.C.TIME_UNSET)
            .setIsSeekable(c.controlsEnabled)
            .build()
        val position = playback?.positionAt(clock.now())?.inWholeMilliseconds ?: 0L
        val playing = playback?.state == TvPlayState.Playing
        return builder
            .setPlaylist(listOf(item))
            .setCurrentMediaItemIndex(0)
            .setPlaybackState(
                when (playback?.state) {
                    TvPlayState.Playing, TvPlayState.Paused -> STATE_READY
                    TvPlayState.Buffering -> STATE_BUFFERING
                    TvPlayState.Ended -> STATE_ENDED
                    else -> STATE_IDLE
                },
            )
            .setPlayWhenReady(playing, PLAY_WHEN_READY_CHANGE_REASON_REMOTE)
            .setContentPositionMs(
                if (playing) {
                    PositionSupplier.getExtrapolating(position, 1f)
                } else {
                    PositionSupplier.getConstant(position)
                },
            )
            .build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        onAction(if (playWhenReady) SenderAction.Play else SenderAction.Pause)
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        when (seekCommand) {
            COMMAND_SEEK_BACK -> onAction(SenderAction.SeekBack)
            COMMAND_SEEK_FORWARD -> onAction(SenderAction.SeekForward)
            else -> Unit // Seek to a position, next/previous: unavailable (§3.13).
        }
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        onAction(SenderAction.Disconnect)
        return Futures.immediateVoidFuture()
    }

    companion object {
        /** Not an identifier: the session never exposes the video ID. */
        const val ITEM_UID = "tv"
        val ReadCommands = listOf(COMMAND_GET_CURRENT_MEDIA_ITEM, COMMAND_GET_METADATA, COMMAND_GET_TIMELINE)
        val ControlCommands = listOf(COMMAND_PLAY_PAUSE, COMMAND_SEEK_BACK, COMMAND_SEEK_FORWARD, COMMAND_STOP)

        /** Every command a connected controller may ever get (§3.13 table). */
        val AllowedCommands: Player.Commands = Player.Commands.Builder()
            .apply { (ReadCommands + ControlCommands).forEach(::add) }
            .build()

        private val LocalDevice = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_LOCAL).build()
    }
}

/**
 * §3.13 `RemoteTvSession`: the Media3 session around [RemoteTvPlayer], owned by `RemoteSenderService`. Its media
 * button preferences put −10 s, +10 s and Disconnect (`COMMAND_STOP`) next to play/pause, as player-command buttons
 * (no custom commands), so System UI on Android 13+ (which draws the notification from the session) shows the same
 * actions. Only the media notification controller, the system and Telvy itself may connect (AC-S61).
 */
@OptIn(UnstableApi::class)
internal class RemoteTvSession(
    context: Context,
    val player: RemoteTvPlayer,
    sessionActivity: PendingIntent?,
    texts: SenderNotificationTexts,
    private val allowed: (MediaSession, MediaSession.ControllerInfo) -> Boolean = controllerPolicy(context),
) {
    val session: MediaSession = MediaSession.Builder(context, player)
        .setId(SESSION_ID)
        .setCallback(Callback())
        .setMediaButtonPreferences(buttons(texts))
        .apply { sessionActivity?.let(::setSessionActivity) }
        .build()

    fun release() {
        session.release()
        player.release()
    }

    private inner class Callback : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult = if (allowed(session, controller)) {
            MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller)
                .setAvailableSessionCommands(SessionCommands.EMPTY)
                .setAvailablePlayerCommands(RemoteTvPlayer.AllowedCommands)
                .build()
        } else {
            MediaSession.ConnectionResult.reject()
        }
    }

    companion object {
        /** Distinct from the player's activity-scoped session (features-public). */
        const val SESSION_ID = "telvy_remote_tv"

        fun buttons(texts: SenderNotificationTexts): List<CommandButton> = listOf(
            CommandButton.Builder(CommandButton.ICON_SKIP_BACK_10)
                .setPlayerCommand(Player.COMMAND_SEEK_BACK)
                .setSlots(CommandButton.SLOT_BACK)
                .setDisplayName(texts.seekBack)
                .build(),
            CommandButton.Builder(CommandButton.ICON_SKIP_FORWARD_10)
                .setPlayerCommand(Player.COMMAND_SEEK_FORWARD)
                .setSlots(CommandButton.SLOT_FORWARD)
                .setDisplayName(texts.seekForward)
                .build(),
            CommandButton.Builder(CommandButton.ICON_STOP)
                .setPlayerCommand(Player.COMMAND_STOP)
                .setSlots(CommandButton.SLOT_OVERFLOW)
                .setDisplayName(texts.disconnect)
                .build(),
        )
    }
}

private const val SystemUi = "com.android.systemui"

/**
 * AC-S61: the media notification controller, the system (`SYSTEM_UID`, the platform's media-button and legacy
 * controllers), System UI (a system app) and Telvy itself; every other app (notification listeners, Wear, Auto,
 * Assistant) is rejected.
 */
@OptIn(UnstableApi::class)
internal fun controllerPolicy(context: Context): (MediaSession, MediaSession.ControllerInfo) -> Boolean {
    val ownUid = Process.myUid()
    val packageManager = context.packageManager
    return { session, controller ->
        isAllowedController(
            uid = controller.uid,
            packageName = controller.packageName,
            isNotificationController = session.isMediaNotificationController(controller),
            ownUid = ownUid,
            isSystemUi = { uid -> packageManager.isSystemUi(uid) },
        )
    }
}

internal fun isAllowedController(
    uid: Int,
    packageName: String,
    isNotificationController: Boolean,
    ownUid: Int,
    isSystemUi: (Int) -> Boolean,
): Boolean = when {
    uid == ownUid -> true
    isNotificationController -> uid == ownUid
    uid == Process.SYSTEM_UID -> true
    packageName == SystemUi -> isSystemUi(uid)
    else -> false
}

private fun PackageManager.isSystemUi(uid: Int): Boolean {
    if (getPackagesForUid(uid)?.contains(SystemUi) != true) return false
    return try {
        getApplicationInfo(SystemUi, 0).flags and ApplicationInfo.FLAG_SYSTEM != 0
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }
}
