package tv.telvy.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaStyleNotificationHelper
import org.jetbrains.compose.resources.getString
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.remote_sender_nothing_playing
import tv.telvy.core.resources.remote_sender_notification_channel
import tv.telvy.core.resources.remote_sender_notification_connected
import tv.telvy.core.resources.remote_sender_notification_disconnect
import tv.telvy.core.resources.remote_sender_notification_on_tv
import tv.telvy.core.resources.remote_sender_notification_pause
import tv.telvy.core.resources.remote_sender_notification_play
import tv.telvy.core.resources.remote_sender_notification_public
import tv.telvy.core.resources.remote_sender_notification_reconnecting
import tv.telvy.core.resources.remote_sender_notification_seek_back
import tv.telvy.core.resources.remote_sender_notification_seek_forward
import tv.telvy.core.resources.remote_sender_video_on_tv

/** §3.13: the content intent's action; `MainActivity` reads only the action (no data, no extras). */
public const val OpenTvRemoteAction: String = "tv.telvy.action.OPEN_TV_REMOTE"

/** The monochrome app icon for the status bar, bound by `:app:android` (its resources). */
public class SenderNotificationIcon(public val resId: Int)

/** Every text of the notification, loaded before the service starts (the process locale = the app language). */
public data class SenderNotificationTexts(
    val channel: String,
    val onTv: String,
    val connected: String,
    val reconnecting: String,
    val publicText: String,
    val videoOnTv: String,
    val nothingPlaying: String,
    val seekBack: String,
    val seekForward: String,
    val play: String,
    val pause: String,
    val disconnect: String,
) {
    internal companion object {
        val Empty: SenderNotificationTexts = SenderNotificationTexts("", "", "", "", "", "", "", "", "", "", "", "")

        @Suppress("RedundantSuspendModifier") // getString; a false positive of the per-source-set analysis.
        suspend fun load(): SenderNotificationTexts = SenderNotificationTexts(
            channel = getString(Res.string.remote_sender_notification_channel),
            onTv = getString(Res.string.remote_sender_notification_on_tv),
            connected = getString(Res.string.remote_sender_notification_connected),
            reconnecting = getString(Res.string.remote_sender_notification_reconnecting),
            publicText = getString(Res.string.remote_sender_notification_public),
            videoOnTv = getString(Res.string.remote_sender_video_on_tv),
            nothingPlaying = getString(Res.string.remote_sender_nothing_playing),
            seekBack = getString(Res.string.remote_sender_notification_seek_back),
            seekForward = getString(Res.string.remote_sender_notification_seek_forward),
            play = getString(Res.string.remote_sender_notification_play),
            pause = getString(Res.string.remote_sender_notification_pause),
            disconnect = getString(Res.string.remote_sender_notification_disconnect),
        )
    }
}

/**
 * The media-style notification of `RemoteSenderService` (§3.13, AC-S56): only the title, TV name and thumbnail the
 * remote screen shows; a private lock-screen version; actions −10 s, Play/Pause, +10 s and Disconnect as explicit
 * immutable service intents; the content intent opens the remote screen through `MainActivity`.
 */
@OptIn(UnstableApi::class)
internal object SenderNotifications {
    const val CHANNEL_ID = "remote_sender"
    const val NOTIFICATION_ID = 0x7e1f

    private const val REQUEST_OPEN = 1
    private val ActionRequests = mapOf(
        RemoteSenderService.ACTION_SEEK_BACK to 2,
        RemoteSenderService.ACTION_TOGGLE to 3,
        RemoteSenderService.ACTION_SEEK_FORWARD to 4,
        RemoteSenderService.ACTION_DISCONNECT to 5,
    )

    fun ensureChannel(context: Context, texts: SenderNotificationTexts) {
        val channel = NotificationChannel(CHANNEL_ID, texts.channel, NotificationManager.IMPORTANCE_LOW).apply {
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        }
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    /** Explicit `MainActivity` (the launcher component) with [OpenTvRemoteAction] and nothing else. */
    fun contentIntent(context: Context): PendingIntent? {
        val launcher = context.packageManager.getLaunchIntentForPackage(context.packageName)?.component ?: return null
        val intent = Intent(OpenTvRemoteAction)
            .setComponent(ComponentName(context, launcher.className))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            context,
            REQUEST_OPEN,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    fun actionIntent(context: Context, action: String): PendingIntent = PendingIntent.getService(
        context,
        ActionRequests.getValue(action),
        Intent(action).setClass(context, RemoteSenderService::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Title and text of the notification for [content] (null: the placeholder of the foreground start). */
    fun lines(texts: SenderNotificationTexts, content: SenderNotificationContent?): Pair<String?, String?> =
        when (content?.text) {
            null -> texts.publicText to null
            SenderNotificationText.OnTv -> content.title to texts.onTv.format(content.tvName)
            SenderNotificationText.Connected -> texts.connected.format(content.tvName) to texts.nothingPlaying
            SenderNotificationText.Reconnecting -> texts.reconnecting to content.tvName
        }

    @Suppress("LongMethod", "LongParameterList")
    fun build(
        context: Context,
        smallIcon: Int,
        session: MediaSession?,
        texts: SenderNotificationTexts,
        content: SenderNotificationContent?,
        largeIcon: Bitmap?,
    ): Notification {
        val (title, text) = lines(texts, content)
        val publicVersion = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(smallIcon)
            .setContentTitle(texts.publicText)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .build()
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(smallIcon)
            .setContentTitle(title)
            .setContentText(text)
            .setLargeIcon(largeIcon)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        contentIntent(context)?.let(builder::setContentIntent)
        val enabled = content?.controlsEnabled == true
        if (enabled) {
            builder.addAction(SeekBackIcon, texts.seekBack, actionIntent(context, RemoteSenderService.ACTION_SEEK_BACK))
            builder.addAction(
                if (content.playing) PauseIcon else PlayIcon,
                if (content.playing) texts.pause else texts.play,
                actionIntent(context, RemoteSenderService.ACTION_TOGGLE),
            )
            builder.addAction(
                SeekForwardIcon,
                texts.seekForward,
                actionIntent(context, RemoteSenderService.ACTION_SEEK_FORWARD),
            )
        }
        builder.addAction(
            DisconnectIcon,
            texts.disconnect,
            actionIntent(context, RemoteSenderService.ACTION_DISCONNECT),
        )
        if (session != null) {
            val style = MediaStyleNotificationHelper.MediaStyle(session)
            if (enabled) style.setShowActionsInCompactView(0, 1, 2)
            builder.setStyle(style)
        }
        return builder.build()
    }

    /** Whether posting is allowed (API 33+: `POST_NOTIFICATIONS`); the foreground service runs either way. */
    fun canPost(context: Context): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
        PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission") // Checked by canPost.
    fun post(context: Context, notification: Notification) {
        if (canPost(context)) {
            context.getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
        }
    }

    // Media3's own icons (no app resources in :app:shared); the small icon comes from :app:android.
    val PlayIcon: Int get() = CommandButton.getIconResIdForIconConstant(CommandButton.ICON_PLAY)
    val PauseIcon: Int get() = CommandButton.getIconResIdForIconConstant(CommandButton.ICON_PAUSE)
    val SeekBackIcon: Int get() = CommandButton.getIconResIdForIconConstant(CommandButton.ICON_SKIP_BACK_10)
    val SeekForwardIcon: Int get() = CommandButton.getIconResIdForIconConstant(CommandButton.ICON_SKIP_FORWARD_10)
    val DisconnectIcon: Int get() = CommandButton.getIconResIdForIconConstant(CommandButton.ICON_STOP)
}
