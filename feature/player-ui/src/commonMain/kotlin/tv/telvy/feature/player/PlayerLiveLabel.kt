package tv.telvy.feature.player

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import tv.telvy.core.ui.LiveBadge

/** LIVE in the chapter/time line: the shared [LiveBadge] (`live` fill, `onLive` text; player-overlay-restyle AC-8). */
@Composable
internal fun LiveLabel() {
    LiveBadge(Modifier.testTag(PlayerTags.LIVE))
}
