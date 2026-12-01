@file:Suppress("TooManyFunctions") // Menu rows and the menuEntries builders of one panel.

package tv.telvy.feature.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.component.TelvyIndication
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.DpadDirection
import tv.telvy.core.designsystem.focus.FocusBleed
import tv.telvy.core.designsystem.focus.dpadFocusTrap
import tv.telvy.core.designsystem.focus.focusBleed
import tv.telvy.core.designsystem.focus.focusHighlight
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.theme.ElevationLevel
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.designsystem.theme.telvyElevation
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.player_menu_audio
import tv.telvy.core.resources.player_menu_codec
import tv.telvy.core.resources.player_menu_quality
import tv.telvy.core.resources.player_menu_row
import tv.telvy.core.resources.player_menu_speed
import tv.telvy.core.resources.player_menu_subtitles
import tv.telvy.core.resources.player_settings
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.player.api.AudioPreference
import tv.telvy.player.api.CodecPreference
import tv.telvy.player.api.PlayerState
import tv.telvy.player.api.SubtitlePreference
import tv.telvy.player.api.VideoQualityPreference

/**
 * Menu presentation (player-overlay-restyle §3.7): a side panel at the end on TV/Desktop, a bottom sheet (max 60 % of
 * the window height) on Phone; both `telvyElevation(Level3)`, trapping D-pad focus and scrolling. A back header in
 * submenus; rows show ✓ + `primary` text for the selection, never a fill. Initial focus: the selected entry.
 */
@Suppress("LongMethod")
@Composable
internal fun BoxScope.PlayerMenuPanel(
    state: PlayerUiState,
    menu: PlayerMenu,
    actions: PlayerActions,
    asBottomSheet: Boolean,
    obstacles: CueObstacles,
) {
    val entries = menuEntries(state, menu, actions.viewModel)
    val shapes = TelvyTheme.shapes
    val spacing = TelvyTheme.spacing
    val placement = if (asBottomSheet) {
        val shape = (shapes.large as? CornerBasedShape)
            ?.copy(bottomStart = CornerSize(0.dp), bottomEnd = CornerSize(0.dp)) ?: shapes.large
        Modifier.align(Alignment.BottomCenter).fillMaxWidth().maxHeightFraction(SheetMaxHeightFraction)
            .cueObstacle(obstacles, CueObstacle.Bottom)
            .telvyElevation(ElevationLevel.Level3, shape)
            .testTag(PlayerTags.MENU_SHEET)
    } else {
        Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(LocalAdaptiveInfo.current.contentPadding)
            .width(MenuWidth)
            .cueObstacle(obstacles, CueObstacle.End)
            .telvyElevation(ElevationLevel.Level3, shapes.large)
            .testTag(PlayerTags.MENU_PANEL)
    }
    Column(
        modifier = placement
            .dpadFocusTrap(DpadDirection.Up, DpadDirection.Down, DpadDirection.Left, DpadDirection.Right)
            .padding(vertical = FocusBleed),
    ) {
        if (asBottomSheet) {
            Box(
                Modifier.align(Alignment.CenterHorizontally).size(HandleWidth, HandleHeight)
                    .background(TelvyTheme.colors.outlineStrong, shapes.pill),
            )
        }
        key(menu) {
            Column(
                modifier = Modifier.focusBleed(vertical = true).verticalScroll(rememberScrollState())
                    .padding(vertical = FocusBleed).padding(horizontal = spacing.m),
                verticalArrangement = Arrangement.spacedBy(spacing.xs),
            ) {
                MenuHeader(menu, actions)
                val focusIndex = entries.indexOfFirst { it.selected }.coerceAtLeast(0)
                val mainItems = if (menu == PlayerMenu.Main) mainMenuItems(state.player) else emptyList()
                entries.forEachIndexed { index, entry ->
                    val requester = remember { FocusRequester() }
                    val modifier = Modifier.testTag(PlayerTags.menuEntry(index))
                        .let { if (index == focusIndex) it.initialFocus(requester) else it }
                    val item = mainItems.getOrNull(index)
                    if (item != null) {
                        MainMenuRow(item, entry, modifier)
                    } else {
                        ChoiceMenuRow(entry, modifier)
                    }
                }
            }
        }
    }
}

@Composable
private fun MenuHeader(menu: PlayerMenu, actions: PlayerActions) {
    val colors = TelvyTheme.colors
    if (menu == PlayerMenu.Main) {
        TelvyText(
            menuTitle(menu),
            style = TelvyTheme.typography.titleLarge,
            color = colors.onSurface,
            modifier = Modifier.padding(vertical = TelvyTheme.spacing.s),
        )
    } else {
        MenuRow(
            onClick = actions.withActivity { actions.viewModel.openMenu(PlayerMenu.Main) },
            modifier = Modifier.testTag(PlayerTags.MENU_BACK),
        ) {
            TelvyIcon(TelvyIcon.ArrowBack, contentDescription = null, size = rowIconSize(), tint = colors.onSurface)
            TelvyText(menuTitle(menu), style = TelvyTheme.typography.titleLarge, color = colors.onSurface)
        }
    }
}

/** Main row: icon, title, current value (`onSurfaceVariant`), chevron; read as one "Speed: 1×" phrase. */
@Composable
private fun MainMenuRow(item: PlayerMenu, entry: MenuEntry, modifier: Modifier) {
    val colors = TelvyTheme.colors
    val value = entry.value.orEmpty()
    val description = if (value.isEmpty()) {
        entry.label
    } else {
        stringResource(Res.string.player_menu_row, entry.label, value)
    }
    MenuRow(
        onClick = entry.onSelect,
        modifier = modifier.semantics { contentDescription = description },
    ) {
        TelvyIcon(item.icon(), contentDescription = null, size = rowIconSize(), tint = colors.onSurfaceVariant)
        TelvyText(entry.label, style = TelvyTheme.typography.labelLarge, color = colors.onSurface, maxLines = 1)
        // The value takes the rest, end-aligned against the chevron, and is the part that ellipsizes.
        if (value.isEmpty()) {
            Spacer(Modifier.weight(1f))
        } else {
            TelvyText(
                value,
                style = TelvyTheme.typography.labelLarge.copy(textAlign = TextAlign.End),
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        TelvyIcon(
            TelvyIcon.ChevronRight,
            contentDescription = null,
            size = rowIconSize(),
            tint = colors.onSurfaceVariant,
        )
    }
}

/** Submenu row: the label, and ✓ + `primary` text when selected (the ✓ space is always reserved). */
@Composable
private fun ChoiceMenuRow(entry: MenuEntry, modifier: Modifier) {
    val colors = TelvyTheme.colors
    val color = if (entry.selected) colors.primary else colors.onSurface
    MenuRow(onClick = entry.onSelect, modifier = modifier, selected = entry.selected) {
        TelvyText(
            entry.label,
            style = TelvyTheme.typography.labelLarge,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        val size = rowIconSize()
        if (entry.selected) {
            TelvyIcon(
                TelvyIcon.Check,
                contentDescription = null,
                size = size,
                tint = colors.primary,
                modifier = Modifier.testTag(PlayerTags.MENU_CHECK),
            )
        } else {
            Spacer(Modifier.size(size))
        }
    }
}

/**
 * Menu row container (§3.7): full width, min height 48 dp (× 1.25 on TV), `shapes.medium`, transparent fill, focus
 * ring via `focusHighlight`, hover/press via [TelvyIndication]. [selected] non-null makes it a radio button.
 */
@Composable
private fun MenuRow(
    onClick: () -> Unit,
    modifier: Modifier,
    selected: Boolean? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val shape = TelvyTheme.shapes.medium
    val indication = TelvyIndication(TelvyTheme.colors.onSurface, TelvyTheme.states)
    val tv = LocalAdaptiveInfo.current.deviceType == DeviceType.Tv
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = if (tv) RowMinHeight * TvScale else RowMinHeight)
            .focusHighlight(shape)
            .clip(shape)
            .then(
                if (selected != null) {
                    Modifier.selectable(
                        selected = selected,
                        role = Role.RadioButton,
                        interactionSource = null,
                        indication = indication,
                        onClick = onClick,
                    )
                } else {
                    Modifier.clickable(
                        role = Role.Button,
                        interactionSource = null,
                        indication = indication,
                        onClick = onClick,
                    )
                },
            )
            .padding(horizontal = TelvyTheme.spacing.m),
        horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
private fun rowIconSize() = if (LocalAdaptiveInfo.current.deviceType == DeviceType.Tv) 24.dp * TvScale else 24.dp

private fun PlayerMenu.icon(): TelvyIcon = when (this) {
    PlayerMenu.Quality -> TelvyIcon.Quality
    PlayerMenu.Codec -> TelvyIcon.Settings
    PlayerMenu.AudioTrack -> TelvyIcon.AudioTrack
    PlayerMenu.Speed -> TelvyIcon.Speed
    PlayerMenu.Subtitles, PlayerMenu.Main -> TelvyIcon.Subtitles
}

/** Measures with at most [fraction] of the incoming max height (the Phone sheet's 60 % cap). */
private fun Modifier.maxHeightFraction(fraction: Float): Modifier = layout { measurable, constraints ->
    val max = if (constraints.hasBoundedHeight) (constraints.maxHeight * fraction).toInt() else constraints.maxHeight
    val placeable = measurable.measure(constraints.copy(minHeight = 0, maxHeight = max))
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

private const val SheetMaxHeightFraction = 0.6f
private val RowMinHeight = 48.dp
private val HandleWidth = 32.dp
private val HandleHeight = 4.dp

@Composable
internal fun menuTitle(menu: PlayerMenu): String = stringResource(
    when (menu) {
        PlayerMenu.Main -> Res.string.player_settings
        PlayerMenu.Quality -> Res.string.player_menu_quality
        PlayerMenu.Codec -> Res.string.player_menu_codec
        PlayerMenu.AudioTrack -> Res.string.player_menu_audio
        PlayerMenu.Speed -> Res.string.player_menu_speed
        PlayerMenu.Subtitles -> Res.string.player_menu_subtitles
    },
)

/** One menu row: [label] (the title in Main), the Main row's current [value], selection and action. */
internal class MenuEntry(
    val label: String,
    val value: String? = null,
    val selected: Boolean,
    val onSelect: () -> Unit,
)

@Composable
internal fun menuEntries(state: PlayerUiState, menu: PlayerMenu, vm: PlayerViewModel): List<MenuEntry> {
    val player = state.player
    val tracks = player.tracks
    val current = player.current
    return when (menu) {
        PlayerMenu.Main -> mainMenuItems(player).map { item ->
            MenuEntry(menuTitle(item), currentValue(player, item), selected = false) { vm.openMenu(item) }
        }
        PlayerMenu.Quality -> qualityEntries(player, vm)
        PlayerMenu.Codec -> codecEntries(player, vm)
        PlayerMenu.AudioTrack -> tracks.audioTracks.mapIndexed { i, t ->
            MenuEntry(audioLabel(t, i), selected = t.id == current?.audioTrack) {
                vm.selectAudio(AudioPreference.Track(t.id))
            }
        }
        PlayerMenu.Speed -> PlayerViewModel.Speeds.map { speed ->
            MenuEntry(speedLabel(speed), selected = speed == player.speed) { vm.selectSpeed(speed) }
        }
        PlayerMenu.Subtitles -> listOf(
            MenuEntry(subtitlesOffLabel(), selected = current?.subtitle == null) {
                vm.selectSubtitles(SubtitlePreference.Off)
            },
        ) + tracks.subtitles.map { option ->
            MenuEntry(subtitleLabel(option), selected = option.id == current?.subtitle) {
                vm.selectSubtitles(SubtitlePreference.Track(option.id))
            }
        }
    }
}

/** The value shown next to a main menu row, e.g. "Auto (1080p60)". */
@Composable
private fun currentValue(player: PlayerState, item: PlayerMenu): String {
    val prefs = player.preferences
    val tracks = player.tracks
    val current = player.current
    return when (item) {
        PlayerMenu.Quality -> (prefs?.quality as? VideoQualityPreference.Fixed)?.quality?.label()
            ?: autoQualityLabel(current)
        PlayerMenu.Codec -> codecLabel((prefs?.codec as? CodecPreference.Prefer)?.codec)
        PlayerMenu.AudioTrack -> tracks.audioTracks.withIndex()
            .firstOrNull { it.value.id == current?.audioTrack }?.let { audioLabel(it.value, it.index) }
            .orEmpty()
        PlayerMenu.Speed -> speedLabel(player.speed)
        PlayerMenu.Subtitles -> tracks.subtitles.firstOrNull { it.id == current?.subtitle }
            ?.let { subtitleLabel(it) } ?: subtitlesOffLabel()
        PlayerMenu.Main -> ""
    }
}

@Composable
private fun qualityEntries(player: PlayerState, vm: PlayerViewModel): List<MenuEntry> {
    val fixed = (player.preferences?.quality as? VideoQualityPreference.Fixed)?.quality
    val auto = MenuEntry(autoQualityLabel(player.current), selected = fixed == null) {
        vm.selectQuality(VideoQualityPreference.Auto())
    }
    return listOf(auto) + player.tracks.qualities.map { q ->
        MenuEntry(q.label(), selected = q == fixed) { vm.selectQuality(VideoQualityPreference.Fixed(q)) }
    }
}

@Composable
private fun codecEntries(player: PlayerState, vm: PlayerViewModel): List<MenuEntry> {
    val preferred = (player.preferences?.codec as? CodecPreference.Prefer)?.codec
    val auto = MenuEntry(codecLabel(null), selected = preferred == null) { vm.selectCodec(CodecPreference.Auto) }
    return listOf(auto) + player.tracks.codecs.map { c ->
        MenuEntry(codecLabel(c), selected = c == preferred) { vm.selectCodec(CodecPreference.Prefer(c)) }
    }
}

/** Main menu rows (§3.7.3 step 6): Quality and Codec are hidden for live items and when only one choice exists. */
internal fun mainMenuItems(player: PlayerState): List<PlayerMenu> = buildList {
    val tracks = player.tracks
    if (!player.isLive && tracks.qualities.size > 1) add(PlayerMenu.Quality)
    if (!player.isLive && tracks.codecs.size > 1) add(PlayerMenu.Codec)
    if (tracks.audioTracks.size > 1) add(PlayerMenu.AudioTrack)
    add(PlayerMenu.Speed)
    add(PlayerMenu.Subtitles)
}
