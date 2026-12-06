package tv.telvy.app

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.os.Build
import android.os.IBinder
import android.os.Looper
import androidx.core.app.ServiceCompat
import coil3.ImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.get
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.common.Log
import tv.telvy.core.model.Thumbnail
import tv.telvy.data.remote.api.sender.RemoteSender
import tv.telvy.feature.remote.sender.SenderVideoLookup
import java.io.ByteArrayOutputStream
import kotlin.time.Clock

/**
 * remote-sender §3.13 (PR-S3): the phone's background control of a connected TV. A **non-exported**
 * `connectedDevice` foreground service without intent filter: started only by the app ([ACTION_START], from the
 * foreground while `Connected(Active)`), it shows the media notification and owns [RemoteTvSession]. While it runs
 * the sender's bind session stays open ([SenderServiceState], §3.3). It accepts only its four notification actions
 * and reads nothing but the action (never extras or data); any other intent changes nothing. `START_NOT_STICKY`:
 * never restarted by the system; swiping Telvy from Recents keeps it (§7 decision 6). It stops itself on the
 * conditions of [awaitSenderServiceStop].
 */
public class RemoteSenderService : Service(), KoinComponent {
    private var scope: CoroutineScope? = null
    private var session: RemoteTvSession? = null
    private var foreground = false
    private lateinit var sender: RemoteSender
    private var artworkFor: List<Thumbnail>? = null
    private var artwork: Pair<Bitmap, ByteArray>? = null

    override fun onBind(intent: Intent?): IBinder? = null

    @Suppress("ReturnCount")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        if (!foreground) {
            if (action == ACTION_START && begin()) return START_NOT_STICKY
            // Never started by a notification action, another component or the system (§3.13 Start).
            stopSelf(startId)
            return START_NOT_STICKY
        }
        val senderAction = actionOf(action) ?: return START_NOT_STICKY
        scope?.launch { sender.perform(senderAction) }
        return START_NOT_STICKY
    }

    @Suppress("TooGenericExceptionCaught")
    private fun begin(): Boolean {
        val background = get<AndroidSenderBackground>()
        val texts = background.texts
        SenderNotifications.ensureChannel(this, texts)
        val icon = getKoin().getOrNull<SenderNotificationIcon>()?.resId ?: SenderNotifications.PlayIcon
        try {
            ServiceCompat.startForeground(
                this,
                SenderNotifications.NOTIFICATION_ID,
                SenderNotifications.build(this, icon, null, texts, null, null),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                } else {
                    0
                },
            )
        } catch (e: RuntimeException) {
            // Not allowed now (background start, missing permission): the sender keeps working in the foreground.
            Log.w(TAG) { "Foreground start refused: ${e::class.simpleName}" }
            return false
        }
        foreground = true
        sender = get()
        val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        scope = serviceScope
        val player = RemoteTvPlayer(Looper.getMainLooper(), get<Clock>()) { action ->
            serviceScope.launch { sender.perform(action) }
        }
        val tvSession = RemoteTvSession(this, player, SenderNotifications.contentIntent(this), texts)
        session = tvSession
        get<SenderServiceState>().set(true)
        Log.d(TAG) { "Background control started" }
        serviceScope.launch { show(background, tvSession, icon) }
        serviceScope.launch {
            val reason = awaitSenderServiceStop(sender.state, background.activityStarted)
            Log.d(TAG) { "Background control stops: $reason" }
            stop()
        }
        return true
    }

    private suspend fun show(background: AndroidSenderBackground, tvSession: RemoteTvSession, icon: Int) {
        val texts = background.texts
        val lookup = get<SenderVideoLookup>()
        val imageLoader = getKoin().getOrNull<ImageLoader>()
        // A granted permission (asked after the start) re-posts the same content.
        combine(sender.state, lookup.known, background.permissionChanges) { state, known, permission ->
            senderNotificationContent(state, known, texts.videoOnTv) to permission
        }
            .distinctUntilChanged()
            .map { (content, _) -> content to content?.thumbnails }
            .collectLatest { (content, thumbnails) ->
                if (thumbnails != artworkFor) {
                    val bitmap = thumbnails?.takeIf { it.isNotEmpty() }?.let { cachedBitmap(imageLoader, it) }
                    artwork = bitmap?.let { it to png(it) }
                    artworkFor = thumbnails
                }
                val bitmap = artwork?.first
                val (title, subtitle) = SenderNotifications.lines(texts, content)
                tvSession.player.update(content, artwork?.second, title, subtitle)
                if (content != null) {
                    val notification =
                        SenderNotifications.build(this, icon, tvSession.session, texts, content, bitmap)
                    SenderNotifications.post(this, notification)
                }
            }
    }

    /** The thumbnail the remote screen already loaded: memory/disk cache only, never a network request (§3.13). */
    private suspend fun cachedBitmap(imageLoader: ImageLoader?, thumbnails: List<Thumbnail>): Bitmap? {
        imageLoader ?: return null
        return thumbnails.sortedByDescending { it.width }.firstNotNullOfOrNull { thumbnail ->
            val request = ImageRequest.Builder(this)
                .data(thumbnail.url)
                .networkCachePolicy(CachePolicy.DISABLED)
                .allowHardware(false)
                .build()
            (imageLoader.execute(request) as? SuccessResult)?.image?.toBitmap()
        }
    }

    @Suppress("RedundantSuspendModifier") // withContext; a false positive of the per-source-set analysis.
    private suspend fun png(bitmap: Bitmap): ByteArray = withContext(get<DispatcherProvider>().default) {
        ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, out)
            out.toByteArray()
        }
    }

    private fun stop() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope?.cancel()
        scope = null
        session?.release()
        session = null
        if (foreground) get<SenderServiceState>().set(false)
        foreground = false
        super.onDestroy()
    }

    public companion object {
        /** The app's own start (from [AndroidSenderBackground]); never put in a PendingIntent. */
        internal const val ACTION_START: String = "tv.telvy.remote.sender.START"
        public const val ACTION_SEEK_BACK: String = "tv.telvy.remote.sender.SEEK_BACK"
        public const val ACTION_TOGGLE: String = "tv.telvy.remote.sender.TOGGLE"
        public const val ACTION_SEEK_FORWARD: String = "tv.telvy.remote.sender.SEEK_FORWARD"
        public const val ACTION_DISCONNECT: String = "tv.telvy.remote.sender.DISCONNECT"

        private const val TAG = "RemoteSender"
        private const val PNG_QUALITY = 100

        /** AC-S58: the four notification actions; anything else is ignored. Extras are never read. */
        internal fun actionOf(action: String?): SenderAction? = when (action) {
            ACTION_SEEK_BACK -> SenderAction.SeekBack
            ACTION_TOGGLE -> SenderAction.Toggle
            ACTION_SEEK_FORWARD -> SenderAction.SeekForward
            ACTION_DISCONNECT -> SenderAction.Disconnect
            else -> null
        }
    }
}
