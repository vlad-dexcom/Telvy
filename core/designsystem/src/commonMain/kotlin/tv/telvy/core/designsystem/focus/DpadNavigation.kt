package tv.telvy.core.designsystem.focus

import androidx.compose.foundation.focusGroup
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.KeyInputModifierNode
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalFocusManager
import kotlinx.coroutines.launch

/**
 * Root modifier: a D-pad/arrow KeyDown that no focused child consumed moves focus in that direction
 * via `FocusManager.moveFocus`. Children (e.g. text fields) get the key first.
 */
public fun Modifier.dpadNavigation(): Modifier = this then DpadNavigationElement

private data object DpadNavigationElement : ModifierNodeElement<DpadNavigationNode>() {
    override fun create(): DpadNavigationNode = DpadNavigationNode()

    override fun update(node: DpadNavigationNode): Unit = Unit

    override fun InspectorInfo.inspectableProperties() {
        name = "dpadNavigation"
    }
}

private class DpadNavigationNode : Modifier.Node(), KeyInputModifierNode, CompositionLocalConsumerModifierNode {
    override fun onKeyEvent(event: KeyEvent): Boolean {
        val direction = DpadDirection.fromKey(event.key)
        return event.type == KeyEventType.KeyDown &&
            direction != null &&
            currentValueOf(LocalFocusManager).moveFocus(direction.toFocusDirection())
    }

    override fun onPreKeyEvent(event: KeyEvent): Boolean = false
}

/**
 * A row/grid/section: groups children for focus search and, when [restoreFocus] is true, re-entering
 * the group focuses the last focused child (`focusRestorer`) instead of the geometrically closest one.
 */
public fun Modifier.dpadFocusGroup(restoreFocus: Boolean = true): Modifier =
    if (restoreFocus) focusRestorer().focusGroup() else focusGroup()

/** Focus cannot leave this element in any of [directions]; other directions work normally. */
public fun Modifier.dpadFocusTrap(vararg directions: DpadDirection): Modifier {
    val trapped = directions.map { it.toFocusDirection() }.toSet()
    return focusProperties {
        onExit = { if (requestedFocusDirection in trapped) cancelFocusChange() }
    }.focusGroup()
}

/** Requests focus for [requester] once, after first composition (initial focus on a screen). */
public fun Modifier.initialFocus(requester: FocusRequester): Modifier =
    focusRequester(requester) then InitialFocusElement(requester)

private data class InitialFocusElement(val requester: FocusRequester) : ModifierNodeElement<InitialFocusNode>() {
    override fun create(): InitialFocusNode = InitialFocusNode(requester)

    override fun update(node: InitialFocusNode) {
        node.requester = requester
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "initialFocus"
    }
}

private class InitialFocusNode(var requester: FocusRequester) : Modifier.Node() {
    private var requested = false

    override fun onAttach() {
        if (requested) return
        requested = true
        // Deferred until the current composition is applied, so the focus target below is attached.
        coroutineScope.launch { requester.requestFocus() }
    }
}
