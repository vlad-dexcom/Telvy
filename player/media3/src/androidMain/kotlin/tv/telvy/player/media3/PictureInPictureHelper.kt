package tv.telvy.player.media3

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.compose.ui.unit.IntSize
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach

/**
 * Picture-in-Picture for the player activity (spec §3.5). Actions are play/pause [RemoteAction]s with immutable,
 * package-explicit PendingIntents delivered to a receiver registered at runtime as not exported.
 */
public class PictureInPictureHelper(
    private val activity: ComponentActivity,
    private val controller: Media3PlayerController,
) : AutoCloseable {
    /** FEATURE_PICTURE_IN_PICTURE present. */
    public val isSupported: Boolean =
        activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private val inPip = MutableStateFlow(false)
    public val isInPictureInPicture: StateFlow<Boolean> = inPip.asStateFlow()

    private var autoEnter = false
    private var closed = false
    private val actionName = "${activity.packageName}.telvy.PIP_CONTROL"

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != actionName || controller.isReleased) return
            when (intent.getIntExtra(EXTRA_CONTROL, 0)) {
                CONTROL_PLAY -> controller.play()
                CONTROL_PAUSE -> controller.pause()
            }
            updateParams()
        }
    }

    // Keeps the params (aspect ratio, play/pause action) in sync with the player; main thread, cancelled by close().
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    init {
        combine(controller.state.map { it.playWhenReady }, controller.videoSize) { _, _ -> }
            .drop(1)
            .onEach { updateParams() }
            .launchIn(scope)
        ContextCompat.registerReceiver(
            activity,
            receiver,
            IntentFilter(actionName),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    /** Updates PictureInPictureParams (aspect ratio, actions, API 31+ auto-enter) from the controller state. */
    public fun setAutoEnterEnabled(enabled: Boolean) {
        autoEnter = enabled
        updateParams()
    }

    /** Returns false if unsupported or the system refused. */
    public fun enter(): Boolean {
        if (!isSupported || closed) return false
        return runCatching { activity.enterPictureInPictureMode(buildParams()) }.getOrDefault(false)
    }

    /** Call from Activity.onPictureInPictureModeChanged. */
    public fun onModeChanged(isInPictureInPicture: Boolean) {
        inPip.value = isInPictureInPicture
    }

    override fun close() {
        if (closed) return
        closed = true
        scope.cancel()
        activity.unregisterReceiver(receiver)
    }

    private fun updateParams() {
        if (!isSupported || closed) return
        runCatching { activity.setPictureInPictureParams(buildParams()) }
    }

    internal fun buildParams(): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(pipAspectRatio(controller.videoSize.value))
            .setActions(listOf(action()))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) builder.setAutoEnterEnabled(autoEnter)
        return builder.build()
    }

    private fun action(): RemoteAction {
        val playing = controller.state.value.playWhenReady
        val control = if (playing) CONTROL_PAUSE else CONTROL_PLAY
        val intent = Intent(actionName).setPackage(activity.packageName).putExtra(EXTRA_CONTROL, control)
        val pending = PendingIntent.getBroadcast(
            activity,
            control,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val (icon, title) = if (playing) {
            android.R.drawable.ic_media_pause to "Pause"
        } else {
            android.R.drawable.ic_media_play to "Play"
        }
        return RemoteAction(Icon.createWithResource(activity, icon), title, title, pending)
    }

    internal companion object {
        const val EXTRA_CONTROL: String = "control"
        const val CONTROL_PLAY: Int = 1
        const val CONTROL_PAUSE: Int = 2
        private const val MAX_RATIO = 2.39
        private const val DEFAULT_WIDTH = 16
        private const val DEFAULT_HEIGHT = 9
        private const val PRECISION = 1000

        /** Video aspect clamped to [1 : 2.39, 2.39 : 1]; 16:9 while unknown. */
        fun pipAspectRatio(video: IntSize): Rational {
            if (video.width <= 0 || video.height <= 0) return Rational(DEFAULT_WIDTH, DEFAULT_HEIGHT)
            val ratio = video.width.toDouble() / video.height
            return when {
                ratio > MAX_RATIO -> Rational((MAX_RATIO * PRECISION).toInt(), PRECISION)
                ratio < 1 / MAX_RATIO -> Rational(PRECISION, (MAX_RATIO * PRECISION).toInt())
                else -> Rational(video.width, video.height)
            }
        }
    }
}
