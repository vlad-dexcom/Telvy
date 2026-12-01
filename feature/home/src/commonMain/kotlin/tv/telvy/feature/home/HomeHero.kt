@file:Suppress("TooManyFunctions") // The hero block, its placeholder and backdrop with their private helpers.

package tv.telvy.feature.home

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusProperties
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.relocation.BringIntoViewModifierNode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.compose.LocalPlatformContext
import coil3.compose.asPainter
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.size.Scale
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import tv.telvy.core.designsystem.adaptive.AdaptiveInfo
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.adaptive.LocalAdaptiveInfo
import tv.telvy.core.designsystem.adaptive.WindowWidthSizeClass
import tv.telvy.core.designsystem.component.TelvyButton
import tv.telvy.core.designsystem.component.TelvyButtonStyle
import tv.telvy.core.designsystem.component.TelvyText
import tv.telvy.core.designsystem.focus.dpadFocusGroup
import tv.telvy.core.designsystem.focus.initialFocus
import tv.telvy.core.designsystem.theme.TelvyMotion
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.model.Video
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.format_separated
import tv.telvy.core.resources.home_hero_details
import tv.telvy.core.resources.home_hero_details_description
import tv.telvy.core.resources.home_hero_label_continue
import tv.telvy.core.resources.home_hero_label_for_you
import tv.telvy.core.resources.home_hero_label_trending
import tv.telvy.core.resources.home_hero_play
import tv.telvy.core.resources.home_hero_play_description
import tv.telvy.core.resources.home_hero_resume
import tv.telvy.core.ui.FocusMemory
import tv.telvy.core.ui.LiveBadge
import tv.telvy.core.ui.LocalVideoBranding
import tv.telvy.core.ui.TelvyIcon
import tv.telvy.core.ui.VideoBranding
import tv.telvy.core.ui.bestFor
import tv.telvy.core.ui.focusMemory
import tv.telvy.core.ui.relativeTimeText
import tv.telvy.core.ui.rememberFocus
import tv.telvy.core.ui.viewCountText
import kotlin.math.max
import kotlin.math.min
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import androidx.compose.ui.relocation.bringIntoView as bringIntoViewOfParent

/** Hero geometry, scrim and backdrop constants (tv-home-hero §3.3). */
internal object HeroDefaults {
    /** Hero height as a fraction of the Home viewport (§7 decision 10). */
    const val TV_HEIGHT_FRACTION: Float = 0.60f
    const val DESKTOP_HEIGHT_FRACTION: Float = 0.50f
    val MinHeight: Dp = 280.dp
    val MaxHeight: Dp = 640.dp

    /** Max width of the text column as a fraction of the hero block. */
    const val TV_TEXT_FRACTION: Float = 0.50f
    const val DESKTOP_TEXT_FRACTION: Float = 0.55f

    /** Focus must rest this long on a card before its backdrop loads. */
    val BackdropDebounce: Duration = 300.milliseconds

    /** Upper bound of the backdrop request width; decoded bitmaps stay within 1280 × 720. */
    const val MAX_BACKDROP_PX: Int = 1280

    /** `background` alpha of the horizontal gradient under the whole text column (AC-15). */
    const val SCRIM_TEXT_ALPHA: Float = 0.90f

    /** Width fraction at which the horizontal gradient reaches transparent. */
    const val SCRIM_FADE_END: Float = 0.65f

    /** Height fraction of the image region where the vertical gradient starts. */
    const val SCRIM_VERTICAL_START: Float = 0.35f

    /** `background` alpha over the whole backdrop while rows can overlap it (≥ `scrim`'s 80 %, AC-15). */
    const val BACKDROP_DIMMED_ALPHA: Float = 0.85f

    /** Neighbour prefetches in flight at most. */
    const val MAX_PREFETCH: Int = 2
}

/** TV, or a Desktop window of at least 600 dp (§3.3.1, §7 decision 1). */
internal fun AdaptiveInfo.showsHero(): Boolean = deviceType == DeviceType.Tv ||
    deviceType == DeviceType.Desktop && windowSizeClass.width != WindowWidthSizeClass.Compact

/** Fixed hero height for a Home viewport of [viewport] (§3.3.2). */
internal fun heroHeight(deviceType: DeviceType, viewport: Dp): Dp {
    val fraction =
        if (deviceType == DeviceType.Tv) HeroDefaults.TV_HEIGHT_FRACTION else HeroDefaults.DESKTOP_HEIGHT_FRACTION
    return (viewport * fraction).coerceIn(HeroDefaults.MinHeight, HeroDefaults.MaxHeight)
}

/** Image loader of the backdrop; tests provide a recording one. Null: Coil's singleton (the app's loader). */
internal val LocalHeroImageLoader = staticCompositionLocalOf<ImageLoader?> { null }

/** Observes the composed backdrop images (count); tests only. */
internal val LocalBackdropProbe = staticCompositionLocalOf<((Int) -> Unit)?> { null }

/** A focused video card and its row neighbours; the backdrop follows it (§3.3.3). */
internal class BackdropTarget(val video: Video, val neighbours: List<Video>)

/**
 * Shared state of the hero and its backdrop. Written by focus and layout callbacks, read only by [HeroBackdrop]
 * (its effects and draw phase), so backdrop changes never recompose the hero block or the rows.
 */
@Stable
internal class HeroState {
    /** Focused video card, or null (featured video). */
    var target: BackdropTarget? by mutableStateOf(null)

    // Positions in root coordinates; the backdrop subtracts its own origin in its draw phase.
    private var heroBottomInRoot by mutableFloatStateOf(0f)
    private var textEndInRoot by mutableFloatStateOf(0f)
    private var originX by mutableFloatStateOf(0f)
    private var originY by mutableFloatStateOf(0f)

    /** Bottom of the hero block in backdrop coordinates when the list is at its top. */
    val regionBottomPx: Float get() = heroBottomInRoot - originY

    /** End edge of the hero text column (its maximum width) in backdrop coordinates. */
    val textEndPx: Float get() = textEndInRoot - originX

    /** Rows can overlap the image region: the hero is scrolled or not visible. */
    var dimmed: Boolean by mutableStateOf(false)

    fun onBackdropPositioned(area: LayoutCoordinates) {
        val origin = area.positionInRoot()
        originX = origin.x
        originY = origin.y
    }

    /** Records the hero block's bottom while the list is at its top ([atRest]). */
    fun onHeroPositioned(hero: LayoutCoordinates, atRest: Boolean) {
        if (atRest) heroBottomInRoot = hero.positionInRoot().y + hero.size.height
    }

    fun onTextColumnPositioned(column: LayoutCoordinates) {
        textEndInRoot = column.positionInRoot().x + column.size.width
    }
}

/** Everything the content needs to place the hero (§3.3.2, §3.3.4). */
@Suppress("LongParameterList")
internal class HeroUi(
    val hero: HeroItem?,
    val height: Dp,
    val state: HeroState,
    val play: FocusRequester,
    val buttons: FocusRequester,
    val chipLabel: String?,
    val onPlay: (Video) -> Unit,
    val onDetails: (Video) -> Unit,
) {
    /** The buttons are composed (the hero lazy item may be scrolled out of composition). */
    var buttonsAttached: Boolean = false
}

/**
 * Hero block (key `"tv.telvy.feature.home:hero"`): label, display title, metadata, optional progress and the Play /
 * Details buttons, bottom-anchored in a fixed-height block. The buttons form one restoring focus group that joins
 * the Home focus memory (§3.4).
 */
@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@Composable
internal fun HomeHero(
    ui: HeroUi,
    hero: HeroItem,
    memory: FocusMemory,
    /** Non-null: Play takes the initial focus through it (once, §3.3.4). */
    initialFocus: FocusRequester?,
    buttonsFocus: FocusProperties.() -> Unit,
    onButtonsFocused: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val info = LocalAdaptiveInfo.current
    val video = hero.video
    val branding by rememberBranding(video)
    val title = branding?.title ?: video.title
    val typography = TelvyTheme.typography
    val colors = TelvyTheme.colors
    val spacing = TelvyTheme.spacing
    val titleStyle = if (info.deviceType == DeviceType.Desktop &&
        info.windowSizeClass.width == WindowWidthSizeClass.Medium
    ) {
        typography.headlineMedium
    } else {
        typography.displayLarge
    }
    val textFraction =
        if (info.deviceType == DeviceType.Tv) HeroDefaults.TV_TEXT_FRACTION else HeroDefaults.DESKTOP_TEXT_FRACTION
    val label = when (hero.kind) {
        HeroKind.Trending -> stringResource(Res.string.home_hero_label_trending)
        HeroKind.ContinueWatching -> stringResource(Res.string.home_hero_label_continue)
        HeroKind.ForYou -> stringResource(Res.string.home_hero_label_for_you)
        HeroKind.Chip -> ui.chipLabel ?: stringResource(Res.string.home_hero_label_for_you)
    }
    val resume = hero.kind == HeroKind.ContinueWatching
    DisposableEffect(ui) {
        ui.buttonsAttached = true
        onDispose { ui.buttonsAttached = false }
    }
    val playDescription = stringResource(Res.string.home_hero_play_description, title)
    val detailsDescription = stringResource(Res.string.home_hero_details_description, title)
    Box(modifier.fillMaxWidth().height(ui.height).revealWhole().testTag(HomeTags.HERO)) {
        Box(
            Modifier.align(Alignment.BottomStart)
                .padding(start = spacing.xl, bottom = spacing.m)
                .fillMaxWidth(textFraction)
                .onGloballyPositioned(ui.state::onTextColumnPositioned),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(spacing.s)) {
                TelvyText(label, style = typography.labelMedium, color = colors.onSurfaceVariant, maxLines = 1)
                TelvyText(
                    title,
                    style = titleStyle,
                    color = colors.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag(HomeTags.HERO_TITLE).semantics { heading() },
                )
                if (video.isLive) {
                    LiveBadge()
                } else {
                    TelvyText(
                        heroMeta(video),
                        style = typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val progress = hero.progress
                if (resume && progress != null) HeroProgress(progress.fraction)
                Spacer(Modifier.height(spacing.s))
                Row(
                    modifier = Modifier
                        .focusProperties(buttonsFocus)
                        .focusRequester(ui.buttons)
                        .focusMemory(memory)
                        .onFocusChanged {
                            if (it.hasFocus) {
                                ui.state.target = null
                                onButtonsFocused()
                            }
                        }
                        .dpadFocusGroup(restoreFocus = true),
                    horizontalArrangement = Arrangement.spacedBy(spacing.m),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TelvyButton(
                        onClick = { ui.onPlay(video) },
                        modifier = Modifier
                            .rememberFocus(memory, PlayKey)
                            .then(if (initialFocus != null) Modifier.initialFocus(initialFocus) else Modifier)
                            .focusRequester(ui.play)
                            .testTag(HomeTags.HERO_PLAY)
                            .semantics { contentDescription = playDescription },
                    ) {
                        TelvyIcon(TelvyIcon.Play, contentDescription = null, tint = colors.onPrimary)
                        TelvyText(
                            stringResource(if (resume) Res.string.home_hero_resume else Res.string.home_hero_play),
                            style = typography.labelLarge,
                        )
                    }
                    TelvyButton(
                        onClick = { ui.onDetails(video) },
                        style = TelvyButtonStyle.Secondary,
                        modifier = Modifier
                            .rememberFocus(memory, DetailsKey)
                            .testTag(HomeTags.HERO_DETAILS)
                            .semantics { contentDescription = detailsDescription },
                    ) {
                        TelvyText(stringResource(Res.string.home_hero_details), style = typography.labelLarge)
                    }
                }
            }
        }
    }
}

/** Static placeholder of the final height while the deciding row loads (§3.3.2, cards-and-rows-restyle S2). */
@Composable
internal fun HeroPlaceholder(height: Dp, modifier: Modifier = Modifier) {
    val colors = TelvyTheme.colors
    val spacing = TelvyTheme.spacing
    val shape = TelvyTheme.shapes.medium
    Box(
        modifier.fillMaxWidth().height(height).testTag(HomeTags.HERO_PLACEHOLDER).clearAndSetSemantics { }
            .background(colors.surface, shape),
    ) {
        Column(
            Modifier.align(Alignment.BottomStart).padding(start = spacing.xl, bottom = spacing.m),
            verticalArrangement = Arrangement.spacedBy(spacing.s),
        ) {
            listOf(
                PlaceholderLabel,
                PlaceholderTitle,
                PlaceholderTitle * PlaceholderSecondLine,
                PlaceholderMeta
            ).forEach { (w, h) ->
                Box(Modifier.size(w, h).background(colors.surfaceVariant, TelvyTheme.shapes.small))
            }
            Spacer(Modifier.height(spacing.s))
            Row(horizontalArrangement = Arrangement.spacedBy(spacing.m)) {
                repeat(2) {
                    Box(
                        Modifier.size(
                            PlaceholderButton.first,
                            PlaceholderButton.second
                        ).background(colors.surfaceVariant, TelvyTheme.shapes.pill)
                    )
                }
            }
        }
    }
}

private const val PlaceholderSecondLine = 0.6f
private val PlaceholderLabel = 120.dp to 12.dp
private val PlaceholderTitle = 420.dp to 40.dp
private val PlaceholderMeta = 260.dp to 16.dp
private val PlaceholderButton = 112.dp to 40.dp

private operator fun Pair<Dp, Dp>.times(f: Float): Pair<Dp, Dp> = first * f to second

/** cards-and-rows-restyle §3.2 progress style: 3dp `primary` over an `outlineStrong` track. */
@Composable
private fun HeroProgress(fraction: Float) {
    val colors = TelvyTheme.colors
    Box(
        Modifier.fillMaxWidth().height(ProgressHeight).background(colors.outlineStrong).testTag(HomeTags.HERO_PROGRESS)
    ) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().background(colors.primary))
    }
}

private val ProgressHeight = 3.dp

@Composable
private fun heroMeta(video: Video): String {
    val now = remember { Clock.System.now() }
    val parts = listOf(video.channel.name, viewCountText(video.viewCount), relativeTimeText(video.publishedAt, now))
        .filter { it.isNotEmpty() }
    var text = parts.firstOrNull().orEmpty()
    parts.drop(1).forEach { text = stringResource(Res.string.format_separated, text, it) }
    return text
}

/** [LocalVideoBranding] of [video] (third-party §3.6.3), as `VideoCard` uses it. */
@Composable
private fun rememberBranding(video: Video) = LocalVideoBranding.current.let { provider ->
    produceState<VideoBranding?>(initialValue = null, video.id, provider) { value = provider.branding(video.id) }
}

/**
 * Non-focusable backdrop behind the Home list (§3.3.3): the featured video's image, or the focused card's after a
 * 300 ms debounce, crossfaded (alpha only), with one gradient scrim layer and the dimming when rows overlap it. Draws
 * nothing but `background` while [featured] is null.
 */
@Composable
internal fun HeroBackdrop(
    featured: Video?,
    state: HeroState,
    followsFocus: Boolean,
    restoring: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = TelvyTheme.colors
    val motion = TelvyTheme.motion
    val dim = remember { Animatable(0f) }
    LaunchedEffect(state, motion) {
        androidx.compose.runtime.snapshotFlow { state.dimmed }.collectLatest { dimmed ->
            val target = if (dimmed) 1f else 0f
            if (motion.reduced) {
                dim.snapTo(target)
            } else {
                dim.animateTo(target, tween(motion.fastMillis, easing = motion.standard))
            }
        }
    }
    BoxWithConstraints(
        // Decorative only: no semantics modifier anywhere in the backdrop (AC-19).
        modifier.fillMaxSize().onGloballyPositioned(state::onBackdropPositioned),
    ) {
        val targetPx = min(constraints.maxWidth, HeroDefaults.MAX_BACKDROP_PX)
        if (featured != null) {
            key(featured.id) { BackdropImages(featured, state, followsFocus, restoring, targetPx, motion) }
        } else {
            LocalBackdropProbe.current?.invoke(0)
        }
        Spacer(
            Modifier.fillMaxSize().drawWithCache {
                val background = colors.background
                onDrawBehind {
                    val bottom = state.regionBottomPx.coerceIn(0f, size.height)
                    drawScrim(background, bottom, state.textEndPx)
                    if (bottom < size.height) {
                        drawRect(
                            background,
                            topLeft = Offset(0f, bottom),
                            size = Size(size.width, size.height - bottom)
                        )
                    }
                    drawRect(background.copy(alpha = HeroDefaults.BACKDROP_DIMMED_ALPHA * dim.value))
                }
            },
        )
    }
}

/** Horizontal gradient (text column → transparent at ~65 %) and vertical gradient (→ opaque at [bottom]). */
private fun DrawScope.drawScrim(background: Color, bottom: Float, textEndPx: Float) {
    if (bottom <= 0f || size.width <= 0f) return
    val textEnd = (textEndPx / size.width).coerceIn(0f, 1f)
    val fadeEnd = max(HeroDefaults.SCRIM_FADE_END, min(1f, textEnd + FadeMargin))
    val text = background.copy(alpha = HeroDefaults.SCRIM_TEXT_ALPHA)
    drawRect(
        Brush.horizontalGradient(0f to text, textEnd to text, fadeEnd to Color.Transparent),
        size = Size(size.width, bottom),
    )
    drawRect(
        Brush.verticalGradient(
            0f to Color.Transparent,
            HeroDefaults.SCRIM_VERTICAL_START to Color.Transparent,
            1f to background,
            startY = 0f,
            endY = bottom,
        ),
        size = Size(size.width, bottom),
    )
}

private const val FadeMargin = 0.1f

/** One composed backdrop image: [painter] of [videoId]; null painter = failed (canvas colour only). */
private class Layer(val videoId: String, val painter: Painter?)

/** Current and previous image (at most two) and the crossfade progress between them. */
@Stable
private class Layers {
    var current: Layer? by mutableStateOf(null)
    var previous: Layer? by mutableStateOf(null)
    val progress = Animatable(1f)

    /** M3: an unfinished crossfade jumps to its end. */
    suspend fun finish() {
        progress.snapTo(1f)
        previous = null
    }

    suspend fun show(layer: Layer, motion: TelvyMotion) {
        if (current == null || motion.reduced) {
            previous = null
            current = layer
            progress.snapTo(1f)
            return
        }
        previous = current
        current = layer
        progress.snapTo(0f)
        progress.animateTo(1f, tween(motion.slowMillis, easing = motion.standard))
        previous = null
    }
}

@Suppress("LongParameterList")
@Composable
private fun BackdropImages(
    featured: Video,
    state: HeroState,
    followsFocus: Boolean,
    restoring: Boolean,
    targetPx: Int,
    motion: TelvyMotion,
) {
    val context = LocalPlatformContext.current
    // Resolved on the first real request only: the app installs the singleton factory before any image loads.
    val provided = LocalHeroImageLoader.current
    val loader = remember(context, provided) { lazy { provided ?: SingletonImageLoader.get(context) } }
    val branding = LocalVideoBranding.current
    val layers = remember { Layers() }
    LaunchedEffect(layers, followsFocus, targetPx) {
        val source = BackdropSource(context, loader, branding, targetPx)
        val effect = this
        var prefetches = emptyList<Job>()
        var first = !restoring
        try {
            androidx.compose.runtime.snapshotFlow { if (followsFocus) state.target else null }
                .distinctUntilChanged()
                .collectLatest { target ->
                    val video = target?.video ?: featured
                    layers.finish()
                    if (layers.current?.videoId == video.id.value) return@collectLatest
                    if (!first) delay(HeroDefaults.BackdropDebounce)
                    first = false
                    prefetches.forEach(Job::cancel)
                    prefetches = emptyList()
                    val painter = source.load(video)
                    if (target != null) {
                        prefetches = target.neighbours.take(HeroDefaults.MAX_PREFETCH).map { neighbour ->
                            effect.launch { source.prefetch(neighbour) }
                        }
                    }
                    layers.show(Layer(video.id.value, painter), motion)
                }
        } finally {
            prefetches.forEach(Job::cancel)
        }
    }
    val probe = LocalBackdropProbe.current
    val current = layers.current
    val previous = layers.previous
    probe?.invoke(listOfNotNull(current?.painter, previous?.painter).size)
    // The old image stays opaque under the new one fading in: the visible mix is (1 − p) old + p new, without the
    // dip towards the canvas that two complementary alphas would give.
    previous?.painter?.let { painter ->
        ImageLayer(painter, state) { 1f }
    }
    current?.painter?.let { painter ->
        ImageLayer(painter, state) { layers.progress.value }
    }
}

/** Requests backdrop-size images: `bestFor(min(width, 1280))`, at most 1280 × 720 (§3.3.3 size cap). */
private class BackdropSource(
    private val context: PlatformContext,
    private val loader: Lazy<ImageLoader>,
    private val branding: tv.telvy.core.ui.VideoBrandingProvider,
    private val targetPx: Int,
) {
    /** One attempt per source: the branded thumbnail, then the YouTube ones if that fails. Null: failed. */
    suspend fun load(video: Video): Painter? {
        val branded = branding.branding(video.id)?.thumbnail
        val sources = if (branded != null) listOf(listOf(branded), video.thumbnails) else listOf(video.thumbnails)
        sources.forEach { thumbnails ->
            val thumbnail = thumbnails.bestFor(targetPx) ?: return@forEach
            val result = loader.value.execute(request(thumbnail))
            if (result is SuccessResult) return result.image.asPainter(context)
        }
        return null
    }

    /** Loads into the memory and disk caches; cancelling the caller cancels the request. */
    suspend fun prefetch(video: Video) {
        video.thumbnails.bestFor(targetPx)?.let { loader.value.execute(request(it)) }
    }

    private fun request(thumbnail: Thumbnail): ImageRequest = ImageRequest.Builder(context)
        .data(thumbnail.url)
        .size(targetPx, targetPx * BackdropAspectHeight / BackdropAspectWidth)
        .scale(Scale.FIT)
        .build()
}

private const val BackdropAspectWidth = 16
private const val BackdropAspectHeight = 9

/** 16:9, cropped, top-end aligned, at least the area width and the image region height × 16/9 wide. */
@Composable
private fun ImageLayer(painter: Painter, state: HeroState, alpha: () -> Float) {
    Spacer(
        // Alpha in the draw phase only (M2); no graphicsLayer, which would add a semantics node (AC-19).
        Modifier.fillMaxSize().drawBehind {
            val layerAlpha = alpha()
            val width = max(size.width, state.regionBottomPx * BackdropAspectWidth / BackdropAspectHeight)
            val height = width * BackdropAspectHeight / BackdropAspectWidth
            val left = size.width - width
            val intrinsic = painter.intrinsicSize
            clipRect(left = max(0f, left), top = 0f, right = size.width, bottom = min(height, size.height)) {
                if (intrinsic.isUnspecifiedOrEmpty()) {
                    translate(left, 0f) { with(painter) { draw(Size(width, height), alpha = layerAlpha) } }
                } else {
                    val scale = max(width / intrinsic.width, height / intrinsic.height)
                    val drawn = Size(intrinsic.width * scale, intrinsic.height * scale)
                    translate(left + (width - drawn.width) / 2f, (height - drawn.height) / 2f) {
                        with(painter) { draw(drawn, alpha = layerAlpha) }
                    }
                }
            }
        },
    )
}

private fun Size.isUnspecifiedOrEmpty(): Boolean = this == Size.Unspecified || width <= 0f || height <= 0f

internal const val HeroKey = "tv.telvy.feature.home:hero"
private const val PlayKey = "tv.telvy.feature.home:hero:play"
private const val DetailsKey = "tv.telvy.feature.home:hero:details"

/**
 * Turns every bring-into-view request from inside the hero (a focused button) into one for the whole hero, so the
 * list shows the hero entirely; Android TV's default pivot `BringIntoViewSpec` would otherwise scroll a button to
 * 30 % of the viewport and cut off the title above it.
 */
private fun Modifier.revealWhole(): Modifier = this then RevealWholeElement

private data object RevealWholeElement : ModifierNodeElement<RevealWholeNode>() {
    override fun create(): RevealWholeNode = RevealWholeNode()

    override fun update(node: RevealWholeNode): Unit = Unit

    override fun InspectorInfo.inspectableProperties() {
        name = "revealWhole"
    }
}

private class RevealWholeNode : Modifier.Node(), BringIntoViewModifierNode {
    override suspend fun bringIntoView(childCoordinates: LayoutCoordinates, boundsProvider: () -> Rect?) {
        val own = requireLayoutCoordinates()
        bringIntoViewOfParent { if (own.isAttached) Rect(Offset.Zero, own.size.toSize()) else null }
    }
}
