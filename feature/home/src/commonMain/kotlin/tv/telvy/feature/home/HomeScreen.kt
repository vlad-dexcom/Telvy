package tv.telvy.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyMessage
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.model.VideoId
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.action_refresh
import tv.telvy.core.resources.home_category_gaming
import tv.telvy.core.resources.home_category_live
import tv.telvy.core.resources.home_category_movies_and_trailers
import tv.telvy.core.resources.home_category_music
import tv.telvy.core.resources.home_category_podcasts
import tv.telvy.core.resources.home_empty
import tv.telvy.core.ui.ContentRow
import tv.telvy.core.ui.VideoCard
import tv.telvy.data.youtube.api.TrendingCategory

/**
 * Home (features-public §3.4, §3.9): one [ContentRow] per visible trending category. A row requests its first page
 * when it is composed (scrolled into view) and further pages near its end. On TV and Desktop the first card of the
 * first row takes focus once; returning from another route restores the row's own focus instead. TV overscan comes
 * from the app's content padding.
 */
@Composable
public fun HomeScreen(viewModel: HomeViewModel, onOpenVideo: (VideoId) -> Unit, modifier: Modifier = Modifier) {
    val state by viewModel.state.collectAsState()
    if (state.sections.isEmpty()) {
        TelvyMessage(
            text = stringResource(Res.string.home_empty),
            modifier = modifier.testTag(HomeTags.EMPTY),
            actionLabel = stringResource(Res.string.action_refresh),
            onAction = viewModel::refresh,
        )
        return
    }
    val focusFirstCard = LocalAdaptiveInfo.current.deviceType != DeviceType.Phone
    var initialFocusDone by rememberSaveable { mutableStateOf(!focusFirstCard) }
    val firstCard = remember { FocusRequester() }
    val firstCategory = state.sections.first().category
    LazyColumn(
        modifier = modifier.fillMaxSize().testTag(HomeTags.LIST).dpadFocusGroup(restoreFocus = false),
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m),
    ) {
        items(state.sections, key = { it.category.name }) { section ->
            val category = section.category
            ContentRow(
                title = stringResource(category.title),
                state = section.items,
                key = { it.id },
                onLoadMore = { viewModel.loadMore(category) },
                onRetry = { viewModel.retry(category) },
                modifier = Modifier.testTag(HomeTags.row(category)),
            ) { video ->
                val first = !initialFocusDone && category == firstCategory && video == section.items.items.first()
                VideoCard(
                    video = video,
                    onClick = { onOpenVideo(video.id) },
                    modifier = Modifier.testTag(HomeTags.card(video.id))
                        .then(if (first) Modifier.initialFocus(firstCard) else Modifier)
                        .onFocusChanged { if (it.isFocused) initialFocusDone = true },
                )
            }
        }
        // Reloads every row and re-checks hidden (empty or broken) categories (AC-14a).
        item(key = RefreshKey) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                TelvyButton(
                    onClick = viewModel::refresh,
                    style = TelvyButtonStyle.Secondary,
                    modifier = Modifier.testTag(HomeTags.REFRESH),
                ) {
                    TelvyText(stringResource(Res.string.action_refresh))
                }
            }
        }
    }
}

private const val RefreshKey = "tv.telvy.feature.home:refresh"

internal val TrendingCategory.title: StringResource
    get() = when (this) {
        TrendingCategory.Live -> Res.string.home_category_live
        TrendingCategory.Music -> Res.string.home_category_music
        TrendingCategory.Gaming -> Res.string.home_category_gaming
        TrendingCategory.MoviesAndTrailers -> Res.string.home_category_movies_and_trailers
        TrendingCategory.Podcasts -> Res.string.home_category_podcasts
    }

/** Test tags of the home screen nodes. */
internal object HomeTags {
    const val LIST = "home_list"
    const val EMPTY = "home_empty"
    const val REFRESH = "home_refresh"

    fun row(category: TrendingCategory): String = "home_row_${category.name}"

    fun card(id: VideoId): String = "home_card_${id.value}"
}
