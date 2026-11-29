package tv.telvy.feature.update

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvySurface
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.update_banner_details
import tv.telvy.core.resources.update_banner_later
import tv.telvy.core.resources.update_banner_text
import tv.telvy.data.updater.UpdateState

/**
 * Non-modal "update available" banner, shown only while the startup auto-check found an update
 * ([UpdateState.Available] with `fromAutoCheck`; the service already drops a skipped version). It never requests
 * focus. "Details" calls [onOpen], "Later" skips the version.
 */
@Composable
public fun UpdateBanner(viewModel: UpdateViewModel, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsState()
    val available = state as? UpdateState.Available
    if (available == null || !available.fromAutoCheck) return
    TelvySurface(
        modifier = modifier.fillMaxWidth().testTag(UpdateTags.BANNER),
        color = TelvyTheme.colors.surfaceVariant,
        contentColor = TelvyTheme.colors.onSurfaceVariant,
    ) {
        Row(
            modifier = Modifier.dpadFocusGroup().padding(TelvyTheme.spacing.s),
            horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TelvyText(
                text = stringResource(Res.string.update_banner_text, available.release.version.toString()),
                modifier = Modifier.weight(1f),
            )
            TelvyButton(onClick = onOpen, modifier = Modifier.testTag(UpdateTags.BANNER_DETAILS)) {
                TelvyText(stringResource(Res.string.update_banner_details))
            }
            TelvyButton(
                onClick = viewModel::skip,
                style = TelvyButtonStyle.Secondary,
                modifier = Modifier.testTag(UpdateTags.BANNER_LATER),
            ) { TelvyText(stringResource(Res.string.update_banner_later)) }
        }
    }
}
