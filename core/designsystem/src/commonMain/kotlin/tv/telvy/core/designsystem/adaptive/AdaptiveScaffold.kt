package tv.telvy.core.designsystem.adaptive

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** Places [navigation] as a bottom bar, rail or side menu per [LocalAdaptiveInfo] and [content] beside it. */
@Composable
public fun AdaptiveScaffold(
    navigation: @Composable (NavigationLayout) -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable (PaddingValues) -> Unit,
) {
    val info = LocalAdaptiveInfo.current
    when (val layout = info.navigationLayout) {
        NavigationLayout.BottomBar -> Column(modifier) {
            Box(Modifier.weight(1f)) { content(info.contentPadding) }
            navigation(layout)
        }
        NavigationLayout.NavigationRail, NavigationLayout.SideMenu -> Row(modifier) {
            navigation(layout)
            Box(Modifier.weight(1f)) { content(info.contentPadding) }
        }
    }
}
