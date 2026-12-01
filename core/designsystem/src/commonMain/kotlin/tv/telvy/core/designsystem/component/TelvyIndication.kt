package tv.telvy.core.designsystem.component

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.invalidateDraw
import kotlinx.coroutines.launch
import tv.telvy.core.designsystem.theme.TelvyStates

/**
 * Hover and press feedback for mouse/touch: an [overlay] rectangle at `states.hoveredAlpha` / `states.pressedAlpha`
 * (clip the element to its shape first). Focus is deliberately not drawn here: it is drawn by `focusHighlight`, only
 * in Remote mode. Public so `:core:ui` focusables follow the same state matrix (cards-and-rows-restyle §3.5).
 */
public data class TelvyIndication(val overlay: Color, val states: TelvyStates) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): DelegatableNode =
        TelvyIndicationNode(interactionSource, overlay, states)
}

private class TelvyIndicationNode(
    private val interactionSource: InteractionSource,
    private val overlay: Color,
    private val states: TelvyStates,
) : Modifier.Node(), DrawModifierNode {
    private val hovers = mutableSetOf<HoverInteraction.Enter>()
    private val presses = mutableSetOf<PressInteraction.Press>()

    override fun onAttach() {
        coroutineScope.launch {
            interactionSource.interactions.collect { interaction ->
                track(interaction)
                invalidateDraw()
            }
        }
    }

    private fun track(interaction: Interaction) {
        when (interaction) {
            is HoverInteraction.Enter -> hovers += interaction
            is HoverInteraction.Exit -> hovers -= interaction.enter
            is PressInteraction.Press -> presses += interaction
            is PressInteraction.Release -> presses -= interaction.press
            is PressInteraction.Cancel -> presses -= interaction.press
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        val alpha = when {
            presses.isNotEmpty() -> states.pressedAlpha
            hovers.isNotEmpty() -> states.hoveredAlpha
            else -> return
        }
        drawRect(overlay.copy(alpha = alpha))
    }
}
