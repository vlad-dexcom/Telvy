package tv.telvy.core.ui.component

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.item_menu_more_options
import tv.telvy.core.ui.TelvyIcon
import kotlin.math.abs

/** One entry of an [ItemMenu] (continue-watching §3.6). */
public data class ItemMenuAction(val label: String, val icon: TelvyIcon? = null, val onClick: () -> Unit)

/**
 * Opens a menu for this item (continue-watching §3.6) on: a long press (touch, mouse primary button held), a
 * secondary (right) click, a held OK/Enter/DpadCenter for at least the platform long-press timeout
 * (`ViewConfiguration.longPressTimeoutMillis`), the Menu key (KEYCODE_MENU, the keyboard context-menu key) and
 * Shift+F10. A long press never also fires the item's click: the KeyUp/pointer-up that ends it is consumed, and the
 * held key never reaches the opened [ItemMenu]. Adds the accessibility long-click action and custom actions: "More
 * options" (opens the menu) and one per entry of [actions]; haptic feedback on a touch long press. Composes with the
 * card's own `clickable`/`focusHighlight` (pass it through the card's `modifier`).
 */
@Composable
public fun Modifier.itemMenu(
    enabled: Boolean = true,
    actions: List<ItemMenuAction> = emptyList(),
    onOpen: () -> Unit,
): Modifier {
    val open by rememberUpdatedState(onOpen)
    val scope = rememberCoroutineScope()
    val timeout = LocalViewConfiguration.current.longPressTimeoutMillis
    val haptics = LocalHapticFeedback.current
    val moreOptions = stringResource(Res.string.item_menu_more_options)
    val keys = LocalModalOpen.current.heldMenuKey
    val press = remember(keys) { HeldPress(keys) }
    if (!enabled) return this
    return this
        .semantics {
            onLongClick(moreOptions) {
                open()
                true
            }
            customActions = listOf(
                CustomAccessibilityAction(moreOptions) {
                    open()
                    true
                },
            ) + actions.map { action ->
                CustomAccessibilityAction(action.label) {
                    action.onClick()
                    true
                }
            }
        }
        .onFocusChanged { if (!it.hasFocus) press.cancel() }
        .onPreviewKeyEvent { event -> press.onKey(event, scope, timeout) { open() } }
        .pointerInput(timeout) {
            awaitEachGesture {
                // awaitFirstDown only reports primary presses: the secondary (right) click is read here.
                var down: PointerInputChange? = null
                while (down == null) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                        event.changes.forEach { it.consume() }
                        open()
                        return@awaitEachGesture
                    }
                    down = event.changes.firstOrNull { it.changedToDown() }
                        ?.takeIf { event.buttons.isPrimaryPressed || it.type != PointerType.Mouse }
                }
                val released = withTimeoutOrNull(timeout) { awaitReleaseOrSlop(down.id, viewConfiguration.touchSlop) }
                if (released != null) return@awaitEachGesture
                if (down.type == PointerType.Touch) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                open()
                consumeUntilUp()
            }
        }
}

/** Waits for the pointer to go up or move beyond [slop] (a scroll); returns Unit either way. */
@Suppress("ReturnCount")
private suspend fun AwaitPointerEventScope.awaitReleaseOrSlop(id: PointerId, slop: Float) {
    var origin: Offset? = null
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val change = event.changes.firstOrNull { it.id == id } ?: return
        val start = origin ?: change.previousPosition.also { origin = it }
        val moved = change.position - start
        if (!change.pressed || event.type == PointerEventType.Release) return
        if (abs(moved.x) > slop || abs(moved.y) > slop || change.isConsumed) return
    }
}

/** The rest of a long-press gesture: consumed, so the item's click never fires. */
private suspend fun AwaitPointerEventScope.consumeUntilUp() {
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        event.changes.forEach { it.consume() }
        if (event.changes.none { it.pressed }) return
    }
}

/** The OK/Enter press of one item, timed for the long press; [keys] records the key that opened a menu. */
private class HeldPress(private val keys: HeldMenuKey) {
    private var key: Key? = null
    private var job: Job? = null

    fun cancel() {
        job?.cancel()
        job = null
        key = null
    }

    fun onKey(event: KeyEvent, scope: CoroutineScope, timeout: Long, open: () -> Unit): Boolean {
        if (keys.consume(event)) return true
        val pressed = event.key
        return when {
            pressed in OpenKeys || pressed == Key.F10 && event.isShiftPressed -> {
                if (event.type == KeyEventType.KeyDown) open()
                true
            }
            pressed in EnterKeys -> {
                when (event.type) {
                    KeyEventType.KeyDown -> if (key == null) {
                        key = pressed
                        job = scope.launch {
                            delay(timeout)
                            key = null
                            job = null
                            keys.held = pressed
                            open()
                        }
                    }
                    KeyEventType.KeyUp -> if (key == pressed) cancel()
                }
                // The short press stays the item's click.
                false
            }
            else -> false
        }
    }
}

/**
 * UI-thread only: the OK/Enter key whose long press opened a menu and is not released yet. Its repeats and its KeyUp
 * are consumed wherever they arrive (the card, or the menu that took focus), so they never activate anything. One per
 * [ModalStack], i.e. per window (`TelvyApp` creates one stack per window), so windows never share a held key.
 */
internal class HeldMenuKey {
    var held: Key? = null

    fun consume(event: KeyEvent): Boolean {
        if (held == null || event.key != held) return false
        if (event.type == KeyEventType.KeyUp) held = null
        return true
    }
}

/**
 * For a menu or picker opened by [itemMenu] (account-switcher §3.4): consumes the repeats and the KeyUp of the
 * OK/Enter key whose long press opened it, so the held key never activates the row that took focus. Put it on the
 * opened layer (e.g. the [TelvySheet]'s `modifier`); leaving the composition forgets the held key. The state lives in
 * the window's [LocalModalOpen] stack.
 */
@Composable
public fun Modifier.itemMenuKeyGuard(): Modifier {
    val keys = LocalModalOpen.current.heldMenuKey
    DisposableEffect(keys) { onDispose { keys.held = null } }
    return onPreviewKeyEvent { keys.consume(it) }
}

/** Lines of the menu title (a video title can be very long). */
private const val TitleLines = 2

private val EnterKeys = setOf(Key.Enter, Key.NumPadEnter, Key.DirectionCenter)
private val OpenKeys = setOf(Key.Menu)

/**
 * The item menu (continue-watching §3.6): a [TelvySheet] with the default placement (bottom sheet on Phone, side
 * panel on TV/Desktop) titled [title] (at most [TitleLines] lines, ellipsized; the pane title is the whole [title]),
 * one [TelvyButton] row per action, focus on the first action. Back closes it
 * (Android 16+: through `ModalStack.handleBack`, as for every modal layer). The KeyUp of the press that opened it is
 * ignored. Selecting an action closes the menu, then runs the action.
 */
@Composable
public fun BoxScope.ItemMenu(title: String, actions: List<ItemMenuAction>, onDismissRequest: () -> Unit) {
    val first = remember { FocusRequester() }
    val dismiss by rememberUpdatedState(onDismissRequest)
    TelvySheet(
        title = null,
        defaultFocus = first,
        onDismissRequest = onDismissRequest,
        modifier = Modifier.itemMenuKeyGuard().semantics { paneTitle = title },
    ) {
        TelvyText(
            title,
            style = TelvyTheme.typography.titleLarge,
            color = TelvyTheme.colors.onSurface,
            maxLines = TitleLines,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = TelvyTheme.spacing.s).semantics { heading() },
        )
        actions.forEachIndexed { index, action ->
            TelvyButton(
                onClick = {
                    dismiss()
                    action.onClick()
                },
                modifier = Modifier.fillMaxWidth().then(if (index == 0) Modifier.focusRequester(first) else Modifier),
                style = TelvyButtonStyle.Secondary,
            ) {
                action.icon?.let { TelvyIcon(it, contentDescription = null) }
                TelvyText(action.label)
            }
        }
    }
}
