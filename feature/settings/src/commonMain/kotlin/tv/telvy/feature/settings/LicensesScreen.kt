package tv.telvy.feature.settings

import tv.telvy.core.designsystem.adaptive.safeContentPadding
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyLoading
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.FocusBleed
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.focus.focusBleed
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.licenses_empty
import tv.telvy.core.resources.licenses_no_text
import tv.telvy.core.resources.licenses_title
import tv.telvy.core.resources.licenses_version
import tv.telvy.core.resources.settings_back
import tv.telvy.core.ui.EmptyState
import tv.telvy.core.ui.component.ScreenBackHandler
import tv.telvy.core.ui.component.TelvyActionRow

private val LicenseBackKeys = setOf(Key.Back, Key.Escape)

/**
 * Open-source licenses (§3.8): a focusable list sorted by name; OK/click opens the license text as plain text
 * (scrollable with the D-pad). Back from the text returns to the same entry with focus restored. URLs are text only.
 */
@Composable
public fun LicensesScreen(catalog: LicenseCatalog, onBack: () -> Unit) {
    val entries by produceState<List<LicenseEntry>?>(null, catalog) {
        value = catalog.entries().sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }
    LicensesContent(entries, onBack)
}

/** [LicensesScreen] once loaded ([list] null while loading); [initialOpen] opens that entry's text (tests). */
@Composable
internal fun LicensesContent(list: List<LicenseEntry>?, onBack: () -> Unit, initialOpen: Int = -1) {
    var openIndex by rememberSaveable { mutableStateOf(initialOpen) }
    var lastOpened by rememberSaveable { mutableStateOf(-1) }
    val closeText = {
        lastOpened = openIndex
        openIndex = -1
    }
    // Back from the text, for a Back that never arrives as a key event (Android 16+): back to the list, not out.
    ScreenBackHandler(enabled = list != null && openIndex in list.indices, onBack = closeText)
    Column(
        Modifier.fillMaxSize().padding(safeContentPadding).testTag(LicensesTags.SCREEN),
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m)
        ) {
            TelvyButton(
                onClick = { if (openIndex >= 0) openIndex = -1 else onBack() },
                style = TelvyButtonStyle.Secondary,
                modifier = Modifier.testTag(LicensesTags.BACK),
            ) {
                TelvyText(stringResource(Res.string.settings_back))
            }
            TelvyText(stringResource(Res.string.licenses_title), style = TelvyTheme.typography.titleMedium)
        }
        when {
            list == null -> TelvyLoading()
            list.isEmpty() -> EmptyState(stringResource(Res.string.licenses_empty))
            openIndex in list.indices -> LicenseText(list[openIndex], closeText)
            else -> LicenseList(list, focusIndex = lastOpened) {
                lastOpened = it
                openIndex = it
            }
        }
    }
}

@Composable
private fun LicenseList(entries: List<LicenseEntry>, focusIndex: Int, onOpen: (Int) -> Unit) {
    val target = focusIndex.coerceIn(0, entries.lastIndex)
    val state = rememberLazyListState(initialFirstVisibleItemIndex = target)
    val requester = remember { FocusRequester() }
    LazyColumn(
        state = state,
        modifier = Modifier.fillMaxSize().testTag(LicensesTags.LIST).focusBleed(vertical = true).dpadFocusGroup(),
        contentPadding = PaddingValues(vertical = FocusBleed),
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
    ) {
        itemsIndexed(entries, key = { index, entry -> "$index:${entry.name}" }) { index, entry ->
            val version = entry.version?.let { stringResource(Res.string.licenses_version, it) }
            TelvyActionRow(
                label = entry.name,
                description = listOfNotNull(
                    version,
                    entry.licenseNames.joinToString().ifEmpty { null }
                ).joinToString(" · "),
                onClick = { onOpen(index) },
                modifier = Modifier.testTag(LicensesTags.entry(index))
                    .then(if (index == target) Modifier.initialFocus(requester) else Modifier),
            )
        }
    }
}

@Composable
private fun LicenseText(entry: LicenseEntry, onClose: () -> Unit) {
    val requester = remember { FocusRequester() }
    val text = entry.licenseText ?: stringResource(Res.string.licenses_no_text, entry.website.orEmpty())
    Box(
        Modifier
            .fillMaxSize()
            .testTag(LicensesTags.TEXT)
            .onKeyEvent { event ->
                if (event.key !in LicenseBackKeys) return@onKeyEvent false
                if (event.type == KeyEventType.KeyUp) onClose()
                true
            }
            .focusRequester(requester)
            .focusable()
            .verticalScroll(rememberScrollState()),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s)) {
            TelvyText(entry.name, style = TelvyTheme.typography.titleMedium)
            entry.website?.let { TelvyText(it, color = TelvyTheme.colors.onSurfaceVariant) }
            // Plain text, never HTML.
            TelvyText(text, style = TelvyTheme.typography.bodyMedium)
        }
    }
    LaunchedEffect(entry) {
        withFrameNanos { }
        runCatching { requester.requestFocus() }
    }
}

internal object LicensesTags {
    const val SCREEN = "licenses_screen"
    const val LIST = "licenses_list"
    const val TEXT = "licenses_text"
    const val BACK = "licenses_back"

    fun entry(index: Int): String = "licenses_entry_$index"
}
