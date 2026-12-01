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
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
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
 * Number of shown modal layers ([TelvyDialog], [TelvySheet]); provided by `TelvyApp` through [LocalModalOpen]. Global
 * key handlers return `false` without acting while [isOpen] (screens-restyle §3.1, AC-3a).
 */
@Stable
public class ModalOpenCounter private constructor(private val counting: Boolean) {
    public constructor() : this(counting = true)

    /** Shown modal layers; always 0 for [None]. */
    public var count: Int by mutableIntStateOf(0)
        private set

    public val isOpen: Boolean get() = count > 0

    internal fun open() {
        if (counting) count++
    }

    internal fun close() {
        if (counting) count--
    }

    public companion object {
        /** The default of [LocalModalOpen] outside `TelvyApp`: never counts. */
        public val None: ModalOpenCounter = ModalOpenCounter(counting = false)
    }
}

/** The app's [ModalOpenCounter]; a no-op counter ([ModalOpenCounter.None]) when nothing provides one. */
public val LocalModalOpen: ProvidableCompositionLocal<ModalOpenCounter> =
    staticCompositionLocalOf { ModalOpenCounter.None }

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
 * with [inputGuard], [onUserInput], [LocalModalOpen] and the enter fade.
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
    content: @Composable BoxScope.() -> Unit,
) {
    val counter = LocalModalOpen.current
    DisposableEffect(counter) {
        counter.open()
        onDispose { counter.close() }
    }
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
    LaunchedEffect(defaultFocus) { runCatching { defaultFocus.requestFocus() } }
    val motion = TelvyTheme.motion
    val alpha = remember { Animatable(if (motion.reduced) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (!motion.reduced) alpha.animateTo(1f, tween(motion.mediumMillis, easing = motion.decelerate))
    }
    CompositionLocalProvider(LocalOnLevel3 provides true) {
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
                .onFocusChanged { focus ->
                    if (!focus.hasFocus) scope.launch { runCatching { defaultFocus.requestFocus() } }
                }
                .dpadFocusTrap(DpadDirection.Up, DpadDirection.Down, DpadDirection.Left, DpadDirection.Right),
        ) {
            if (scrim) Box(Modifier.matchParentSize().background(TelvyTheme.colors.scrim))
            content()
        }
    }
}
