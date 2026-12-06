package tv.telvy.core.ui.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tv.telvy.core.designsystem.focus.DpadDirection
import tv.telvy.core.designsystem.focus.dpadFocusTrap
import tv.telvy.core.designsystem.theme.TelvyTheme
import kotlin.time.Duration

/** Visual weight of a dialog action or notice (screens-restyle §3.1 "Tones"). */
public enum class TelvyTone { Neutral, Info, Warning, Error }

/**
 * The ordered stack of shown modal layers ([TelvyDialog], [TelvySheet], and the remote pairing prompt), provided by
 * `TelvyApp` through [LocalModalOpen] (screens-restyle §3.1). Only the [top][isTop] layer reclaims focus, so stacked
 * layers never take focus from each other; when it closes, the next one becomes top and takes focus back. Layers
 * registered with `alwaysOnTop` (the pairing prompt, §3.10) stay above every other layer, whenever they appeared.
 * Global key handlers return `false` without acting while [isOpen] (AC-3a).
 *
 * D-pad focus never leaves the top layer (remote-control §3.8): besides each layer's own trap, [guardKey] (the app
 * root's outermost key observer) keeps every key that arrives while focus is outside the top layer from acting below it
 * and moves focus into the layer, and [focusTop] lets the app's fallback focus park focus on the top layer instead of
 * the app root.
 */
@Stable
public class ModalStack {
    private val layers = mutableStateListOf<ModalLayerToken>()

    /** The window's held item-menu key ([itemMenu], [itemMenuKeyGuard]). */
    internal val heldMenuKey: HeldMenuKey = HeldMenuKey()

    /** Shown modal layers. */
    public val count: Int get() = layers.size

    public val isOpen: Boolean get() = layers.isNotEmpty()

    /** True when [layer] is the topmost shown layer: the last `alwaysOnTop` one, else the last one opened. */
    public fun isTop(layer: ModalLayerToken): Boolean = top() === layer

    /**
     * A platform Back that did not arrive as a key event (Android 16+ with targetSdk 36+ delivers the remote's and the
     * gesture's Back only to `OnBackPressedDispatcher`; on phones in touch mode the dialog has no focus). Routes it to
     * the top layer, which applies the same rules as its Back key: nothing before its `inputGuard` has elapsed, else
     * its dismiss request when `dismissOnBack`. Returns true (consumed) whenever a layer is shown, so the screen below
     * (e.g. the NavHost) never sees it; false when no layer is shown.
     */
    public fun handleBack(): Boolean {
        val layer = top() ?: return false
        layer.onBack?.invoke()
        return true
    }

    /**
     * The app root's outermost key guard (`onPreviewKeyEvent`, before any focused element sees the key). While a layer
     * is shown and focus is outside the top layer (on the app root, on the screen below or on a layer below), the key
     * never acts there: a KeyDown moves focus to the layer's default focus, every key is consumed, and Back/Escape
     * acts like the layer's own Back key (on the KeyUp of a KeyDown seen here, after its `inputGuard`). Returns false
     * (no effect) while no layer is shown or the top layer holds focus.
     */
    public fun guardKey(event: KeyEvent): Boolean {
        val layer = top()
        val back = event.key in BackKeys
        // A guarded Back belongs to the layer that saw its KeyDown; a new top layer never acts on its KeyUp.
        if (layer !== guardedLayer) {
            guardedBack.clear()
            guardedLayer = layer
        }
        return when {
            layer == null -> false
            // A Back whose KeyDown arrived here acts on its KeyUp, even if focus returned to the layer in between.
            back && event.type == KeyEventType.KeyUp && guardedBack.remove(event.key) -> {
                layer.onBack?.invoke()
                true
            }
            layer.hasFocus -> false
            else -> {
                if (event.type == KeyEventType.KeyDown) {
                    if (back) guardedBack += event.key
                    layer.takeFocus?.invoke()
                }
                true
            }
        }
    }

    /** Moves focus to the top layer's default focus; false when no layer is shown or it cannot take focus. */
    public fun focusTop(): Boolean = top()?.takeFocus?.invoke() ?: false

    private val guardedBack = mutableSetOf<Key>()

    /** The top layer when [guardedBack] was last valid; see [guardKey]. */
    private var guardedLayer: ModalLayerToken? = null

    private fun top(): ModalLayerToken? = layers.lastOrNull { it.alwaysOnTop } ?: layers.lastOrNull()

    internal fun push(layer: ModalLayerToken) {
        layers += layer
    }

    internal fun remove(layer: ModalLayerToken) {
        layers -= layer
    }

    public companion object {
        /** The default of [LocalModalOpen] when nothing provides one (previews, isolated tests). */
        public val Default: ModalStack = ModalStack()
    }
}

/** One shown modal layer in a [ModalStack]; see [rememberModalLayer]. */
public class ModalLayerToken internal constructor(internal val alwaysOnTop: Boolean) {
    /** The layer's guard-aware Back action, used by [ModalStack.handleBack]; set by the shared modal layer. */
    internal var onBack: (() -> Unit)? = null

    /** Whether focus is inside the layer; plain field, updated by its focus events. */
    internal var hasFocus: Boolean = false

    /** Moves focus into the layer (its default focus, else its first focusable); true when it holds focus after. */
    internal var takeFocus: (() -> Boolean)? = null
}

/** Focus to [defaultFocus], else into the layer ([layerFocus], its first focusable); true when it holds focus after. */
private fun ModalLayerToken.focusInside(defaultFocus: FocusRequester, layerFocus: FocusRequester): Boolean =
    runCatching { defaultFocus.requestFocus() }.getOrDefault(false) ||
        runCatching { layerFocus.requestFocus() }.getOrDefault(false) ||
        hasFocus

/**
 * Registers the calling composable as a modal layer of [LocalModalOpen] while it is composed and returns its token;
 * use [ModalStack.isTop] to act only while it is the top layer. Modal layers built outside [TelvyDialog]/[TelvySheet]
 * must register, so the dialogs and sheets below them yield focus.
 */
@Composable
public fun rememberModalLayer(alwaysOnTop: Boolean = false): ModalLayerToken {
    val stack = LocalModalOpen.current
    val token = remember(stack, alwaysOnTop) { ModalLayerToken(alwaysOnTop) }
    DisposableEffect(stack, token) {
        stack.push(token)
        onDispose { stack.remove(token) }
    }
    return token
}

/** The app's [ModalStack]; [ModalStack.Default] when nothing provides one. */
public val LocalModalOpen: ProvidableCompositionLocal<ModalStack> = staticCompositionLocalOf { ModalStack.Default }

/**
 * The [ModalLayerToken] of the [TelvyDialog]/[TelvySheet] around the caller, null outside one. Content that must act
 * only while its layer is the top one (account-switcher AC-24) checks `LocalModalOpen.current.isTop(it)`.
 */
public val LocalModalLayer: ProvidableCompositionLocal<ModalLayerToken?> = staticCompositionLocalOf { null }

/** True inside a dialog or sheet (level 3, `surfaceActive`): [TelvyRowNote] switches to `onSurfaceVariant`. */
internal val LocalOnLevel3: ProvidableCompositionLocal<Boolean> = staticCompositionLocalOf { false }

private val BackKeys = setOf(Key.Back, Key.Escape)

/**
 * Key handling of a modal layer (after its children): Back/Escape is always consumed and acts on the KeyUp of a KeyDown
 * seen after the guard ([armed]); D-pad moves bubble (to the root's `dpadNavigation`, trapped by the layer); every
 * other key is consumed.
 */
private fun modalKey(event: KeyEvent, backDown: MutableSet<Key>, armed: () -> Boolean, onBack: () -> Unit): Boolean =
    when {
        event.key in BackKeys -> {
            when (event.type) {
                KeyEventType.KeyDown -> if (armed()) backDown += event.key
                KeyEventType.KeyUp -> if (backDown.remove(event.key)) onBack()
            }
            true
        }
        DpadDirection.fromKey(event.key) != null -> false
        else -> true
    }

/**
 * The shared modal behaviour of [TelvyDialog] and [TelvySheet] on a layer sized by [modifier]: scrim, D-pad focus
 * trap, pointer blocking, focus on [defaultFocus] when shown and whenever the layer loses focus, key blocking, Back
 * with [inputGuard], [onUserInput], registration in [LocalModalOpen] and the enter fade. Focus is reclaimed only while
 * this layer is the top of the [ModalStack].
 */
@Suppress("LongParameterList", "LongMethod") // Internal: the union of the dialog and sheet behaviour in one place.
@Composable
internal fun ModalLayer(
    paneTitle: String?,
    defaultFocus: FocusRequester,
    onDismissRequest: () -> Unit,
    dismissOnBack: Boolean,
    inputGuard: Duration,
    onUserInput: (() -> Unit)?,
    scrim: Boolean,
    modifier: Modifier,
    alwaysOnTop: Boolean = false,
    content: @Composable BoxScope.() -> Unit,
) {
    val stack = LocalModalOpen.current
    val layer = rememberModalLayer(alwaysOnTop)
    val scope = rememberCoroutineScope()
    val dismiss by rememberUpdatedState(onDismissRequest)
    val dismissable by rememberUpdatedState(dismissOnBack)
    val userInput by rememberUpdatedState(onUserInput)
    var armed by remember { mutableStateOf(inputGuard <= Duration.ZERO) }
    if (!armed) {
        LaunchedEffect(Unit) {
            delay(inputGuard)
            armed = true
        }
    }
    // Back keys whose KeyDown came after the guard: the matching KeyUp dismisses once (a held Back acts once).
    val backDown = remember { mutableSetOf<Key>() }
    // The same rule for a Back that reaches the app only through the platform dispatcher (ModalStack.handleBack).
    SideEffect { layer.onBack = { if (armed && dismissable) dismiss() } }
    // ModalStack.guardKey/focusTop: focus back into the layer when a key arrives while focus is outside it.
    val layerFocus = remember { FocusRequester() }
    SideEffect { layer.takeFocus = { layer.focusInside(defaultFocus, layerFocus) } }
    // Focus on appearing and whenever this layer becomes the top again (a layer above it closed).
    // Read in the effect (after this layer registered), so the first request is not delayed by a frame.
    LaunchedEffect(defaultFocus) {
        snapshotFlow { stack.isTop(layer) }.collect { top -> if (top) runCatching { defaultFocus.requestFocus() } }
    }
    val motion = TelvyTheme.motion
    val alpha = remember { Animatable(if (motion.reduced) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (!motion.reduced) alpha.animateTo(1f, tween(motion.mediumMillis, easing = motion.decelerate))
    }
    CompositionLocalProvider(LocalOnLevel3 provides true, LocalModalLayer provides layer) {
        Box(
            modifier
                .graphicsLayer { this.alpha = alpha.value }
                .semantics {
                    isTraversalGroup = true
                    if (paneTitle != null) this.paneTitle = paneTitle
                }
                // Pointer input never reaches the content below; every event inside restarts timeouts.
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            awaitPointerEvent(PointerEventPass.Initial)
                            userInput?.invoke()
                        }
                    }
                }
                .onPreviewKeyEvent {
                    userInput?.invoke()
                    false
                }
                .onKeyEvent { event ->
                    modalKey(event, backDown, armed = { armed }, onBack = { if (dismissable) dismiss() })
                }
                // The screen below may take focus (e.g. the player overlay): take it back before the next frame.
                // Only the top layer does, so a layer above this one (a dialog, the pairing prompt) keeps its focus.
                .onFocusChanged { focus ->
                    layer.hasFocus = focus.hasFocus
                    if (!focus.hasFocus && stack.isTop(layer)) {
                        scope.launch { if (stack.isTop(layer)) runCatching { defaultFocus.requestFocus() } }
                    }
                }
                .focusRequester(layerFocus)
                .dpadFocusTrap(DpadDirection.Up, DpadDirection.Down, DpadDirection.Left, DpadDirection.Right),
        ) {
            if (scrim) Box(Modifier.matchParentSize().background(TelvyTheme.colors.scrim))
            content()
        }
    }
}
