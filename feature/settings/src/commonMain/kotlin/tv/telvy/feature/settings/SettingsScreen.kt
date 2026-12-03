package tv.telvy.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.adaptive.WindowWidthSizeClass
import tv.telvy.core.designsystem.adaptive.safeContentPadding
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.FocusBleed
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.focus.focusBleed
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.focus.withFocusBleed
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.navigation.SettingsSectionRoute
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.settings_back
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.core.ui.component.ScreenBackHandler
import tv.telvy.core.ui.component.TelvyActionRow
import tv.telvy.core.ui.paneGap

private val SectionListWidth = 280.dp

/**
 * Settings (§3.5). TV, Desktop and expanded phones: the section list on the left and the selected section's rows on
 * the right; compact phones: only the section list, a tap pushes [SettingsSectionRoute]. Navigation requests of
 * [viewModel] (SignInRoute, UpdateRoute, LicensesRoute) and section routes go to [onNavigate].
 * [linkedTvsSection] is the content of [SettingsSection.LinkedTvs] (remote-sender §3.11, phones); null hides it.
 * [remoteControlSection] is the content of [SettingsSection.RemoteControl] (remote-control §3.11); null hides the
 * section. A non-null [requestedSection] is selected once, then [onRequestedSectionShown] is called
 * (account-switcher §3.3).
 */
@Suppress("LongParameterList") // settings-feature §3.5 plus the additive account-switcher §3.3 request.
@Composable
public fun SettingsScreen(
    viewModel: SettingsViewModel,
    onNavigate: (Any) -> Unit,
    modifier: Modifier = Modifier,
    requestedSection: SettingsSection? = null,
    onRequestedSectionShown: () -> Unit = {},
    linkedTvsSection: (@Composable () -> Unit)? = null,
    remoteControlSection: (@Composable () -> Unit)? = null,
) {
    val state by viewModel.state.collectAsState()
    // account-switcher §3.3: "Manage accounts" opens Settings at Accounts once; without a request nothing changes.
    val shown by rememberUpdatedState(onRequestedSectionShown)
    LaunchedEffect(requestedSection) {
        if (requestedSection != null) {
            viewModel.selectSection(requestedSection)
            shown()
        }
    }
    val info = LocalAdaptiveInfo.current
    val compact = info.deviceType == DeviceType.Phone && info.windowSizeClass.width == WindowWidthSizeClass.Compact
    val sections = visibleSections(remoteControlSection != null, linkedTvsSection != null)
    SettingsEffects(viewModel, onNavigate)
    Box(modifier.fillMaxSize().testTag(SettingsTags.SCREEN)) {
        if (compact) {
            CompactSectionList(sections, state.selectedSection, viewModel, onNavigate)
        } else {
            TwoPanes(sections, state, viewModel, remoteControlSection, linkedTvsSection)
        }
        MessageBar(state.message, viewModel, Modifier.align(Alignment.BottomCenter))
    }
}

/** One section on a compact phone ([SettingsSectionRoute]), with a Back button. */
@Composable
public fun SettingsSectionScreen(
    section: SettingsSection,
    viewModel: SettingsViewModel,
    onNavigate: (Any) -> Unit,
    onBack: () -> Unit,
    linkedTvsSection: (@Composable () -> Unit)? = null,
) {
    val state by viewModel.state.collectAsState()
    SettingsEffects(viewModel, onNavigate)
    LaunchedEffect(section) { viewModel.selectSection(section) }
    Box(Modifier.fillMaxSize().testTag(SettingsTags.SCREEN)) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.m)
            ) {
                TelvyButton(
                    onClick = onBack,
                    style = TelvyButtonStyle.Secondary,
                    modifier = Modifier.testTag(SettingsTags.BACK)
                ) {
                    TelvyText(stringResource(Res.string.settings_back))
                }
                TelvyText(stringResource(section.title), style = TelvyTheme.typography.titleMedium)
            }
            Pane(
                section,
                state,
                viewModel,
                sectionRequester = null,
                modifier = Modifier.weight(1f),
                linkedTvsSection = linkedTvsSection,
            )
        }
        state.confirmation?.let { ConfirmationDialog(it, viewModel) }
        MessageBar(state.message, viewModel, Modifier.align(Alignment.BottomCenter))
    }
}

/** Navigation collection, the platform file pickers, and cancelling a running backup when the screen goes (AC-34). */
@Composable
private fun SettingsEffects(viewModel: SettingsViewModel, onNavigate: (Any) -> Unit) {
    val navigate by rememberUpdatedState(onNavigate)
    LaunchedEffect(viewModel) { viewModel.navigation.collect { navigate(it) } }
    BackupFileGatewayHost(viewModel.files)
    DisposableEffect(viewModel) { onDispose { viewModel.cancelBackup() } }
}

private fun visibleSections(remoteControl: Boolean, linkedTvs: Boolean): List<SettingsSection> =
    SettingsSection.entries.filter {
        (remoteControl || it != SettingsSection.RemoteControl) && (linkedTvs || it != SettingsSection.LinkedTvs)
    }

@Composable
private fun CompactSectionList(
    sections: List<SettingsSection>,
    selected: SettingsSection,
    viewModel: SettingsViewModel,
    onNavigate: (Any) -> Unit,
) {
    val requesters = remember { SettingsSection.entries.associateWith { FocusRequester() } }
    Column(
        Modifier.fillMaxSize().focusBleed(vertical = true).verticalScroll(
            rememberScrollState()
        ).padding(vertical = FocusBleed).testTag(SettingsTags.SECTION_LIST).dpadFocusGroup(),
        verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
    ) {
        sections.forEach { section ->
            TelvyActionRow(
                label = stringResource(section.title),
                leading = { SectionIcon(section) },
                trailing = { SectionChevron() },
                onClick = {
                    viewModel.selectSection(section)
                    onNavigate(SettingsSectionRoute(section.name))
                },
                modifier = Modifier.testTag(SettingsTags.section(section)).focusRequester(requesters.getValue(section)),
            )
        }
    }
    // Back from a section returns to the list with that section focused (AC-46).
    LaunchedEffect(Unit) {
        if (selected != SettingsSection.Accounts) {
            withFrameNanos { }
            runCatching { requesters.getValue(selected).requestFocus() }
        }
    }
}

@Composable
private fun TwoPanes(
    sections: List<SettingsSection>,
    state: SettingsUiState,
    viewModel: SettingsViewModel,
    remoteControlSection: (@Composable () -> Unit)?,
    linkedTvsSection: (@Composable () -> Unit)?,
) {
    val info = LocalAdaptiveInfo.current
    val requesters = remember { SettingsSection.entries.associateWith { FocusRequester() } }
    val selected = state.selectedSection.takeIf { it in sections } ?: SettingsSection.Accounts
    val controller = remember(selected) { PaneController() }
    // Safe area once (designsystem-v2 §3.5a): the section list is padded, the pane scrolls up to the top, bottom and
    // end screen edges with the safe area as its content padding.
    val safe = safeContentPadding
    val direction = LocalLayoutDirection.current
    val top = safe.calculateTopPadding()
    val bottom = safe.calculateBottomPadding()
    val listPadding = PaddingValues(top = top, bottom = bottom)
    Row(
        Modifier.fillMaxSize().padding(start = safe.calculateStartPadding(direction))
            .testTag(SettingsTags.TWO_PANES),
        horizontalArrangement = Arrangement.spacedBy(paneGap()),
    ) {
        Column(
            // Scrolls edge to edge too: eight sections are taller than the TV safe area.
            Modifier.width(SectionListWidth).fillMaxHeight().testTag(SettingsTags.SECTION_LIST)
                .focusBleed(listPadding, FocusBleed).verticalScroll(rememberScrollState())
                .padding(listPadding.withFocusBleed(FocusBleed)).dpadFocusGroup(),
            verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
        ) {
            sections.forEach { section ->
                val requester = requesters.getValue(section)
                val focus = if (section == selected && info.deviceType != DeviceType.Phone) {
                    Modifier.initialFocus(requester)
                } else {
                    Modifier.focusRequester(requester)
                }
                TelvyActionRow(
                    label = stringResource(section.title),
                    leading = { SectionIcon(section) },
                    selected = section == selected,
                    onClick = { viewModel.selectSection(section) },
                    modifier = Modifier
                        .testTag(SettingsTags.section(section))
                        .then(focus)
                        // Moving focus through the list selects the section (no extra OK press).
                        .onFocusChanged { if (it.isFocused) viewModel.selectSection(section) }
                        .focusProperties { right = controller.first },
                )
            }
        }
        Pane(
            section = selected,
            state = state,
            viewModel = viewModel,
            sectionRequester = requesters.getValue(selected),
            controller = controller,
            modifier = Modifier.weight(1f).fillMaxHeight(),
            remoteControlSection = remoteControlSection,
            linkedTvsSection = linkedTvsSection,
            contentPadding = PaddingValues(top = top, end = safe.calculateEndPadding(direction), bottom = bottom),
        )
    }
}

/**
 * The rows of [section] with its choice-list sheet and (two panes) its confirmation dialog. With a [sectionRequester]
 * (two panes), Left from the pane's first column and Back return focus to the section list.
 */
@Suppress("LongParameterList")
@Composable
private fun Pane(
    section: SettingsSection,
    state: SettingsUiState,
    viewModel: SettingsViewModel,
    sectionRequester: FocusRequester?,
    modifier: Modifier = Modifier,
    controller: PaneController = remember(section) { PaneController() },
    remoteControlSection: (@Composable () -> Unit)? = null,
    linkedTvsSection: (@Composable () -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(),
) {
    val choice = controller.choice
    val confirmation = state.confirmation
    var hadOverlay by remember(section) { mutableStateOf(false) }
    // Restores focus to the row that opened a choice list or confirmation once it is closed.
    LaunchedEffect(choice == null && confirmation == null) {
        if (choice != null || confirmation != null) {
            hadOverlay = true
        } else if (hadOverlay) {
            hadOverlay = false
            withFrameNanos { }
            controller.restoreFocus()
        }
    }
    // Back from the pane, for a Back that never arrives as a key event (Android 16+): focus the section, stay here.
    var paneFocused by remember { mutableStateOf(false) }
    ScreenBackHandler(enabled = sectionRequester != null && paneFocused) { sectionRequester?.requestFocus() }
    Box(modifier.testTag(SettingsTags.pane(section))) {
        Column(
            Modifier
                .fillMaxSize()
                .focusBleed(contentPadding, FocusBleed)
                .verticalScroll(rememberScrollState())
                .padding(contentPadding.withFocusBleed(FocusBleed))
                .then(
                    if (sectionRequester != null) {
                        Modifier
                            .onFocusChanged { paneFocused = it.hasFocus }
                            .focusProperties {
                                onExit = {
                                    if (requestedFocusDirection == FocusDirection.Left) {
                                        cancelFocusChange()
                                        sectionRequester.requestFocus()
                                    }
                                }
                            }
                            .onKeyEvent { event ->
                                if (event.key !in BackKeys) return@onKeyEvent false
                                if (event.type == KeyEventType.KeyUp) sectionRequester.requestFocus()
                                true
                            }
                    } else {
                        Modifier
                    },
                )
                .dpadFocusGroup(),
            verticalArrangement = Arrangement.spacedBy(TelvyTheme.spacing.s),
        ) {
            SectionContent(section, state, viewModel, controller, remoteControlSection, linkedTvsSection)
        }
        when {
            // Compact phones show the confirmation full screen (SettingsSectionScreen); two panes inside the pane.
            confirmation != null -> if (sectionRequester != null) ConfirmationDialog(confirmation, viewModel)
            choice != null -> ChoiceSheet(choice, controller)
        }
    }
}

/** Leading icon of a section row where `TelvyIcon` has one (§3.5); an equal-size spacer keeps labels aligned. */
@Composable
private fun SectionIcon(section: SettingsSection) {
    val icon = when (section) {
        SettingsSection.Accounts -> TelvyIcon.Login
        SettingsSection.Playback -> TelvyIcon.Play
        SettingsSection.Search -> TelvyIcon.Search
        SettingsSection.About -> TelvyIcon.Info
        SettingsSection.Privacy, SettingsSection.RemoteControl, SettingsSection.LinkedTvs, SettingsSection.Language,
        SettingsSection.Backup,
        -> null
    }
    if (icon == null) {
        Spacer(Modifier.size(SectionIconSize))
    } else {
        TelvyIcon(icon, contentDescription = null, size = SectionIconSize, tint = TelvyTheme.colors.onSurfaceVariant)
    }
}

@Composable
private fun SectionChevron() {
    TelvyIcon(TelvyIcon.ChevronRight, contentDescription = null, tint = TelvyTheme.colors.onSurfaceVariant)
}

private val SectionIconSize = 24.dp

/** Registers the platform file pickers of [files] while the screen is shown (Android SAF launchers). */
@Composable
internal expect fun BackupFileGatewayHost(files: BackupFileGateway)

/** Test tags of the settings screens. */
internal object SettingsTags {
    const val SCREEN = "settings_screen"
    const val SECTION_LIST = "settings_section_list"
    const val TWO_PANES = "settings_two_panes"
    const val OVERLAY = "settings_overlay"
    const val CONFIRM = "settings_confirm"
    const val CANCEL = "settings_cancel"
    const val MESSAGE = "settings_message"
    const val BACK = "settings_back"
    const val ADD_ACCOUNT_REASON = "settings_add_account_reason"
    const val NO_FILE_PICKER = "settings_no_file_picker"
    const val ATTRIBUTION = "settings_attribution"
    const val VERSION = "settings_version"

    fun section(section: SettingsSection): String = "settings_section_${section.name}"

    fun pane(section: SettingsSection): String = "settings_pane_${section.name}"

    fun row(id: String): String = "settings_row_$id"

    fun option(index: Int): String = "settings_option_$index"
}
