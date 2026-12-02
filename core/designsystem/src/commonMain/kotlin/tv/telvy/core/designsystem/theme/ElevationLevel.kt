package tv.telvy.core.designsystem.theme

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.invalidateMeasurement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import kotlin.math.floor

/** Tonal elevation levels (designsystem-v2 §3.5). */
public enum class ElevationLevel { Level0, Level1, Level2, Level3 }

/**
 * Tonal elevation: fill + optional `outline` hairline + neutral shadow (Phone / Desktop only; depth on TV comes
 * from tone). Reads the colours, strokes and device type of the nearest `TelvyTheme` / `TelvyRoot`.
 * [opaqueTopAspectRatio] (width / height): the content always covers a full-width top area of that aspect ratio
 * with opaque pixels (a card's thumbnail or its placeholder), so the fill skips it (tv-performance §3.4: one fill
 * less under every thumbnail).
 */
public fun Modifier.telvyElevation(level: ElevationLevel, shape: Shape, opaqueTopAspectRatio: Float? = null): Modifier =
    this then TelvyElevationElement(level, shape, opaqueTopAspectRatio)

private data class TelvyElevationElement(val level: ElevationLevel, val shape: Shape, val opaqueTop: Float?) :
    ModifierNodeElement<TelvyElevationNode>() {
    override fun create() = TelvyElevationNode(level, shape, opaqueTop)

    override fun update(node: TelvyElevationNode) {
        node.level = level
        node.shape = shape
        node.opaqueTop = opaqueTop
        node.invalidateMeasurement()
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "telvyElevation"
        properties["level"] = level
        properties["shape"] = shape
        properties["opaqueTopAspectRatio"] = opaqueTop
    }
}

private class TelvyElevationNode(var level: ElevationLevel, var shape: Shape, var opaqueTop: Float?) :
    Modifier.Node(), LayoutModifierNode, DrawModifierNode, CompositionLocalConsumerModifierNode {

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val placeable = measurable.measure(constraints)
        val isTv = currentValueOf(LocalAdaptiveInfo).deviceType == DeviceType.Tv
        val elevation = if (isTv) 0.dp else level.shadow
        return layout(placeable.width, placeable.height) {
            if (elevation == 0.dp) {
                placeable.place(0, 0)
            } else {
                placeable.placeWithLayer(0, 0) {
                    shadowElevation = elevation.toPx()
                    this.shape = this@TelvyElevationNode.shape
                    clip = false
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        val colors = currentValueOf(LocalTelvyColors)
        val fill = shape.createOutline(size, layoutDirection, this)
        val covered = opaqueTop?.let { (floor(size.width / it) - 1f).coerceIn(0f, size.height) } ?: 0f
        if (covered > 0f) {
            clipRect(top = covered) { drawOutline(fill, level.fill(colors)) }
        } else {
            drawOutline(fill, level.fill(colors))
        }
        if (level.hasBorder) {
            val hairline = currentValueOf(LocalTelvyStrokes).hairline.toPx()
            val inset = Size(size.width - hairline, size.height - hairline)
            translate(hairline / 2, hairline / 2) {
                drawOutline(shape.createOutline(inset, layoutDirection, this), colors.outline, style = Stroke(hairline))
            }
        }
        drawContent()
    }
}

private val ElevationLevel.shadow: Dp
    get() = when (this) {
        ElevationLevel.Level0, ElevationLevel.Level1 -> 0.dp
        ElevationLevel.Level2 -> 8.dp
        ElevationLevel.Level3 -> 16.dp
    }

private val ElevationLevel.hasBorder: Boolean
    get() = this == ElevationLevel.Level1 || this == ElevationLevel.Level3

private fun ElevationLevel.fill(colors: TelvyColors): Color = when (this) {
    ElevationLevel.Level0 -> colors.background
    ElevationLevel.Level1 -> colors.surface
    ElevationLevel.Level2 -> colors.surfaceVariant
    ElevationLevel.Level3 -> colors.surfaceActive
}
