package tv.telvy.core.designsystem.focus

import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.input.InputMode
import tv.telvy.core.designsystem.input.LocalInputMode
import tv.telvy.core.designsystem.theme.LocalTelvyColors

/**
 * Draws a focus ring (`TelvyTheme.colors.focusRing`) and scales the element up (TV-style) while it is focused
 * AND [LocalInputMode] is [InputMode.Remote]. Draws nothing for Touch/Mouse.
 *
 * Place it before the focusable/clickable modifier it observes.
 */
public fun Modifier.focusHighlight(shape: Shape = RectangleShape, focusedScale: Float = 1.05f): Modifier =
    this then FocusHighlightElement(shape, focusedScale)

private data class FocusHighlightElement(
    val shape: Shape,
    val focusedScale: Float,
) : ModifierNodeElement<FocusHighlightNode>() {
    override fun create(): FocusHighlightNode = FocusHighlightNode(shape, focusedScale)

    override fun update(node: FocusHighlightNode) {
        node.shape = shape
        node.focusedScale = focusedScale
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "focusHighlight"
        properties["shape"] = shape
        properties["focusedScale"] = focusedScale
    }
}

private class FocusHighlightNode(
    var shape: Shape,
    var focusedScale: Float,
) : Modifier.Node(), FocusEventModifierNode, DrawModifierNode, CompositionLocalConsumerModifierNode {
    private var focused = false

    override fun onFocusEvent(focusState: FocusState) {
        if (focused != focusState.isFocused) {
            focused = focusState.isFocused
            invalidateDraw()
        }
    }

    // Composition locals read during draw are observed: a change of input mode or theme invalidates the draw.
    override fun ContentDrawScope.draw() {
        if (!focused || currentValueOf(LocalInputMode) != InputMode.Remote) {
            drawContent()
            return
        }
        val ringColor = currentValueOf(LocalTelvyColors).focusRing
        scale(focusedScale) {
            this@draw.drawContent()
            val outline = shape.createOutline(size, layoutDirection, this)
            drawOutline(outline, ringColor, style = Stroke(width = RingWidth.toPx()))
        }
    }

    private companion object {
        val RingWidth = 3.dp
    }
}
