package tv.telvy.app

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.activity.ComponentActivity
import tv.telvy.feature.player.PictureInPictureControl
import tv.telvy.player.api.FrameRateController
import tv.telvy.player.api.PlaybackStatus
import tv.telvy.player.media3.DisplayFrameRateController
import tv.telvy.player.media3.Media3Config
import tv.telvy.player.media3.Media3MediaSession
import tv.telvy.player.media3.Media3PlayerController
import tv.telvy.player.media3.PictureInPictureHelper

/**
 * MainActivity-scoped Media3 objects (features-public §7 decision 18): the `Window` for AFR, the MediaSession and
 * PiP. MainActivity calls [attach]/[detach] in onCreate/onDestroy; the MediaSession and the PiP helper live while a
 * player controller exists. Main thread only.
 */
public class PlayerActivityHolder {
    private var activity: ComponentActivity? = null
    private var frameRate: DisplayFrameRateController? = null
    private var controller: Media3PlayerController? = null
    private var session: Media3MediaSession? = null
    private var pip: PictureInPictureHelper? = null

    public fun attach(activity: ComponentActivity) {
        if (this.activity !== activity) detach(this.activity)
        this.activity = activity
    }

    public fun detach(activity: ComponentActivity?) {
        if (activity == null || this.activity !== activity) return
        closeSessionObjects()
        frameRate?.close()
        frameRate = null
        this.activity = null
    }

    /** From Activity.onPictureInPictureModeChanged. */
    public fun onPictureInPictureModeChanged(isInPictureInPicture: Boolean) {
        pip?.onModeChanged(isInPictureInPicture)
    }

    /** From Activity.onUserLeaveHint: API 28–30 have no auto-enter, so PiP is entered here while playing. */
    public fun onUserLeaveHint() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return
        val playing = controller?.state?.value?.let { it.playWhenReady && it.status == PlaybackStatus.Ready } == true
        if (playing) pip?.enter()
    }

    internal val pictureInPicture: PictureInPictureControl = object : PictureInPictureControl {
        override val isSupported: Boolean get() = pip?.isSupported == true

        override fun enter(): Boolean = pip?.enter() == true
    }

    internal fun frameRateController(config: Media3Config): FrameRateController? {
        val window = activity?.window ?: return null
        return frameRate ?: DisplayFrameRateController(window, config).also { frameRate = it }
    }

    internal fun onControllerCreated(controller: Media3PlayerController, pipEnabled: Boolean) {
        closeSessionObjects()
        this.controller = controller
        val activity = activity ?: return
        session = Media3MediaSession(activity, controller, sessionActivity(activity))
        if (pipEnabled) {
            pip = PictureInPictureHelper(activity, controller).also { it.setAutoEnterEnabled(true) }
        }
    }

    internal fun onControllerReleased(controller: Media3PlayerController) {
        if (this.controller === controller) closeSessionObjects()
    }

    private fun closeSessionObjects() {
        pip?.let {
            // No auto-enter outside the player.
            it.setAutoEnterEnabled(false)
            it.close()
        }
        pip = null
        session?.close()
        session = null
        controller = null
    }

    private fun sessionActivity(activity: ComponentActivity): PendingIntent = PendingIntent.getActivity(
        activity,
        0,
        Intent(activity, activity.javaClass).setPackage(activity.packageName),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}
