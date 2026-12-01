package tv.telvy.feature.update

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.update_banner_details
import tv.telvy.core.resources.update_banner_later
import tv.telvy.core.resources.update_banner_text
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.core.ui.component.TelvyNotice
import tv.telvy.core.ui.component.TelvyTone
import tv.telvy.data.updater.UpdateState

/**
 * Non-modal "update available" banner, shown only while the startup auto-check found an update
 * ([UpdateState.Available] with `fromAutoCheck`; the service already drops a skipped version). It never requests
 * focus and is not a focus trap. "Details" calls [onOpen], "Later" skips the version. screens-restyle §3.11: a
 * `TelvyNotice(Info)` with the `SystemUpdate` icon, Details as the Primary pill and Later as the Secondary pill.
 */
@Composable
public fun UpdateBanner(viewModel: UpdateViewModel, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsState()
    val available = state as? UpdateState.Available
    if (available == null || !available.fromAutoCheck) return
    UpdateBannerContent(available.release.version.toString(), onOpen, viewModel::skip, modifier)
}

/** The banner for [version], which comes only from the verified manifest; it is shown as plain text (AC-59). */
@Composable
internal fun UpdateBannerContent(version: String, onOpen: () -> Unit, onLater: () -> Unit, modifier: Modifier) {
    TelvyNotice(
        text = stringResource(Res.string.update_banner_text, version),
        modifier = modifier.fillMaxWidth().testTag(UpdateTags.BANNER),
        tone = TelvyTone.Info,
        icon = TelvyIcon.SystemUpdate,
    ) {
        TelvyButton(onClick = onOpen, modifier = Modifier.testTag(UpdateTags.BANNER_DETAILS)) {
            TelvyText(stringResource(Res.string.update_banner_details))
        }
        TelvyButton(
            onClick = onLater,
            style = TelvyButtonStyle.Secondary,
            modifier = Modifier.testTag(UpdateTags.BANNER_LATER),
        ) { TelvyText(stringResource(Res.string.update_banner_later)) }
    }
}
