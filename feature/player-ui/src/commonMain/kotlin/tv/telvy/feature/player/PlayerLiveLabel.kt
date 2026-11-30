package tv.telvy.feature.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.video_live_badge

/** LIVE label above the player controls: `live` fill, `onLive` text (designsystem-v2 AC-14). */
@Composable
internal fun LiveLabel() {
    TelvyText(
        stringResource(Res.string.video_live_badge),
        style = TelvyTheme.typography.labelLarge,
        color = TelvyTheme.colors.onLive,
        modifier = Modifier.background(TelvyTheme.colors.live).padding(horizontal = TelvyTheme.spacing.s)
            .testTag(PlayerTags.LIVE),
    )
}
