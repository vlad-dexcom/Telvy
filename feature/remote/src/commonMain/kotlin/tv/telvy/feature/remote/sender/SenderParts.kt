package tv.telvy.feature.remote.sender

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import tv.telvy.core.designsystem.theme.TelvyTheme
import kotlin.time.Clock
import kotlin.time.Instant

private const val CodeGroup = 3
private val SliderHeight = 48.dp
private val TrackHeight = 4.dp
private const val TickMillis = 500L

/** "123456789012" shown as "123 456 789 012" (§3.7); the field's value stays digits only. */
internal object CodeGrouping : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val grouped = text.text.chunked(CodeGroup).joinToString(" ")
        val mapping = object : OffsetMapping {
            override fun originalToTransformed(offset: Int): Int = offset + ((offset - 1) / CodeGroup).coerceAtLeast(0)

            override fun transformedToOriginal(offset: Int): Int =
                (offset - offset / (CodeGroup + 1)).coerceIn(0, text.length)
        }
        return TransformedText(AnnotatedString(grouped), mapping)
    }
}

/** The 12-digit code field: numeric keyboard, grouped 3-3-3-3, `screens-restyle` §3.5 field style. */
@Composable
internal fun CodeField(value: String, label: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier) {
    val colors = TelvyTheme.colors
    val shape = TelvyTheme.shapes.medium
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        visualTransformation = CodeGrouping,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, autoCorrectEnabled = false),
        textStyle = TelvyTheme.typography.titleLarge.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary),
        modifier = modifier
            .fillMaxWidth()
            .background(colors.surfaceLow, shape)
            .border(TelvyTheme.strokes.hairline, colors.outline, shape)
            .height(SliderHeight + TelvyTheme.spacing.s)
            .semantics { contentDescription = label }
            .testTag(RemoteSenderTags.CODE_FIELD),
        decorationBox = { inner ->
            Box(
                Modifier.fillMaxWidth().fillMaxHeight().padding(horizontal = TelvyTheme.spacing.m),
                contentAlignment = Alignment.CenterStart,
            ) { inner() }
        },
    )
}

/**
 * Horizontal slider for the seek bar and the volume (0..1). Drags update [onChange] and end with [onRelease]; a tap
 * releases at that point. Accessibility: a progress bar with `setProgress` (released immediately). 48 dp touch
 * target; disabled = not interactive, `states.disabledAlpha`.
 */
@Suppress("LongParameterList")
@Composable
internal fun SenderSlider(
    fraction: Float,
    enabled: Boolean,
    label: String,
    onRelease: (Float) -> Unit,
    modifier: Modifier = Modifier,
    onChange: (Float) -> Unit = {},
) {
    var dragging by remember { mutableStateOf<Float?>(null) }
    val release by rememberUpdatedState(onRelease)
    val change by rememberUpdatedState(onChange)
    val shown = (dragging ?: fraction).coerceIn(0f, 1f)
    val colors = TelvyTheme.colors
    Box(
        modifier
            .fillMaxWidth()
            .height(SliderHeight)
            .alpha(if (enabled) 1f else TelvyTheme.states.disabledAlpha)
            .semantics {
                contentDescription = label
                progressBarRangeInfo = ProgressBarRangeInfo(shown, 0f..1f)
                if (enabled) {
                    setProgress { value ->
                        release(value.coerceIn(0f, 1f))
                        true
                    }
                } else {
                    disabled()
                }
            }
            .then(
                if (enabled) {
                    Modifier
                        .focusable()
                        .pointerInput(Unit) {
                            detectTapGestures { release((it.x / size.width).coerceIn(0f, 1f)) }
                        }
                        .pointerInput(Unit) {
                            detectHorizontalDragGestures(
                                onDragStart = { dragging = (it.x / size.width).coerceIn(0f, 1f) },
                                onDragEnd = {
                                    dragging?.let(release)
                                    dragging = null
                                },
                                onDragCancel = { dragging = null },
                            ) { pointer, _ ->
                                val value = (pointer.position.x / size.width).coerceIn(0f, 1f)
                                dragging = value
                                change(value)
                            }
                        }
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(Modifier.fillMaxWidth().height(TrackHeight).clip(TelvyTheme.shapes.pill).background(colors.surfaceVariant))
        Box(
            Modifier.fillMaxWidth(shown).height(TrackHeight).clip(TelvyTheme.shapes.pill).background(colors.primary),
        )
    }
}

/** The clock's time, refreshed every 500 ms while [ticking] (the progress bar moves only while Playing, §3.7). */
@Composable
internal fun rememberNow(clock: Clock, ticking: Boolean): Instant {
    var now by remember(clock) { mutableStateOf(clock.now()) }
    LaunchedEffect(clock, ticking) {
        now = clock.now()
        while (ticking) {
            delay(TickMillis)
            now = clock.now()
        }
    }
    return now
}
