package tv.telvy.player.mpv

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.skiaCanvas
import androidx.compose.ui.layout.onSizeChanged
import com.sun.jna.Pointer
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Data
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect
import tv.telvy.player.api.ui.ScaleMode

/** `ScaleMode` → mpv properties (§3.5). */
internal fun MpvHandle.applyScaleMode(scaleMode: ScaleMode) {
    when (scaleMode) {
        ScaleMode.Fit -> {
            setProperty("keepaspect", "yes")
            setProperty("panscan", "0")
        }
        ScaleMode.Zoom -> {
            setProperty("keepaspect", "yes")
            setProperty("panscan", "1")
        }
        ScaleMode.Fill -> {
            setProperty("keepaspect", "no")
            setProperty("panscan", "0")
        }
    }
}

/**
 * Draws the latest frame of a per-composition [MpvRenderer] with a normal Compose [Canvas], so overlays, cues and
 * focus are ordinary Compose content on top. Leaving composition closes the renderer (frees the render context).
 */
@Composable
internal fun MpvVideoSurface(host: RenderHost, modifier: Modifier, scaleMode: ScaleMode) {
    val frameTick = remember(host) { mutableLongStateOf(0L) }
    var renderer by remember(host) { mutableStateOf<MpvRenderer?>(null) }
    DisposableEffect(host) {
        val created = host.createRenderer(onFrame = { frameTick.longValue++ })
        renderer = created
        onDispose {
            renderer = null
            host.detachRenderer(created)
        }
    }
    LaunchedEffect(host, scaleMode) { host.handle.applyScaleMode(scaleMode) }
    val fit = scaleMode == ScaleMode.Fit
    Canvas(
        modifier
            .background(Color.Black)
            .onSizeChanged { renderer?.setViewport(it.width, it.height, fit) },
    ) {
        frameTick.longValue // subscribe: redraw on every published frame
        val current = renderer ?: return@Canvas
        current.setViewport(size.width.toInt(), size.height.toInt(), fit)
        val frame = current.frames.acquireFront() ?: return@Canvas
        val info = ImageInfo(frame.width, frame.height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)
        val data = Data.makeWithoutCopy(Pointer.nativeValue(frame.pixels), frame.bytes.toInt(), Data.makeEmpty())
        val image = Image.makeRaster(info, data, frame.stride)
        drawIntoCanvas { canvas ->
            canvas.skiaCanvas.drawImageRect(
                image,
                Rect.makeWH(frame.width.toFloat(), frame.height.toFloat()),
                Rect.makeWH(size.width, size.height),
                FilterMipmap(FilterMode.LINEAR, MipmapMode.NONE),
                null,
                true,
            )
        }
        image.close()
        data.close()
    }
}
