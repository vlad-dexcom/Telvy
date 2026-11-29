package tv.telvy.feature.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.DpadDirection
import tv.telvy.core.designsystem.focus.dpadFocusTrap
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.player_menu_audio
import tv.telvy.core.resources.player_menu_codec
import tv.telvy.core.resources.player_menu_quality
import tv.telvy.core.resources.player_menu_row
import tv.telvy.core.resources.player_menu_speed
import tv.telvy.core.resources.player_menu_subtitles
import tv.telvy.core.resources.player_settings
import tv.telvy.player.api.AudioPreference
import tv.telvy.player.api.CodecPreference
import tv.telvy.player.api.PlayerState
import tv.telvy.player.api.SubtitlePreference
import tv.telvy.player.api.VideoQualityPreference

@Composable
internal fun BoxScope.PlayerMenuPanel(
    state: PlayerUiState,
    menu: PlayerMenu,
    actions: PlayerActions,
    asBottomSheet: Boolean,
) {
    val entries = menuEntries(state, menu, actions.viewModel)
    val spacing = TelvyTheme.spacing
    val panel = Modifier.background(TelvyTheme.colors.surface)
    val placement = if (asBottomSheet) {
        Modifier.align(Alignment.BottomCenter).fillMaxWidth().testTag(PlayerTags.MENU_SHEET)
    } else {
        Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(MenuWidth)
            .padding(LocalAdaptiveInfo.current.contentPadding).testTag(PlayerTags.MENU_PANEL)
    }
    Column(
        modifier = placement.then(panel)
            .dpadFocusTrap(DpadDirection.Up, DpadDirection.Down, DpadDirection.Left, DpadDirection.Right)
            .verticalScroll(rememberScrollState())
            .padding(spacing.m),
        verticalArrangement = Arrangement.spacedBy(spacing.s),
    ) {
        TelvyText(menuTitle(menu), style = TelvyTheme.typography.titleMedium)
        val focusIndex = entries.indexOfFirst { it.selected }.coerceAtLeast(0)
        entries.forEachIndexed { index, entry ->
            val requester = remember(menu, index) { FocusRequester() }
            TelvyButton(
                onClick = entry.onSelect,
                style = if (entry.selected) TelvyButtonStyle.Primary else TelvyButtonStyle.Secondary,
                modifier = Modifier.fillMaxWidth().testTag(PlayerTags.menuEntry(index))
                    .let { if (index == focusIndex) it.initialFocus(requester) else it },
            ) { TelvyText(entry.label, style = TelvyTheme.typography.labelLarge) }
        }
    }
}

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

internal class MenuEntry(val label: String, val selected: Boolean, val onSelect: () -> Unit)

@Composable
internal fun menuEntries(state: PlayerUiState, menu: PlayerMenu, vm: PlayerViewModel): List<MenuEntry> {
    val player = state.player
    val tracks = player.tracks
    val current = player.current
    return when (menu) {
        PlayerMenu.Main -> mainMenuItems(player).map { item ->
            val value = currentValue(player, item)
            val label = if (value.isEmpty()) {
                menuTitle(item)
            } else {
                stringResource(Res.string.player_menu_row, menuTitle(item), value)
            }
            MenuEntry(label, selected = false) { vm.openMenu(item) }
        }
        PlayerMenu.Quality -> qualityEntries(player, vm)
        PlayerMenu.Codec -> codecEntries(player, vm)
        PlayerMenu.AudioTrack -> tracks.audioTracks.mapIndexed { i, t ->
            MenuEntry(audioLabel(t, i), t.id == current?.audioTrack) { vm.selectAudio(AudioPreference.Track(t.id)) }
        }
        PlayerMenu.Speed -> PlayerViewModel.Speeds.map { speed ->
            MenuEntry(speedLabel(speed), speed == player.speed) { vm.selectSpeed(speed) }
        }
        PlayerMenu.Subtitles -> listOf(
            MenuEntry(subtitlesOffLabel(), current?.subtitle == null) { vm.selectSubtitles(SubtitlePreference.Off) },
        ) + tracks.subtitles.map { option ->
            MenuEntry(subtitleLabel(option), option.id == current?.subtitle) {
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
    val auto = MenuEntry(autoQualityLabel(player.current), fixed == null) {
        vm.selectQuality(VideoQualityPreference.Auto())
    }
    return listOf(auto) + player.tracks.qualities.map { q ->
        MenuEntry(q.label(), q == fixed) { vm.selectQuality(VideoQualityPreference.Fixed(q)) }
    }
}

@Composable
private fun codecEntries(player: PlayerState, vm: PlayerViewModel): List<MenuEntry> {
    val preferred = (player.preferences?.codec as? CodecPreference.Prefer)?.codec
    val auto = MenuEntry(codecLabel(null), preferred == null) { vm.selectCodec(CodecPreference.Auto) }
    return listOf(auto) + player.tracks.codecs.map { c ->
        MenuEntry(codecLabel(c), c == preferred) { vm.selectCodec(CodecPreference.Prefer(c)) }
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
