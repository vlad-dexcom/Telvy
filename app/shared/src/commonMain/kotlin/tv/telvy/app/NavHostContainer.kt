package tv.telvy.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import tv.telvy.core.designsystem.focus.dpadFocusGroup

/**
 * The NavHost's container (update banner + NavHost): reports whether it holds focus and is the target of Right
 * from the vertical navigation ([focusRequester]), which returns to the element focused before Left
 * (navigation-restyle §3.5).
 */
@Composable
internal fun NavHostContainer(
    padding: PaddingValues,
    focusRequester: FocusRequester,
    onFocusChanged: (hasFocus: Boolean) -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .onFocusChanged { onFocusChanged(it.hasFocus) }
            .focusRequester(focusRequester)
            .restoreOnHorizontalEntryOnly()
            .dpadFocusGroup(),
        content = content,
    )
}

/**
 * Limits the following `dpadFocusGroup`'s focus restore to horizontal entries (Right from the vertical navigation,
 * navigation-restyle §3.4). A destination's own `requestFocus()` (initial focus, `FocusMemory` after Back) enters
 * with `Enter` and must not be redirected to an element of a destination that was left (AC-22); the bottom bar's Up
 * stays geometric (AC-21).
 */
private fun Modifier.restoreOnHorizontalEntryOnly(): Modifier = focusProperties {
    val restore = onEnter
    onEnter = {
        if (requestedFocusDirection == FocusDirection.Right || requestedFocusDirection == FocusDirection.Left) {
            restore()
        }
    }
}
