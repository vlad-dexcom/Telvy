package tv.telvy.feature.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.compose.asPainter
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.theme.ElevationLevel
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.designsystem.theme.telvyElevation
import tv.telvy.core.model.Storyboard
import tv.telvy.core.model.StoryboardLevel
import kotlin.math.min
import kotlin.math.roundToInt

/** The current item's storyboard (progressive-seek §3.9), provided by the player screen. */
internal val LocalSeekStoryboard = staticCompositionLocalOf<State<Storyboard?>> { NoStoryboard }

private val NoStoryboard: State<Storyboard?> = mutableStateOf(null)

/** `SEEK_THUMBNAIL` width (§3.9); 16:9. */
internal val SeekThumbnailWidth = 160.dp
internal val SeekThumbnailWidthTv = 200.dp

/** The smallest level whose frames are at least [widthPx] wide, else the largest (§3.9). */
internal fun Storyboard.levelFor(widthPx: Int): StoryboardLevel =
    levels.filter { it.frameWidth >= widthPx }.minByOrNull { it.frameWidth } ?: levels.maxBy { it.frameWidth }

/**
 * `SEEK_THUMBNAIL` (progressive-seek §3.9): while a hold is active, the storyboard frame at the preview target, drawn
 * as a crop of its sprite sheet. The frame is chosen and cropped in the draw phase, so the scrub's ticks only redraw
 * it; this composable recomposes when the sheet changes (and when the hold starts or ends). Sheets load through the
 * app `ImageLoader` (allow-list, memory + disk cache; decoded off the main thread), one at a time and downsampled to
 * the thumbnail's size; the previous frame stays while the next sheet loads. On a failure there is no thumbnail and
 * nothing is logged. The level's sheets leave the memory cache when the storyboard changes or the player closes.
 */
@Composable
internal fun SeekThumbnail(scrub: State<SeekScrub?>) {
    LocalPlayerProbe.current?.let { probe -> SideEffect { probe.seekThumbnailCompositions++ } }
    val storyboard = LocalSeekStoryboard.current.value
    val width = if (LocalAdaptiveInfo.current.deviceType == DeviceType.Tv) SeekThumbnailWidthTv else SeekThumbnailWidth
    val widthPx = with(LocalDensity.current) { width.roundToPx() }
    val level = remember(storyboard, widthPx) { storyboard?.levelFor(widthPx) }
    val sheet by remember(level, scrub) {
        derivedStateOf {
            val target = scrub.value?.takeIf { it.holding }?.target
            if (level == null || target == null) null else level.frameIndexAt(target) / level.framesPerSheet
        }
    }
    val sprites = rememberSprites(level, sheet, widthPx)
    val shown = level != null && sheet != null && sprites.painter != null && sprites.failed != sheet
    Box(if (shown) Modifier.padding(bottom = TelvyTheme.spacing.s) else HiddenOverlay) {
        if (level != null) SpriteFrame(level, sprites, scrub, width)
    }
}

/** Loads sheet [sheet] of [level] whenever it changes (one request at a time); frees the level's sheets on change. */
@Composable
private fun rememberSprites(level: StoryboardLevel?, sheet: Int?, widthPx: Int): Sprites {
    val sprites = remember(level) { Sprites() }
    val context = LocalPlatformContext.current
    val loader = SingletonImageLoader.get(context)
    val probe = LocalPlayerProbe.current
    LaunchedEffect(level, sheet, loader) {
        if (level == null || sheet == null || sheet == sprites.sheet) return@LaunchedEffect
        probe?.let { it.seekThumbnailRequests++ }
        // Cancelled (and so never more than one in flight) when the preview moves on to another sheet.
        val result = loader.execute(spriteRequest(context, level, sheet, widthPx))
        if (result is SuccessResult) {
            sprites.sheet = sheet
            sprites.painter = result.image.asPainter(context)
            sprites.failed = null
        } else {
            sprites.failed = sheet
        }
    }
    DisposableEffect(level, loader) {
        onDispose { level?.urls?.forEach { loader.memoryCache?.remove(MemoryCache.Key(it)) } }
    }
    return sprites
}

@Composable
private fun SpriteFrame(level: StoryboardLevel, sprites: Sprites, scrub: State<SeekScrub?>, width: Dp) {
    val shape = TelvyTheme.shapes.medium
    Box(
        Modifier.testTag(PlayerTags.SEEK_THUMBNAIL)
            .size(width, width * ThumbnailHeightRatio)
            .telvyElevation(ElevationLevel.Level3, shape)
            .clip(shape)
            .background(TelvyTheme.colors.scrim)
            .drawBehind { drawFrame(level, sprites, scrub.value) },
    )
}

/** Draws the frame at [scrub]'s target, or the last drawn one while its sheet is not loaded yet. Allocation-free. */
private fun DrawScope.drawFrame(level: StoryboardLevel, sprites: Sprites, scrub: SeekScrub?) {
    val painter = sprites.painter ?: return
    if (scrub != null) {
        val index = level.frameIndexAt(scrub.target)
        if (index / level.framesPerSheet == sprites.sheet) sprites.frame = index
    }
    val inSheet = sprites.frame % level.framesPerSheet
    val scale = min(size.width / level.frameWidth, size.height / level.frameHeight)
    val frameWidth = level.frameWidth * scale
    val frameHeight = level.frameHeight * scale
    val left = (size.width - frameWidth) / 2
    val top = (size.height - frameHeight) / 2
    clipRect(left, top, left + frameWidth, top + frameHeight) {
        translate(left - inSheet % level.columns * frameWidth, top - inSheet / level.columns * frameHeight) {
            with(painter) { draw(Size(level.columns * frameWidth, level.rows * frameHeight)) }
        }
    }
}

/** Sheet [index] of [level], downsampled so a frame is about [widthPx] wide (never upscaled), cached by its URL. */
private fun spriteRequest(context: PlatformContext, level: StoryboardLevel, index: Int, widthPx: Int): ImageRequest {
    val scale = min(1f, widthPx.toFloat() / level.frameWidth)
    val url = level.urls[index]
    return ImageRequest.Builder(context)
        .data(url)
        .memoryCacheKey(url)
        .size(
            (level.columns * level.frameWidth * scale).roundToInt().coerceAtLeast(1),
            (level.rows * level.frameHeight * scale).roundToInt().coerceAtLeast(1),
        )
        .build()
}

/** The loaded sheet of one level: [painter] shows sheet [sheet]; [frame] is the last drawn frame index. */
private class Sprites {
    var painter by mutableStateOf<Painter?>(null)
    var failed by mutableStateOf<Int?>(null)
    var sheet = -1
    var frame = 0
}

private const val ThumbnailHeightRatio = 9f / 16f
