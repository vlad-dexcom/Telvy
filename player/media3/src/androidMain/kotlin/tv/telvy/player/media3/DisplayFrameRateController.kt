package tv.telvy.player.media3

import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Window
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import tv.telvy.player.api.DisplayMode
import tv.telvy.player.api.FrameRateController
import kotlin.time.Duration.Companion.seconds

/**
 * Window-scoped [FrameRateController] for TV (spec §3.4); phones use `NoOpFrameRateController`. Switches only the
 * refresh rate through `WindowManager.LayoutParams.preferredDisplayModeId` (§7 decision 5). Main thread only.
 */
public class DisplayFrameRateController(
    private val window: Window,
    private val config: Media3Config,
) : FrameRateController, AutoCloseable {
    private val displayManager: DisplayManager =
        checkNotNull(window.context.getSystemService(DisplayManager::class.java)) { "No DisplayManager" }
    private val display: Display? get() = displayManager.getDisplay(Display.DEFAULT_DISPLAY)

    private val current = MutableStateFlow<DisplayMode?>(null)
    private val supported = MutableStateFlow<List<DisplayMode>>(emptyList())
    private var originalModeId: Int? = null

    override val currentMode: StateFlow<DisplayMode?> = current.asStateFlow()
    override val supportedModes: StateFlow<List<DisplayMode>> = supported.asStateFlow()

    override val isSupported: Boolean
        get() {
            val mode = current.value
            val rates = supported.value
                .filter { mode != null && it.width == mode.width && it.height == mode.height }
                .map { it.refreshRate }
                .distinct()
            return config.isTv && rates.size >= 2
        }

    private val listener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit

        override fun onDisplayRemoved(displayId: Int) = Unit

        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) refresh()
        }
    }

    init {
        refresh()
        displayManager.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
    }

    /** Requests [mode] and waits until the display reports it (true) or 5 s pass (false). */
    override suspend fun switchTo(mode: DisplayMode): Boolean {
        val active = current.value
        if (originalModeId == null && active != null) originalModeId = active.id
        setPreferredMode(mode.id)
        refresh()
        return withTimeoutOrNull(SWITCH_TIMEOUT) { current.first { it?.id == mode.id } } != null
    }

    /** Requests the mode that was active before the first [switchTo], then forgets it; no-op without a switch. */
    override suspend fun restore() {
        val original = originalModeId ?: return
        originalModeId = null
        setPreferredMode(original)
    }

    override fun close() {
        displayManager.unregisterDisplayListener(listener)
    }

    private fun setPreferredMode(id: Int) {
        val attributes = window.attributes
        attributes.preferredDisplayModeId = id
        window.attributes = attributes
    }

    private fun refresh() {
        val display = display ?: return
        supported.value = display.supportedModes.map { it.toDisplayMode() }
        current.value = display.mode.toDisplayMode()
    }

    private fun Display.Mode.toDisplayMode(): DisplayMode = DisplayMode(
        modeId,
        physicalWidth,
        physicalHeight,
        refreshRate
    )

    private companion object {
        val SWITCH_TIMEOUT = 5.seconds
    }
}
