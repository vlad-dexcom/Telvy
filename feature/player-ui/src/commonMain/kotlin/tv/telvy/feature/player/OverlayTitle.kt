package tv.telvy.feature.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.model.VideoId
import tv.telvy.core.ui.LocalVideoBranding
import tv.telvy.core.ui.VideoBranding

/**
 * third-party §3.6.3: the DeArrow title once it arrives (MediaMetadata keeps the YouTube [title]). `headlineMedium`,
 * max 2 lines with ellipsis, `onScrim` (player-overlay-restyle §3.3).
 */
@Composable
internal fun OverlayTitle(videoId: VideoId, title: String) {
    val brandingProvider = LocalVideoBranding.current
    val branding by produceState<VideoBranding?>(null, videoId, brandingProvider) {
        value = brandingProvider.branding(videoId)
    }
    TelvyText(
        branding?.title ?: title,
        style = TelvyTheme.typography.headlineMedium,
        color = TelvyTheme.colors.onScrim,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.testTag(PlayerTags.TITLE),
    )
}
