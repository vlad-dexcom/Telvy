package tv.telvy.feature.remote

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.action_retry
import tv.telvy.core.resources.remote_link_back
import tv.telvy.core.resources.remote_link_error
import tv.telvy.core.resources.remote_link_error_not_running
import tv.telvy.core.resources.remote_link_error_rate_limited
import tv.telvy.core.resources.remote_link_instructions
import tv.telvy.core.resources.remote_link_title
import tv.telvy.core.resources.state_loading
import tv.telvy.data.remote.api.LinkCodeState
import tv.telvy.data.remote.api.RemoteControl
import tv.telvy.data.remote.api.RemoteError

/** "123456789012" → "123 456 789 012". */
internal fun groupLinkCode(digits: String): String = digits.chunked(LinkCodeGroup).joinToString(" ")

private const val LinkCodeGroup = 3

/**
 * Full-screen "Link with TV code" page (route `RemoteLinkCodeRoute`, remote-control §3.8). Collects
 * [RemoteControl.linkCodes] while shown (a new code every 4 min); leaving the screen stops the collection. A failure
 * shows a message and Retry.
 */
@Composable
public fun RemoteLinkCodeScreen(remote: RemoteControl, onBack: () -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    var state by remember { mutableStateOf<LinkCodeState>(LinkCodeState.Loading) }
    LaunchedEffect(remote, attempt) {
        state = LinkCodeState.Loading
        remote.linkCodes().collect { state = it }
    }
    val back = remember { FocusRequester() }
    val retry = remember { FocusRequester() }
    Column(
        Modifier.fillMaxSize().padding(TelvyTheme.spacing.l).dpadFocusGroup(),
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.l, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        TelvyText(stringResource(Res.string.remote_link_title), style = TelvyTheme.typography.titleLarge)
        TelvyText(
            stringResource(Res.string.remote_link_instructions),
            style = TelvyTheme.typography.bodyLarge.copy(textAlign = TextAlign.Center),
        )
        when (val current = state) {
            LinkCodeState.Loading -> TelvyText(
                stringResource(Res.string.state_loading),
                style = TelvyTheme.typography.titleMedium,
                modifier = Modifier.testTag(RemoteTags.LINK_LOADING),
            )
            is LinkCodeState.Code -> TelvyText(
                groupLinkCode(current.digits),
                style = TelvyTheme.typography.displayLarge,
                modifier = Modifier.testTag(RemoteTags.LINK_CODE).semantics { liveRegion = LiveRegionMode.Polite },
            )
            is LinkCodeState.Failed -> {
                TelvyText(
                    stringResource(
                        when (current.error) {
                            RemoteError.RateLimited -> Res.string.remote_link_error_rate_limited
                            RemoteError.NotRunning -> Res.string.remote_link_error_not_running
                            else -> Res.string.remote_link_error
                        },
                    ),
                    style = TelvyTheme.typography.titleMedium.copy(textAlign = TextAlign.Center),
                    modifier = Modifier.testTag(RemoteTags.LINK_ERROR),
                )
                TelvyButton(
                    onClick = { attempt++ },
                    modifier = Modifier.testTag(RemoteTags.LINK_RETRY).initialFocus(retry),
                ) {
                    TelvyText(stringResource(Res.string.action_retry))
                }
            }
        }
        TelvyButton(
            onClick = onBack,
            style = TelvyButtonStyle.Secondary,
            modifier = Modifier.testTag(RemoteTags.LINK_BACK).initialFocus(back),
        ) {
            TelvyText(stringResource(Res.string.remote_link_back))
        }
    }
}
