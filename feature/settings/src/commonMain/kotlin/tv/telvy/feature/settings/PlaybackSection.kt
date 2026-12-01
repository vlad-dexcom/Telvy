package tv.telvy.feature.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.intl.Locale
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.settings_afr
import tv.telvy.core.resources.settings_afr_desc
import tv.telvy.core.resources.settings_afr_pause
import tv.telvy.core.resources.settings_afr_pause_value
import tv.telvy.core.resources.settings_audio_language
import tv.telvy.core.resources.settings_autoplay_next
import tv.telvy.core.resources.settings_codec
import tv.telvy.core.resources.settings_codec_auto
import tv.telvy.core.resources.settings_codec_av1
import tv.telvy.core.resources.settings_codec_h264
import tv.telvy.core.resources.settings_codec_vp9
import tv.telvy.core.resources.settings_language_default
import tv.telvy.core.resources.settings_quality
import tv.telvy.core.resources.settings_quality_auto
import tv.telvy.core.resources.settings_quality_value
import tv.telvy.core.resources.settings_software_decoding
import tv.telvy.core.resources.settings_software_decoding_auto
import tv.telvy.core.resources.settings_software_decoding_desc
import tv.telvy.core.resources.settings_software_decoding_off
import tv.telvy.core.resources.settings_software_decoding_on
import tv.telvy.core.resources.settings_speed
import tv.telvy.core.resources.settings_speed_value
import tv.telvy.core.resources.settings_subtitles
import tv.telvy.core.resources.settings_subtitles_off
import tv.telvy.core.settings.AppSettings
import tv.telvy.core.ui.component.TelvyChoiceRow
import tv.telvy.core.ui.component.TelvyToggleRow
import tv.telvy.core.ui.displayLanguageName

@Composable
@Suppress("LongMethod") // One row per §1 Playback setting.
internal fun PlaybackSection(state: PlaybackUiState, viewModel: SettingsViewModel, controller: PaneController) {
    val auto = stringResource(Res.string.settings_quality_auto)
    val heightLabel: @Composable (
        Int
    ) -> String = { if (it == 0) auto else stringResource(Res.string.settings_quality_value, it) }
    val qualityTitle = stringResource(Res.string.settings_quality)
    val qualityOptions = SettingsRegistry.MaxHeights.map { it to heightLabel(it) }
    TelvyChoiceRow(
        label = qualityTitle,
        value = heightLabel(state.maxHeight),
        onClick = {
            controller.open(
                ChoiceRequest(
                    "quality",
                    qualityTitle,
                    qualityOptions.map { (height, label) ->
                        ChoiceOption(
                            label,
                            height == state.maxHeight
                        ) { viewModel.set(AppSettings.PreferredMaxHeight, height) }
                    }
                ),
            )
        },
        modifier = Modifier.paneRow(controller, "quality", first = true),
    )
    val codecTitle = stringResource(Res.string.settings_codec)
    val codecOptions = SettingsRegistry.Codecs.map { it to stringResource(codecLabel(it)) }
    TelvyChoiceRow(
        label = codecTitle,
        value = stringResource(codecLabel(state.codec)),
        onClick = {
            controller.open(
                ChoiceRequest(
                    "codec",
                    codecTitle,
                    codecOptions.map { (codec, label) ->
                        ChoiceOption(label, codec == state.codec) { viewModel.set(AppSettings.PreferredCodec, codec) }
                    }
                ),
            )
        },
        modifier = Modifier.paneRow(controller, "codec"),
    )
    val speedTitle = stringResource(Res.string.settings_speed)
    val speedOptions = SettingsRegistry.Speeds.map {
        it to stringResource(Res.string.settings_speed_value, formatNumber(it))
    }
    TelvyChoiceRow(
        label = speedTitle,
        value = stringResource(Res.string.settings_speed_value, formatNumber(state.speed)),
        onClick = {
            controller.open(
                ChoiceRequest(
                    "speed",
                    speedTitle,
                    speedOptions.map { (speed, label) ->
                        ChoiceOption(label, speed == state.speed) { viewModel.set(AppSettings.PlaybackSpeed, speed) }
                    }
                ),
            )
        },
        modifier = Modifier.paneRow(controller, "speed"),
    )
    LanguageChoiceRow(
        id = "audio_language",
        title = stringResource(Res.string.settings_audio_language),
        emptyLabel = stringResource(Res.string.settings_language_default),
        value = state.audioLanguage,
        onSelect = { viewModel.set(AppSettings.PreferredAudioLanguage, it) },
        controller = controller,
    )
    LanguageChoiceRow(
        id = "subtitle_language",
        title = stringResource(Res.string.settings_subtitles),
        emptyLabel = stringResource(Res.string.settings_subtitles_off),
        value = state.subtitleLanguage,
        onSelect = { viewModel.set(AppSettings.SubtitleLanguage, it) },
        controller = controller,
    )
    state.softwareDecoding?.let { mode ->
        val title = stringResource(Res.string.settings_software_decoding)
        val options = SettingsRegistry.SoftwareDecodingModes.map { it to stringResource(softwareDecodingLabel(it)) }
        TelvyChoiceRow(
            label = title,
            value = stringResource(softwareDecodingLabel(mode)),
            description = stringResource(Res.string.settings_software_decoding_desc),
            onClick = {
                controller.open(
                    ChoiceRequest(
                        "software_decoding",
                        title,
                        options.map { (value, label) ->
                            ChoiceOption(label, value == mode) { viewModel.set(AppSettings.SoftwareDecoding, value) }
                        }
                    ),
                )
            },
            modifier = Modifier.paneRow(controller, "software_decoding"),
        )
    }
    state.afrEnabled?.let { afr ->
        TelvyToggleRow(
            label = stringResource(Res.string.settings_afr),
            description = stringResource(Res.string.settings_afr_desc),
            checked = afr,
            onCheckedChange = { viewModel.set(AppSettings.AfrEnabled, it) },
            modifier = Modifier.paneRow(controller, "afr"),
        )
        val title = stringResource(Res.string.settings_afr_pause)
        val options = SettingsRegistry.AfrPauses.map {
            it to stringResource(Res.string.settings_afr_pause_value, formatNumber(it / MillisPerSecond))
        }
        TelvyChoiceRow(
            label = title,
            value = stringResource(
                Res.string.settings_afr_pause_value,
                formatNumber(state.afrPauseMs / MillisPerSecond)
            ),
            enabled = afr,
            onClick = {
                controller.open(
                    ChoiceRequest(
                        "afr_pause",
                        title,
                        options.map { (ms, label) ->
                            ChoiceOption(label, ms == state.afrPauseMs) { viewModel.set(AppSettings.AfrPauseMs, ms) }
                        }
                    ),
                )
            },
            modifier = Modifier.paneRow(controller, "afr_pause"),
        )
    }
    TelvyToggleRow(
        label = stringResource(Res.string.settings_autoplay_next),
        checked = state.autoplayNext,
        onCheckedChange = { viewModel.set(AppSettings.AutoplayNext, it) },
        modifier = Modifier.paneRow(controller, "autoplay_next"),
    )
}

private const val MillisPerSecond = 1000f
private const val Hundred = 100

/** "1", "1.25", "0.5": no trailing zeros, locale-independent digits. */
internal fun formatNumber(value: Float): String {
    val hundredths = kotlin.math.round(value * Hundred).toInt()
    val whole = hundredths / Hundred
    val fraction = (hundredths % Hundred).toString().padStart(2, '0').trimEnd('0')
    return if (fraction.isEmpty()) "$whole" else "$whole.$fraction"
}

private fun codecLabel(codec: String): StringResource = when (codec) {
    "AV1" -> Res.string.settings_codec_av1
    "VP9" -> Res.string.settings_codec_vp9
    "H264" -> Res.string.settings_codec_h264
    else -> Res.string.settings_codec_auto
}

private fun softwareDecodingLabel(mode: String): StringResource = when (mode) {
    "on" -> Res.string.settings_software_decoding_on
    "off" -> Res.string.settings_software_decoding_off
    else -> Res.string.settings_software_decoding_auto
}

@Suppress("LongParameterList")
@Composable
private fun LanguageChoiceRow(
    id: String,
    title: String,
    emptyLabel: String,
    value: String,
    onSelect: (String) -> Unit,
    controller: PaneController,
) {
    val uiLanguage = Locale.current.language
    fun label(tag: String) = if (tag.isEmpty()) emptyLabel else displayLanguageName(tag, uiLanguage)
    // A stored tag outside the fixed list stays selectable.
    val tags = (listOf("") + SettingsRegistry.ContentLanguages + value).distinct()
    TelvyChoiceRow(
        label = title,
        value = label(value),
        onClick = {
            controller.open(
                ChoiceRequest(id, title, tags.map { tag -> ChoiceOption(label(tag), tag == value) { onSelect(tag) } })
            )
        },
        modifier = Modifier.paneRow(controller, id),
    )
}
