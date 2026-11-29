package tv.telvy.app

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import tv.telvy.feature.player.PictureInPictureControl
import tv.telvy.player.api.DisplayMode
import tv.telvy.player.api.FrameRateController
import tv.telvy.player.api.PlaybackStatus
import tv.telvy.player.api.PlayerState
import tv.telvy.player.media3.DisplayFrameRateController
import tv.telvy.player.media3.Media3Config
import tv.telvy.player.media3.Media3MediaSession
import tv.telvy.player.media3.Media3PlayerController
import tv.telvy.player.media3.PictureInPictureHelper

/**
 * MainActivity-scoped Media3 objects (features-public §7 decision 18): the `Window` for AFR, the MediaSession and
 * PiP. MainActivity calls [attach]/[detach] in onCreate/onDestroy; the MediaSession and the PiP helper live while a
 * player controller exists and are rebuilt for a re-created activity (locale or font-scale change). TelvyApp reports
 * whether a `PlayerRoute` is the visible destination ([setPlayerVisible]): PiP auto-enter is on only while it is and
 * the controller plays, and on phones the system bars are hidden while it is (§7 decision 12). Main thread only.
 */
@Suppress("TooManyFunctions") // the MainActivity callbacks plus the player-window state it owns
public class PlayerActivityHolder {
    private var activity: ComponentActivity? = null

    /** The attached activity (settings-feature: recreated after a UI language change). */
    internal val currentActivity: ComponentActivity? get() = activity
    private var controller: Media3PlayerController? = null
    private var pipEnabled = false
    private var session: Media3MediaSession? = null
    private var pip: PictureInPictureHelper? = null
    private var playerVisible = false
    private var immersiveWanted = false
    private var stateJob: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val windowFrameRate = MutableStateFlow<DisplayFrameRateController?>(null)
    private var frameRateConfig: Media3Config? = null
    private var frameRateFacade: FrameRateController? = null

    /** API 31+ PiP auto-enter as last applied to the PiP helper. */
    public var isAutoEnterEnabled: Boolean = false
        private set

    /** True while the system bars are hidden for the phone player. */
    public var isImmersive: Boolean = false
        private set

    public fun attach(activity: ComponentActivity) {
        if (this.activity === activity) return
        detach(this.activity)
        this.activity = activity
        frameRateConfig?.let { windowFrameRate.value = DisplayFrameRateController(activity.window, it) }
        if (controller != null) openSessionObjects(activity)
        applyImmersive()
    }

    public fun detach(activity: ComponentActivity?) {
        if (activity == null || this.activity !== activity) return
        closeSessionObjects()
        windowFrameRate.value?.close()
        windowFrameRate.value = null
        isImmersive = false
        this.activity = null
    }

    /** From TelvyApp: a `PlayerRoute` is (not) the visible destination; [immersive] on phones. */
    public fun setPlayerVisible(visible: Boolean, immersive: Boolean) {
        playerVisible = visible
        immersiveWanted = visible && immersive
        updateAutoEnter()
        applyImmersive()
    }

    /** From Activity.onPictureInPictureModeChanged. */
    public fun onPictureInPictureModeChanged(isInPictureInPicture: Boolean) {
        pip?.onModeChanged(isInPictureInPicture)
    }

    /** From Activity.onUserLeaveHint: API 28–30 have no auto-enter, so PiP is entered here while playing. */
    public fun onUserLeaveHint() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) return
        if (shouldAutoEnter()) pip?.enter()
    }

    internal val pictureInPicture: PictureInPictureControl = object : PictureInPictureControl {
        override val isSupported: Boolean get() = pip?.isSupported == true

        override fun enter(): Boolean = pip?.enter() == true
    }

    /**
     * AFR on whichever window is attached: a re-created activity gets a new [DisplayFrameRateController], so a
     * surviving PlayerViewModel never drives the destroyed window. Null before the first activity is attached.
     */
    internal fun frameRateController(config: Media3Config): FrameRateController? {
        val activity = activity ?: return null
        return frameRateFacade ?: run {
            frameRateConfig = config
            windowFrameRate.value = DisplayFrameRateController(activity.window, config)
            WindowFrameRateController(windowFrameRate, scope).also { frameRateFacade = it }
        }
    }

    internal fun onControllerCreated(controller: Media3PlayerController, pipEnabled: Boolean) {
        closeSessionObjects()
        this.controller = controller
        this.pipEnabled = pipEnabled
        stateJob = scope.launch { controller.state.collect { updateAutoEnter() } }
        activity?.let(::openSessionObjects)
    }

    internal fun onControllerReleased(controller: Media3PlayerController) {
        if (this.controller !== controller) return
        closeSessionObjects()
        stateJob?.cancel()
        stateJob = null
        this.controller = null
        isAutoEnterEnabled = false
    }

    private fun openSessionObjects(activity: ComponentActivity) {
        val controller = controller ?: return
        session = Media3MediaSession(activity, controller, sessionActivity(activity))
        if (pipEnabled) pip = PictureInPictureHelper(activity, controller)
        isAutoEnterEnabled = false
        updateAutoEnter()
    }

    private fun closeSessionObjects() {
        pip?.let {
            // No auto-enter outside the player.
            it.setAutoEnterEnabled(false)
            it.close()
        }
        pip = null
        isAutoEnterEnabled = false
        session?.close()
        session = null
    }

    private fun shouldAutoEnter(): Boolean = autoEnterWanted(playerVisible, controller?.state?.value)

    private fun updateAutoEnter() {
        val helper = pip ?: return
        val wanted = shouldAutoEnter()
        if (wanted == isAutoEnterEnabled) return
        isAutoEnterEnabled = wanted
        helper.setAutoEnterEnabled(wanted)
    }

    private fun applyImmersive() {
        val window = activity?.window ?: return
        if (immersiveWanted == isImmersive) return
        val insets = WindowCompat.getInsetsController(window, window.decorView)
        if (immersiveWanted) {
            insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insets.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            insets.show(WindowInsetsCompat.Type.systemBars())
        }
        isImmersive = immersiveWanted
    }

    private fun sessionActivity(activity: ComponentActivity): PendingIntent = PendingIntent.getActivity(
        activity,
        0,
        Intent(activity, activity.javaClass).setPackage(activity.packageName),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    public companion object {
        /** PiP auto-enter policy: only while a `PlayerRoute` is visible and its controller is actually playing. */
        public fun autoEnterWanted(playerVisible: Boolean, state: PlayerState?): Boolean =
            playerVisible && state != null && state.playWhenReady &&
                (state.status == PlaybackStatus.Ready || state.status == PlaybackStatus.Buffering)
    }
}

/** Forwards to the [DisplayFrameRateController] of the currently attached window (none: unsupported, no-op). */
@OptIn(ExperimentalCoroutinesApi::class)
private class WindowFrameRateController(
    private val window: StateFlow<DisplayFrameRateController?>,
    scope: CoroutineScope,
) : FrameRateController {
    private val current = MutableStateFlow<DisplayMode?>(null)
    private val supported = MutableStateFlow<List<DisplayMode>>(emptyList())

    init {
        scope.launch { window.flatMapLatest { it?.currentMode ?: flowOf(null) }.collect { current.value = it } }
        scope.launch {
            window.flatMapLatest { it?.supportedModes ?: flowOf(emptyList()) }.collect { supported.value = it }
        }
    }

    override val isSupported: Boolean get() = window.value?.isSupported == true
    override val currentMode: StateFlow<DisplayMode?> = current.asStateFlow()
    override val supportedModes: StateFlow<List<DisplayMode>> = supported.asStateFlow()

    override suspend fun switchTo(mode: DisplayMode): Boolean = window.value?.switchTo(mode) == true

    override suspend fun restore() {
        // A re-created window starts without a preferred mode, so only the window that switched needs a restore.
        window.value?.restore()
    }
}
