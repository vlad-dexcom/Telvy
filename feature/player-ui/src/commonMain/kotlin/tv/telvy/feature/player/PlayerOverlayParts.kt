package tv.telvy.feature.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.component.TelvyIndication
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.focusHighlight
import tv.telvy.core.designsystem.theme.ElevationLevel
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.designsystem.theme.telvyElevation
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.VideoId
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.player_hint_hide
import tv.telvy.core.resources.player_hint_move
import tv.telvy.core.resources.player_hint_seek_hold
import tv.telvy.core.resources.player_hint_select
import tv.telvy.core.resources.player_key_back
import tv.telvy.core.resources.player_key_ok
import tv.telvy.core.ui.TelvyIcon

/**
 * Large gold play/pause (player-overlay-restyle §3.3.1, §7 decision 2): the `TelvyIconButton` recipe with a `primary`
 * fill, `onPrimary` icon, [CircleShape], `focusHighlight` (double ring, Remote only) and [TelvyIndication]; 64 dp
 * (80 dp on TV) with a 32 dp (40 dp) icon. [modifier] comes first, so a `focusRequester`/`testTag` there apply to
 * the focusable node.
 */
@Composable
internal fun PlayPauseButton(
    icon: TelvyIcon,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tv = LocalAdaptiveInfo.current.deviceType == DeviceType.Tv
    val colors = TelvyTheme.colors
    Box(
        modifier = modifier
            .semantics(mergeDescendants = true) { this.contentDescription = contentDescription }
            .size(if (tv) PlayPauseSizeTv else PlayPauseSize)
            .focusHighlight(CircleShape)
            .clip(CircleShape)
            .background(colors.primary, CircleShape)
            .clickable(
                role = Role.Button,
                interactionSource = null,
                indication = TelvyIndication(colors.onPrimary, TelvyTheme.states),
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        TelvyIcon(icon, contentDescription = null, size = if (tv) 40.dp else 32.dp, tint = colors.onPrimary)
    }
}

/** Size of the standard `TelvyIconButton` circle on this device type (cards-and-rows-restyle §3.6). */
@Composable
internal fun iconButtonSize(): Dp = if (LocalAdaptiveInfo.current.deviceType == DeviceType.Tv) 48.dp else 40.dp

/**
 * Toast for "Skipped" and "Resumed at" (player-overlay-restyle §3.5): a pill on `telvyElevation(Level3)`, an optional
 * [icon] in `primary`, the text in `onSurface`; one merged node with a polite live region. Not focusable.
 */
@Composable
internal fun PlayerToast(text: String, modifier: Modifier = Modifier, icon: TelvyIcon? = null) {
    val colors = TelvyTheme.colors
    val spacing = TelvyTheme.spacing
    Row(
        modifier = modifier
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
            .telvyElevation(ElevationLevel.Level3, TelvyTheme.shapes.pill)
            .padding(horizontal = spacing.m, vertical = spacing.s),
        horizontalArrangement = Arrangement.spacedBy(spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) TelvyIcon(icon, contentDescription = null, size = 20.dp, tint = colors.primary)
        TelvyText(text, style = TelvyTheme.typography.labelLarge, color = colors.onSurface)
    }
}

/**
 * TV key hints under the seek bar (player-overlay-restyle §3.8): not focusable; each hint is one node whose content
 * description is the key and its action ("OK Select"). [seekBarFocused] switches to the seek hints.
 */
@Composable
internal fun KeyHintsBar(seekBarFocused: Boolean, modifier: Modifier = Modifier) {
    val ok = stringResource(Res.string.player_key_ok)
    val back = stringResource(Res.string.player_key_back)
    // A null key is the ◀ ▶ cap, drawn with icons (the glyphs fall back to emoji on some fonts).
    val hints = buildList<Pair<String?, String>> {
        if (seekBarFocused) {
            add(null to stringResource(Res.string.player_hint_seek_hold))
        } else {
            add(ok to stringResource(Res.string.player_hint_select))
            add(null to stringResource(Res.string.player_hint_move))
        }
        add(back to stringResource(Res.string.player_hint_hide))
    }
    val spacing = TelvyTheme.spacing
    Row(
        modifier = modifier.testTag(PlayerTags.KEY_HINTS),
        horizontalArrangement = Arrangement.spacedBy(spacing.l),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        hints.forEach { (key, action) -> KeyHint(key, action) }
    }
}

@Composable
private fun KeyHint(key: String?, action: String) {
    val colors = TelvyTheme.colors
    val spacing = TelvyTheme.spacing
    val shape = TelvyTheme.shapes.pill
    val label = TelvyTheme.typography.labelSmall
    Row(
        modifier = Modifier.clearAndSetSemantics {
            contentDescription = listOf(key ?: ArrowKeys, action).joinToString(separator = " ")
        },
        horizontalArrangement = Arrangement.spacedBy(spacing.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier.border(TelvyTheme.strokes.hairline, colors.outlineStrong, shape)
                .padding(horizontal = spacing.s, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (key != null) {
                TelvyText(key, style = label, color = colors.onScrim, maxLines = 1)
            } else {
                val size = with(LocalDensity.current) { label.lineHeight.toPx().toDp() }
                TelvyIcon(
                    TelvyIcon.ChevronRight,
                    contentDescription = null,
                    size = size,
                    tint = colors.onScrim,
                    modifier = Modifier.graphicsLayer { scaleX = -1f },
                )
                TelvyIcon(TelvyIcon.ChevronRight, contentDescription = null, size = size, tint = colors.onScrim)
            }
        }
        TelvyText(action, style = TelvyTheme.typography.labelMedium, color = colors.onScrim, maxLines = 1)
    }
}

/**
 * Window-space edges the cue must stay clear of (player-overlay-restyle §3.9): the top of the bottom panel/sheet and
 * the start of an end-side column (Skip/Up next, side menu). Written from `onGloballyPositioned` and read only in the
 * cue's layout, so a change re-places the cue without recomposition. Obstacles inside the overlay count only while
 * [overlayShown]: the hidden overlay stays composed but is not placed (tv-performance F4), so it never reports that
 * it went away.
 */
@Stable
internal class CueObstacles {
    private val bottoms = mutableStateMapOf<Any, Edge>()
    private val ends = mutableStateMapOf<Any, Edge>()

    /** Window position of the area the cue is placed in. */
    var origin: Offset by mutableStateOf(Offset.Zero)

    /** False while the overlay is hidden; its obstacles are ignored then. */
    var overlayShown: Boolean by mutableStateOf(true)

    /** Highest top edge of a bottom obstacle, or null. */
    val bottom: Float? get() = bottoms.values.active().minOrNull()

    /** Leftmost start edge of an end obstacle, or null. */
    val end: Float? get() = ends.values.active().minOrNull()

    private fun Collection<Edge>.active(): List<Float> = filter { overlayShown || !it.inOverlay }.map { it.value }

    fun update(key: Any, kind: CueObstacle, inOverlay: Boolean, bounds: LayoutCoordinates) {
        val rect = bounds.boundsInWindow()
        when (kind) {
            CueObstacle.Bottom -> Edge(rect.top, inOverlay).let { if (bottoms[key] != it) bottoms[key] = it }
            CueObstacle.End -> Edge(rect.left, inOverlay).let { if (ends[key] != it) ends[key] = it }
        }
    }

    fun remove(key: Any) {
        bottoms.remove(key)
        ends.remove(key)
    }

    private data class Edge(val value: Float, val inOverlay: Boolean)
}

internal enum class CueObstacle { Bottom, End }

/**
 * Registers this element's window bounds as a [kind] obstacle while it is attached; [inOverlay] marks an element of
 * the overlay, which counts only while [CueObstacles.overlayShown].
 */
internal fun Modifier.cueObstacle(obstacles: CueObstacles, kind: CueObstacle, inOverlay: Boolean = false): Modifier =
    this then CueObstacleElement(obstacles, kind, inOverlay)

private data class CueObstacleElement(val obstacles: CueObstacles, val kind: CueObstacle, val inOverlay: Boolean) :
    ModifierNodeElement<CueObstacleNode>() {
    override fun create() = CueObstacleNode(obstacles, kind, inOverlay)

    override fun update(node: CueObstacleNode) {
        if (node.obstacles !== obstacles || node.kind != kind || node.inOverlay != inOverlay) {
            node.obstacles.remove(node)
        }
        node.obstacles = obstacles
        node.kind = kind
        node.inOverlay = inOverlay
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "cueObstacle"
        properties["kind"] = kind
        properties["inOverlay"] = inOverlay
    }
}

private class CueObstacleNode(var obstacles: CueObstacles, var kind: CueObstacle, var inOverlay: Boolean) :
    Modifier.Node(), GlobalPositionAwareModifierNode {
    override fun onGloballyPositioned(coordinates: LayoutCoordinates) =
        obstacles.update(this, kind, inOverlay, coordinates)

    override fun onDetach() = obstacles.remove(this)
}

/** Spoken/semantic name of the arrow key cap (a symbol, not a word: the same in every locale). */
private const val ArrowKeys = "◀ ▶"
private val PlayPauseSize = 64.dp
private val PlayPauseSizeTv = 80.dp

/** Everything the overlay needs from [PlayerScreen] besides the state. */
internal class OverlayHooks(
    val onOpenChannel: (ChannelId) -> Unit,
    val onOpenDetails: ((VideoId) -> Unit)?,
    val pictureInPicture: PictureInPictureControl?,
    val fullscreen: FullscreenControl?,
    val isFullscreen: Boolean,
    /** remote-sender §3.8: the phone's cast button, placed before Settings in the Phone top bar; null hides it. */
    val castButton: (@Composable () -> Unit)? = null,
)
