package tv.telvy.core.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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

/** AsyncImage over bestFor(measured width). Placeholder: surfaceVariant box. No crossfade on TV. */
@Composable
public fun TelvyImage(
    thumbnails: List<Thumbnail>,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    shape: Shape = RectangleShape,
) {
    val context = LocalPlatformContext.current
    val crossfade = LocalAdaptiveInfo.current.deviceType != DeviceType.Tv
    BoxWithConstraints(modifier.clip(shape).background(TelvyTheme.colors.surfaceVariant, shape)) {
        val thumbnail = remember(thumbnails, constraints.maxWidth) {
            thumbnails.bestFor(if (constraints.hasBoundedWidth) constraints.maxWidth else 0)
        }
        if (thumbnail != null) {
            val request = remember(context, thumbnail.url, crossfade) {
                ImageRequest.Builder(context).data(thumbnail.url).crossfade(crossfade).build()
            }
            AsyncImage(
                model = request,
                contentDescription = contentDescription,
                contentScale = contentScale,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
