package tv.telvy.core.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.model.Thumbnail

/**
 * AsyncImage over bestFor(measured width). Placeholder: surfaceVariant box (on TV only until the image is loaded).
 * No crossfade on TV. If loading
 * [thumbnails] fails (e.g. HTTP 204 from the DeArrow thumbnail service), [fallback] is shown instead (third-party
 * §3.6.3). The thumbnail is picked by [ThumbnailSizeInterceptor] from the size Coil resolves in the layout phase, not
 * in a `BoxWithConstraints` subcomposition (tv-performance AC-30).
 */
@Suppress("LongParameterList") // Signature fixed by the specs (features-public §3.2.1, third-party §3.6.3).
@Composable
public fun TelvyImage(
    thumbnails: List<Thumbnail>,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    shape: Shape = RectangleShape,
    fallback: List<Thumbnail> = emptyList(),
) {
    val context = LocalPlatformContext.current
    val crossfade = LocalAdaptiveInfo.current.deviceType != DeviceType.Tv
    val placeholder = TelvyTheme.colors.surfaceVariant
    // Read only while drawing: a loaded image changes the draw, not the composition (tv-performance §3.4).
    val loaded = remember(thumbnails) { mutableStateOf(false) }
    // On TV (no crossfade) the opaque image replaces the placeholder fill once loaded: one fill less per thumbnail.
    Box(modifier.clip(shape).drawBehind { if (crossfade || !loaded.value) drawRect(placeholder) }) {
        var failed by remember(thumbnails) { mutableStateOf(false) }
        val shown = if (failed) fallback else thumbnails
        // The largest allowed thumbnail stands in until the interceptor knows the width (and for other loaders).
        val request = remember(context, shown, crossfade) {
            shown.bestFor(Int.MAX_VALUE)?.let { largest ->
                ImageRequest.Builder(context).data(largest.url).crossfade(crossfade)
                    .apply { extras[ThumbnailsExtra] = shown }
                    .build()
            }
        }
        LocalRowProbe.current?.let { probe -> SideEffect { probe.images++ } }
        if (request != null) {
            AsyncImage(
                model = request,
                contentDescription = contentDescription,
                contentScale = contentScale,
                modifier = Modifier.fillMaxSize(),
                onLoading = { loaded.value = false },
                onSuccess = { loaded.value = true },
                onError = {
                    loaded.value = false
                    if (!failed && fallback.isNotEmpty()) failed = true
                },
            )
        }
    }
}
