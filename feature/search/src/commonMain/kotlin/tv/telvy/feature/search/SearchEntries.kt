package tv.telvy.feature.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.focus.FocusBleed
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.focus.focusBleed
import tv.telvy.core.designsystem.focus.withFocusBleed
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.search_history_clear
import tv.telvy.core.resources.search_history_remove
import tv.telvy.core.resources.search_history_title
import tv.telvy.core.resources.search_suggestions_title
import tv.telvy.core.ui.SectionHeader
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.core.ui.TelvyIconButton
import tv.telvy.core.ui.component.TelvyActionRow
import tv.telvy.core.ui.component.TelvyTone

/**
 * Suggestions and history (screens-restyle §3.6): each entry a [TelvyActionRow] with a leading `Search`
 * (suggestion) or `History` (history) icon; a history entry's remove action is a trailing [TelvyIconButton], a
 * separate focus target to its right; "Clear history" is an Error-tone row. Down from the last entry goes to
 * [chips].
 */
@Composable
@Suppress("LongParameterList") // Private UI: state, focus targets, modifier and the bottom safe area.
internal fun Entries(
    state: SearchUiState,
    viewModel: SearchViewModel,
    first: FocusRequester,
    chips: FocusRequester,
    modifier: Modifier,
    bottomPadding: Dp = 0.dp,
) {
    val lastDown = Modifier.focusProperties { down = chips }
    // Edge to edge (designsystem-v2 §3.5a): the list runs to the screen bottom with the safe area as padding.
    val padding = PaddingValues(bottom = bottomPadding)
    LazyColumn(
        modifier = modifier.testTag(SearchTags.ENTRIES).focusBleed(padding, FocusBleed)
            .dpadFocusGroup(),
        contentPadding = padding.withFocusBleed(FocusBleed),
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
    ) {
        var firstPending = true
        fun Modifier.firstEntry(): Modifier =
            if (firstPending) focusRequester(first).also { firstPending = false } else this
        if (state.suggestions.isNotEmpty()) {
            sectionTitle(Res.string.search_suggestions_title)
            state.suggestions.forEachIndexed { index, suggestion ->
                val isLast = state.history.isEmpty() && index == state.suggestions.lastIndex
                val entryModifier = Modifier.firstEntry().then(if (isLast) lastDown else Modifier)
                item(key = "suggestion:$suggestion") {
                    TelvyActionRow(
                        label = suggestion,
                        onClick = { viewModel.submit(suggestion) },
                        modifier = entryModifier.testTag(SearchTags.suggestion(suggestion)),
                        leading = { EntryIcon(TelvyIcon.Search, SearchTags.SUGGESTION_ICON) },
                    )
                }
            }
        }
        if (state.history.isNotEmpty()) {
            sectionTitle(Res.string.search_history_title)
            state.history.forEach { entry ->
                val entryModifier = Modifier.firstEntry()
                item(key = "history:$entry") {
                    HistoryEntry(
                        entry = entry,
                        onClick = { viewModel.submit(entry) },
                        onRemove = { viewModel.removeFromHistory(entry) },
                        modifier = entryModifier,
                    )
                }
            }
            item(key = "clear") {
                TelvyActionRow(
                    label = stringResource(Res.string.search_history_clear),
                    onClick = viewModel::clearHistory,
                    modifier = lastDown.testTag(SearchTags.CLEAR_HISTORY),
                    tone = TelvyTone.Error,
                )
            }
        }
    }
}

/** A history row; Right goes to its remove button and Left from there back to the row (§3.6). */
@Composable
private fun HistoryEntry(entry: String, onClick: () -> Unit, onRemove: () -> Unit, modifier: Modifier) {
    val row = remember { FocusRequester() }
    val remove = remember { FocusRequester() }
    TelvyActionRow(
        label = entry,
        onClick = onClick,
        modifier = modifier
            .focusRequester(row)
            .focusProperties { right = remove }
            .testTag(SearchTags.history(entry)),
        leading = { EntryIcon(TelvyIcon.History, SearchTags.HISTORY_ICON) },
        trailing = {
            TelvyIconButton(
                icon = TelvyIcon.Close,
                contentDescription = stringResource(Res.string.search_history_remove, entry),
                onClick = onRemove,
                modifier = Modifier
                    .testTag(SearchTags.remove(entry))
                    .focusRequester(remove)
                    .focusProperties { left = row },
            )
        },
    )
}

@Composable
private fun EntryIcon(icon: TelvyIcon, tag: String) {
    TelvyIcon(
        icon,
        contentDescription = null,
        tint = TelvyTheme.colors.onSurfaceVariant,
        modifier = Modifier.testTag(tag),
    )
}

private fun LazyListScope.sectionTitle(title: StringResource) {
    item(key = "title:${title.key}") { SectionHeader(stringResource(title)) }
}
