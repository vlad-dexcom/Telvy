package tv.telvy.feature.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.Log
import tv.telvy.core.common.LogLevel
import tv.telvy.core.common.LogSink
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.focus.FocusBleed
import tv.telvy.core.designsystem.theme.TelvyMotion
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.designsystem.theme.darkTelvyColors
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.core.testing.RecordingLogSink
import tv.telvy.core.ui.LocalVideoBranding
import tv.telvy.core.ui.VideoBranding
import tv.telvy.core.ui.VideoBrandingProvider
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.FeedSection
import tv.telvy.data.youtube.api.HomeTopic
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.TrendingCategory.Live
import tv.telvy.data.youtube.api.TrendingCategory.Music
import tv.telvy.data.youtube.api.WatchProgress
import tv.telvy.data.youtube.testing.FakeAuthenticatedYouTube
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** tv-home-hero: the hero block, its focus and its backdrop on HomeScreen (AC-6 UI, AC-7…AC-9, AC-12…AC-20). */
@OptIn(ExperimentalTestApi::class)
@Suppress("TooManyFunctions", "LargeClass") // One test per acceptance-criterion aspect, plus helpers.
class HomeHeroScreenTest {
    private val previousLocale = Locale.getDefault()
    private val colors = darkTelvyColors()
    private val images = FakeImages()
    private val logs = RecordingLogSink()
    private var previousSink: LogSink = Log.sink
    private var previousLevel = Log.minLevel
    private val liveVideos = (1..8).map { video(it, "l").copy(title = "Live title $it").withThumbnails() }
    private val source = TrendingSource().apply {
        first[Live] = AppResult.Success(Page(liveVideos, null))
        first[Music] = AppResult.Success(Page((1..5).map { video(it, "m").withThumbnails() }, null))
    }
    private val played = mutableListOf<VideoId>()
    private val details = mutableListOf<VideoId>()
    private val opened = mutableListOf<VideoId>()

    @BeforeTest
    fun setUp() {
        Locale.setDefault(Locale.ENGLISH)
        previousSink = Log.sink
        previousLevel = Log.minLevel
        Log.sink = logs
        Log.minLevel = LogLevel.Verbose
    }

    @AfterTest
    fun tearDown() {
        Locale.setDefault(previousLocale)
        Log.sink = previousSink
        Log.minLevel = previousLevel
        // AC-22: no log entry carries a fixture title, video ID or thumbnail URL.
        val forbidden = liveVideos.flatMap { listOf(it.title, it.id.value) + it.thumbnails.map(Thumbnail::url) }
        logs.entries.forEach { entry -> forbidden.forEach { assertFalse(it in entry.message, entry.message) } }
    }

    @Suppress("LongParameterList")
    private fun ComposeUiTest.home(
        deviceType: DeviceType = DeviceType.Tv,
        width: Dp = 1920.dp,
        height: Dp = 1080.dp,
        padding: PaddingValues = PaddingValues(0.dp),
        auth: AuthRepository = TestAuthRepository(),
        youtube: FakeAuthenticatedYouTube = FakeAuthenticatedYouTube(),
        followsFocus: Boolean = true,
        reducedMotion: Boolean = false,
        branding: VideoBrandingProvider = VideoBrandingProvider.None,
        await: String? = HomeTags.HERO_PLAY,
    ): HomeViewModel {
        val viewModel = HomeViewModel(source, auth = { auth }, youtube = { youtube }, fallbackQuery = { null })
        setContent {
            Box(Modifier.requiredSize(width, height).testTag(Screen)) {
                TelvyRoot(deviceType = deviceType) {
                    TelvyTheme(motion = TelvyMotion(reduced = reducedMotion)) {
                        CompositionLocalProvider(
                            LocalHeroImageLoader provides images.loader,
                            LocalVideoBranding provides branding,
                            LocalBackdropProbe provides probe,
                        ) {
                            HomeScreen(
                                viewModel,
                                onOpenVideo = { opened += it },
                                onOpenChannel = {},
                                onOpenPlaylist = {},
                                onSignIn = {},
                                onPlay = { played += it },
                                onOpenDetails = { details += it },
                                contentPadding = padding,
                                backdropFollowsFocus = followsFocus,
                            )
                        }
                    }
                }
            }
        }
        if (await != null) waitUntil(timeoutMillis = 5_000) { exists(await) }
        waitForIdle()
        return viewModel
    }

    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.press(key: Key) {
        onRoot().performKeyInput { pressKey(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.card(v: Video) = onNodeWithTag(HomeTags.card(v.id))

    private fun ComposeUiTest.bounds(tag: String): DpRect = onNodeWithTag(tag).getBoundsInRoot()

    /** Pixel at ([x], [y]) dp of the test screen (the window centres a screen of another size). */
    private fun ComposeUiTest.pixel(x: Dp, y: Dp): Color {
        val origin = onNodeWithTag(Screen).getBoundsInRoot()
        val map = onRoot().captureToImage().toPixelMap()
        val scale = density.density
        val px = ((origin.left + x).value * scale).toInt()
        val py = ((origin.top + y).value * scale).toInt()
        return map[px.coerceIn(0, map.width - 1), py.coerceIn(0, map.height - 1)]
    }

    private fun Color.near(other: Color, tolerance: Float = 4f / 255f) =
        abs(red - other.red) <= tolerance && abs(green - other.green) <= tolerance &&
            abs(blue - other.blue) <= tolerance

    private val inHero = hasAnyAncestor(hasTestTag(HomeTags.HERO))
    private val channelItem = ContentItem.ChannelItem(fixtureChannel, null, null)

    private fun backdropRequests() = images.requests.filter { "maxresdefault" in it.url }

    // AC-7: visibility

    /** AC-7 (TV, Desktop 1280×800): label, title, metadata, Play and Details of the featured (first non-live) video. */
    @Test
    fun ac7HeroShowsOnTvAndDesktop() {
        listOf(
            DeviceType.Tv to (1920.dp to 1080.dp),
            DeviceType.Desktop to (1280.dp to 800.dp)
        ).forEach { (type, size) ->
            runComposeUiTest {
                home(type, size.first, size.second)
                onNode(hasText("Trending now") and inHero, useUnmergedTree = true).assertExists()
                onNode(hasText("Live title 1") and inHero, useUnmergedTree = true).assertExists()
                onNode(hasText("Channel", substring = true) and inHero, useUnmergedTree = true).assertExists()
                onNode(hasText("Play") and inHero, useUnmergedTree = true).assertExists()
                onNode(hasText("Details") and inHero, useUnmergedTree = true).assertExists()
                onNodeWithTag(HomeTags.HERO_PROGRESS).assertDoesNotExist()
            }
        }
    }

    /** AC-7: a ContinueWatching hero shows the progress bar and Resume; a live hero the LIVE badge, no progress. */
    @Test
    fun ac7ContinueWatchingAndLiveHero() {
        runComposeUiTest {
            val youtube = FakeAuthenticatedYouTube().apply {
                homeFeedResults = mapOf(
                    HomeTopic.ForYou to feed(
                        FeedSection(
                            "Recommended",
                            listOf(FeedEntry(ContentItem.VideoItem(vod(1, "r")), WatchProgress(0.5f))),
                            null,
                        ),
                    ),
                )
            }
            home(auth = TestAuthRepository(accounts = listOf(accountA), active = accountA), youtube = youtube)
            onNodeWithTag(HomeTags.HERO_PROGRESS).assertExists()
            onNode(hasText("Resume") and inHero, useUnmergedTree = true).assertExists()
            onNode(hasText("Continue watching") and inHero, useUnmergedTree = true).assertExists()
        }
        runComposeUiTest {
            source.first[Live] = AppResult.Success(Page(listOf(live(1)), null))
            source.first[Music] = AppResult.Success(Page(emptyList(), null))
            home()
            onNode(hasText("LIVE") and inHero, useUnmergedTree = true).assertExists()
            onNodeWithTag(HomeTags.HERO_PROGRESS).assertDoesNotExist()
        }
    }

    /** AC-7: no hero on Phone (360×640) or on a compact Desktop window (500×800). */
    @Test
    fun ac7NoHeroOnPhoneOrCompactDesktop() {
        listOf(DeviceType.Phone to 360.dp, DeviceType.Desktop to 500.dp).forEach { (type, width) ->
            runComposeUiTest {
                home(
                    type,
                    width,
                    if (type == DeviceType.Phone) 640.dp else 800.dp,
                    await = HomeTags.card(liveVideos[0].id)
                )
                onNodeWithTag(HomeTags.HERO).assertDoesNotExist()
                onNodeWithTag(HomeTags.HERO_PLACEHOLDER).assertDoesNotExist()
                assertEquals(emptyList(), images.requests)
            }
        }
    }

    // AC-8 / AC-9: focus

    /** AC-8: initial focus on Play; a personal first page without videos keeps the first-card rule. */
    @Test
    fun ac8InitialFocus() {
        runComposeUiTest {
            home()
            onNodeWithTag(HomeTags.HERO_PLAY).assertIsFocused()
        }
        runComposeUiTest {
            val youtube = FakeAuthenticatedYouTube().apply {
                homeFeedResults = mapOf(
                    HomeTopic.ForYou to feed(
                        FeedSection("Channels", listOf(FeedEntry(channelItem)), null),
                    ),
                )
            }
            home(
                auth = TestAuthRepository(accounts = listOf(accountA), active = accountA),
                youtube = youtube,
                await = HomeTags.channelCard(fixtureChannel.id),
            )
            onNodeWithTag(HomeTags.HERO).assertDoesNotExist()
            onNodeWithTag(HomeTags.channelCard(fixtureChannel.id)).assertIsFocused()
        }
    }

    /** AC-8: an element the user focused before the hero appears keeps focus. */
    @Test
    fun ac8HeroArrivingLaterDoesNotMoveFocus() = runComposeUiTest {
        val gate = CompletableDeferred<Unit>()
        source.first[Live] = AppResult.Success(Page(listOf(live(1), live(2)), null))
        source.gates[Music] = gate
        home(await = HomeTags.card(live(1).id))
        onNodeWithTag(HomeTags.HERO_PLACEHOLDER).assertExists()
        card(live(2)).performSemanticsAction(SemanticsActions.RequestFocus)
        waitForIdle()
        gate.complete(Unit)
        waitUntil(timeoutMillis = 5_000) { exists(HomeTags.HERO_PLAY) }
        card(live(2)).assertIsFocused()
        onNodeWithTag(HomeTags.HERO_PLAY).assertIsNotFocused()
    }

    /** AC-9: Right/Left between the buttons, Down to the first card, Up back to the last focused button. */
    @Test
    fun ac9DpadAroundTheHero() = runComposeUiTest {
        home()
        press(Key.DirectionUp)
        onNodeWithTag(HomeTags.HERO_PLAY).assertIsFocused()
        press(Key.DirectionRight)
        onNodeWithTag(HomeTags.HERO_DETAILS).assertIsFocused()
        press(Key.DirectionDown)
        card(liveVideos[0]).assertIsFocused()
        press(Key.DirectionRight)
        card(liveVideos[1]).assertIsFocused()
        press(Key.DirectionUp)
        onNodeWithTag(HomeTags.HERO_DETAILS).assertIsFocused()
        waitForIdle()
        assertEquals(bounds(HomeTags.LIST).top, bounds(HomeTags.HERO).top)
        press(Key.DirectionLeft)
        onNodeWithTag(HomeTags.HERO_PLAY).assertIsFocused()
        press(Key.Enter)
        assertEquals(listOf(liveVideos[0].id), played)
        press(Key.DirectionRight)
        press(Key.Enter)
        assertEquals(listOf(liveVideos[0].id), details)
        assertEquals(emptyList(), opened)
    }

    /**
     * AC-9 (Android TV): under a pivot BringIntoViewSpec (Android TV's default puts a focused element at 30 % of the
     * viewport) focusing Play, initially and with Up from the first row, shows the whole hero at the list's top.
     */
    @OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
    @Test
    fun ac9HeroStaysWholeUnderATvPivotSpec() = runComposeUiTest {
        val pivot = object : androidx.compose.foundation.gestures.BringIntoViewSpec {
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
                offset - containerSize * 0.3f
        }
        val viewModel = HomeViewModel(source, auth = { TestAuthRepository() }, youtube = { error("guest") })
        setContent {
            Box(Modifier.requiredSize(960.dp, 540.dp)) {
                TelvyRoot(deviceType = DeviceType.Tv) {
                    CompositionLocalProvider(
                        LocalHeroImageLoader provides images.loader,
                        androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides pivot,
                    ) {
                        HomeScreen(viewModel, onOpenVideo = {}, onOpenChannel = {}, onOpenPlaylist = {}, onSignIn = {})
                    }
                }
            }
        }
        waitUntil(timeoutMillis = 5_000) { exists(HomeTags.HERO_PLAY) }
        waitForIdle()
        onNodeWithTag(HomeTags.HERO_PLAY).assertIsFocused()
        assertEquals(bounds(HomeTags.LIST).top, bounds(HomeTags.HERO).top)
        press(Key.DirectionDown)
        press(Key.DirectionUp)
        onNodeWithTag(HomeTags.HERO_PLAY).assertIsFocused()
        assertEquals(bounds(HomeTags.LIST).top, bounds(HomeTags.HERO).top)
    }

    /** AC-9 (personal): Up from Play reaches a chip. */
    @Test
    fun ac9UpFromPlayReachesTheChips() = runComposeUiTest {
        val youtube = FakeAuthenticatedYouTube().apply {
            homeFeedResults = mapOf(HomeTopic.ForYou to feed(shelf("Recommended", 1..4, "r")))
        }
        home(auth = TestAuthRepository(accounts = listOf(accountA), active = accountA), youtube = youtube)
        press(Key.DirectionUp)
        onNode(isFocused() and hasAnyAncestor(hasTestTag(HomeTags.CHIPS))).assertExists()
    }

    // AC-12: placeholder

    /** AC-12: a non-focusable placeholder of the final height; the first row does not move when the hero arrives. */
    @Test
    fun ac12PlaceholderKeepsTheRowsInPlace() = runComposeUiTest {
        val gate = CompletableDeferred<Unit>()
        source.first[Live] = AppResult.Success(Page(listOf(live(1), live(2)), null))
        source.gates[Music] = gate
        home(await = HomeTags.card(live(1).id))
        val placeholder = onNodeWithTag(HomeTags.HERO_PLACEHOLDER)
        placeholder.assertExists()
        assertFalse(placeholder.fetchSemanticsNode().config.contains(SemanticsProperties.Focused))
        val before = bounds(HomeTags.row(Live))
        val placeholderHeight = bounds(HomeTags.HERO_PLACEHOLDER).let { it.bottom - it.top }
        gate.complete(Unit)
        waitUntil(timeoutMillis = 5_000) { exists(HomeTags.HERO) }
        waitForIdle()
        assertEquals(before, bounds(HomeTags.row(Live)))
        assertEquals(placeholderHeight, bounds(HomeTags.HERO).let { it.bottom - it.top })
    }

    // AC-13 / AC-14 / AC-16: backdrop

    /** AC-13: rapid traversal loads only the card it stops on, after 300 ms; Play returns to the featured image. */
    @Test
    fun ac13DebounceAndTarget() = runComposeUiTest {
        home()
        assertEquals(listOf(liveVideos[0].maxres()), backdropRequests().map { it.url })
        press(Key.DirectionDown)
        val stable = listOf(HomeTags.HERO, HomeTags.row(Live), HomeTags.row(Music)).associateWith { bounds(it) }
        mainClock.autoAdvance = false
        repeat(3) {
            onRoot().performKeyInput { pressKey(Key.DirectionRight) }
            mainClock.advanceTimeBy(100)
        }
        card(liveVideos[3]).assertIsFocused()
        mainClock.advanceTimeBy(350)
        mainClock.autoAdvance = true
        waitForIdle()
        // The featured image, then card 4's only; cards 2 and 3 were passed over (3 and 5 follow as prefetches, AC-16).
        val urls = backdropRequests().map { it.url }
        assertEquals(listOf(liveVideos[0].maxres(), liveVideos[3].maxres()), urls.take(2))
        assertFalse(liveVideos[1].maxres() in urls)
        assertEquals(setOf(liveVideos[2].maxres(), liveVideos[4].maxres()), urls.drop(2).toSet())
        stable.forEach { (tag, rect) -> assertEquals(rect, bounds(tag), tag) }

        press(Key.DirectionUp)
        onNodeWithTag(HomeTags.HERO_PLAY).assertIsFocused()
        mainClock.advanceTimeBy(400)
        waitForIdle()
        assertEquals(liveVideos[0].maxres(), backdropRequests().last().url)
    }

    /** AC-13 (personal): focusing a channel card keeps the backdrop on the previous target. */
    @Test
    fun ac13ChannelCardKeepsTheBackdrop() = runComposeUiTest {
        val featured = vod(1, "r").withThumbnails()
        val youtube = FakeAuthenticatedYouTube().apply {
            homeFeedResults = mapOf(
                HomeTopic.ForYou to feed(
                    FeedSection(
                        "Mixed",
                        listOf(FeedEntry(ContentItem.VideoItem(featured)), FeedEntry(channelItem)),
                        null,
                    ),
                ),
            )
        }
        home(auth = TestAuthRepository(accounts = listOf(accountA), active = accountA), youtube = youtube)
        press(Key.DirectionDown)
        press(Key.DirectionRight)
        onNodeWithTag(HomeTags.channelCard(fixtureChannel.id)).assertIsFocused()
        mainClock.advanceTimeBy(500)
        waitForIdle()
        assertEquals(listOf(featured.maxres()), backdropRequests().map { it.url }.distinct())
    }

    /** AC-13: scrolling the hero away dims the backdrop to BACKDROP_DIMMED_ALPHA; back at the hero it is undimmed. */
    @Test
    fun ac13DimmedWhileRowsOverlapTheImage() = runComposeUiTest {
        home(width = 960.dp, height = 540.dp)
        // Top edge, in the gutter between the 3rd and 4th card (960 dp TV: 240 dp cards, 40 dp gutters).
        val corner = 820.dp to 4.dp
        assertTrue(pixel(corner.first, corner.second).near(Color.White), "undimmed image in the top-end corner")
        press(Key.DirectionDown)
        press(Key.DirectionDown)
        press(Key.DirectionDown)
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        val dimmed = colors.background.copy(alpha = HeroDefaults.BACKDROP_DIMMED_ALPHA).compositeOver(Color.White)
        assertTrue(pixel(corner.first, corner.second).near(dimmed), "dimmed: ${pixel(corner.first, corner.second)}")
        repeat(4) { press(Key.DirectionUp) }
        onNodeWithTag(HomeTags.HERO_PLAY).assertIsFocused()
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        assertTrue(
            pixel(corner.first, corner.second).near(Color.White),
            "undimmed: ${pixel(corner.first, corner.second)}"
        )
    }

    /** AC-14: alpha-only crossfade (both images mid-way), instant with reduced motion; size cap; no blur in code. */
    @Test
    fun ac14CrossfadeSizeAndNoBlur() {
        val card = liveVideos[1]
        images.colorOf = { if (it == card.maxres()) Color.Blue else Color.Red }
        runComposeUiTest {
            var maxComposed = 0
            setProbe { maxComposed = max(maxComposed, it) }
            home(width = 960.dp, height = 540.dp)
            press(Key.DirectionDown)
            mainClock.autoAdvance = false
            onRoot().performKeyInput { pressKey(Key.DirectionRight) }
            mainClock.advanceTimeBy(HeroDefaults.BackdropDebounce.inWholeMilliseconds)
            val frames = (1..TelvyMotion().slowMillis / 16).map {
                mainClock.advanceTimeBy(16)
                pixel(820.dp, 4.dp)
            }
            // Both images present mid-way: red (old) and blue (new) mixed.
            assertTrue(frames.any { it.red > 0.1f && it.blue > 0.1f }, "an intermediate frame: $frames")
            mainClock.advanceTimeBy(TelvyMotion().slowMillis.toLong() + 32)
            val end = pixel(820.dp, 4.dp)
            assertTrue(end.blue > 0.1f && end.red < 0.1f, "new image only: $end")
            mainClock.autoAdvance = true
            assertTrue(maxComposed <= 2, "at most two backdrop images: $maxComposed")
        }
        runComposeUiTest {
            home(width = 960.dp, height = 540.dp, reducedMotion = true)
            press(Key.DirectionDown)
            mainClock.autoAdvance = false
            onRoot().performKeyInput { pressKey(Key.DirectionRight) }
            mainClock.advanceTimeBy(HeroDefaults.BackdropDebounce.inWholeMilliseconds + 16)
            mainClock.advanceTimeBy(16)
            val swapped = pixel(820.dp, 4.dp)
            assertTrue(swapped.blue > 0.1f && swapped.red < 0.1f, "no intermediate frame with reduced motion: $swapped")
            mainClock.autoAdvance = true
        }
        images.requests.forEach { request ->
            assertTrue((request.width ?: 0) <= HeroDefaults.MAX_BACKDROP_PX, "$request")
            assertTrue((request.height ?: 0) <= 720, "$request")
        }
        assertTrue(images.urls.all { it.endsWith("maxresdefault.jpg") }, "bestFor(min(width, 1280))")
        val sources = File("src/commonMain").walkTopDown().filter { it.extension == "kt" }.toList()
        assertTrue(sources.isNotEmpty())
        sources.forEach { file ->
            listOf(
                "blur(",
                "RenderEffect",
                "BlurEffect"
            ).forEach { assertFalse(it in file.readText(), "${file.name}: $it") }
        }
    }

    /** AC-16: the featured image first; settling on card 3 prefetches 2 and 4; settling on 7 cancels them. */
    @Test
    fun ac16Prefetch() = runComposeUiTest {
        home()
        assertEquals(listOf(liveVideos[0].maxres()), images.urls)
        listOf(1, 3).forEach { images.gates[liveVideos[it].maxres()] = CompletableDeferred() }
        press(Key.DirectionDown)
        press(Key.DirectionRight)
        press(Key.DirectionRight)
        card(liveVideos[2]).assertIsFocused()
        mainClock.advanceTimeBy(400)
        waitForIdle()
        assertTrue(images.urls.containsAll(listOf(liveVideos[1].maxres(), liveVideos[3].maxres())), "${images.urls}")
        repeat(4) { press(Key.DirectionRight) }
        card(liveVideos[6]).assertIsFocused()
        mainClock.advanceTimeBy(400)
        waitForIdle()
        assertTrue(
            images.cancelled.containsAll(listOf(liveVideos[1].maxres(), liveVideos[3].maxres())),
            "${images.cancelled}"
        )
        assertTrue(images.urls.contains(liveVideos[6].maxres()))
    }

    /** AC-16: with backdropFollowsFocus = false focus never loads an image. */
    @Test
    fun ac16NoFollowWithoutFollowsFocus() = runComposeUiTest {
        home(followsFocus = false)
        press(Key.DirectionDown)
        press(Key.DirectionRight)
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        assertEquals(listOf(liveVideos[0].maxres()), images.urls)
    }

    // AC-17: overscan

    /** AC-17: the backdrop covers the overscan; text, buttons and rows stay inside the 48/27 dp safe area. */
    @Test
    fun ac17BackdropUnderTheOverscan() = runComposeUiTest {
        home(width = 960.dp, height = 540.dp, padding = PaddingValues(horizontal = 48.dp, vertical = 27.dp))
        assertFalse(pixel(955.dp, 3.dp).near(colors.background), "image in the top-end overscan corner")
        listOf(HomeTags.HERO_TITLE, HomeTags.HERO_PLAY, HomeTags.HERO_DETAILS, HomeTags.row(Live)).forEach { tag ->
            val rect = bounds(tag)
            assertTrue(rect.left >= 48.dp && rect.right <= 960.dp - 48.dp && rect.top >= 27.dp, "$tag $rect")
        }
    }

    // AC-18: failure and branding

    /** AC-18: rejected URLs never reach the fetcher; a failing image is tried once; title and buttons stay usable. */
    @Test
    fun ac18FailureAndPolicy() {
        runComposeUiTest {
            val rejected = liveVideos[0].copy(
                thumbnails = listOf(
                    Thumbnail("http://i.ytimg.com/vi/x/maxresdefault.jpg", 1280, 720),
                    Thumbnail("https://evil.example.com/x.jpg", 1280, 720),
                    Thumbnail("https://user.googleusercontent.com/x.jpg", 1280, 720),
                ),
            )
            source.first[Live] = AppResult.Success(Page(listOf(rejected), null))
            home()
            assertEquals(emptyList(), images.requests)
            assertTrue(pixel(1900.dp, 4.dp).near(colors.background))
            onNodeWithTag(HomeTags.HERO_PLAY).performSemanticsAction(SemanticsActions.OnClick)
            assertEquals(listOf(rejected.id), played)
        }
        runComposeUiTest {
            images.requests.clear()
            source.first[Live] = AppResult.Success(Page(liveVideos, null))
            images.failing += liveVideos[0].maxres()
            home()
            mainClock.advanceTimeBy(2_000)
            waitForIdle()
            assertEquals(1, images.urls.count { it == liveVideos[0].maxres() })
            onNodeWithTag(HomeTags.HERO_TITLE).assertExists()
        }
    }

    /** AC-18: with a DeArrow branding provider the hero title and backdrop image follow it. */
    @Test
    fun ac18BrandingFollowsDeArrow() = runComposeUiTest {
        val branded = "https://dearrow-thumb.ajay.app/api/v1/getThumbnail?videoID=x&time=1"
        val provider = VideoBrandingProvider { id ->
            if (id == liveVideos[0].id) VideoBranding("Branded title", Thumbnail(branded, 1280, 720)) else null
        }
        home(branding = provider)
        waitUntil {
            onAllNodes(
                hasText("Branded title") and inHero,
                useUnmergedTree = true
            ).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(branded, images.urls.first())
    }

    // AC-18a / AC-19 / AC-20

    /** AC-18a: focused Play and Details show the ring on all four sides; the hero keeps its bounds. */
    @Test
    fun ac18aFocusRingIsNotClipped() = runComposeUiTest {
        home(width = 960.dp, height = 540.dp)
        val atRest = bounds(HomeTags.HERO)
        assertEquals(bounds(HomeTags.LIST).top, atRest.top)
        onNodeWithTag(HomeTags.HERO_PLAY).assertIsFocused()
        assertEquals(listOf(true, true, true, true), ringSides(HomeTags.HERO_PLAY))
        press(Key.DirectionRight)
        assertEquals(listOf(true, true, true, true), ringSides(HomeTags.HERO_DETAILS))
        assertEquals(atRest, bounds(HomeTags.HERO))
    }

    /** AC-19: buttons with Role.Button and descriptions, the title as heading, a semantics-free backdrop. */
    @Test
    fun ac19Accessibility() = runComposeUiTest {
        home()
        val title = liveVideos[0].title
        listOf(HomeTags.HERO_PLAY to "Play $title", HomeTags.HERO_DETAILS to "Details: $title").forEach { (tag, text) ->
            val config = onNodeWithTag(tag).fetchSemanticsNode().config
            assertEquals(Role.Button, config[SemanticsProperties.Role])
            assertEquals(listOf(text), config[SemanticsProperties.ContentDescription])
        }
        assertTrue(
            onNodeWithTag(
                HomeTags.HERO_TITLE,
                useUnmergedTree = true
            ).fetchSemanticsNode().config.contains(SemanticsProperties.Heading)
        )
    }

    /** AC-19: the backdrop alone (with an image drawn) has no semantics node. */
    @Test
    fun ac19BackdropHasNoSemantics() = runComposeUiTest {
        var show by mutableStateOf(false)
        setContent {
            Box(Modifier.requiredSize(960.dp, 540.dp)) {
                TelvyRoot(deviceType = DeviceType.Tv) {
                    CompositionLocalProvider(LocalHeroImageLoader provides images.loader) {
                        if (show) HeroBackdrop(liveVideos[0], HeroState(), followsFocus = true, restoring = false)
                    }
                }
            }
        }
        waitForIdle()
        val without = semanticsNodeCount()
        show = true
        waitUntil { images.urls.isNotEmpty() }
        waitForIdle()
        assertEquals(without, semanticsNodeCount(), allConfigs())
    }

    private fun ComposeUiTest.allConfigs(): String {
        fun all(node: androidx.compose.ui.semantics.SemanticsNode): List<String> =
            listOf("${node.config}") + node.children.flatMap(::all)
        return all(onRoot(useUnmergedTree = true).fetchSemanticsNode()).joinToString(" | ")
    }

    private fun ComposeUiTest.semanticsNodeCount(): Int {
        fun count(node: androidx.compose.ui.semantics.SemanticsNode): Int = 1 + node.children.sumOf(::count)
        return count(onRoot(useUnmergedTree = true).fetchSemanticsNode())
    }

    /** AC-20: Russian hero texts. */
    @Test
    fun ac20RussianStrings() = runComposeUiTest {
        Locale.setDefault(Locale.forLanguageTag("ru"))
        home()
        listOf("Сейчас в тренде", "Смотреть", "Подробнее").forEach {
            onNode(hasText(it) and inHero, useUnmergedTree = true).assertExists()
        }
    }

    // AC-6 (UI): identity change while decoding

    /** AC-6 (UI): switching identity while A's image loads cancels it; nothing of A is drawn; B's image follows. */
    @Test
    fun ac6IdentitySwitchDropsTheBackdrop() = runComposeUiTest {
        val a = vod(1, "a").withThumbnails()
        val b = vod(1, "b").withThumbnails()
        images.colorOf = { if (it == a.maxres()) Color.Red else Color.Blue }
        images.gates[a.maxres()] = CompletableDeferred()
        val auth = TestAuthRepository(accounts = listOf(accountA, accountB), active = accountA)
        val bound = AccountBoundYouTube(auth)
        bound.results[accountA.id] = feed(FeedSection("A", listOf(FeedEntry(ContentItem.VideoItem(a))), null))
        bound.results[accountB.id] = feed(FeedSection("B", listOf(FeedEntry(ContentItem.VideoItem(b))), null))
        val viewModel = HomeViewModel(source, auth = { auth }, youtube = { bound }, fallbackQuery = { null })
        setContent {
            Box(Modifier.requiredSize(960.dp, 540.dp).testTag(Screen)) {
                TelvyRoot(deviceType = DeviceType.Tv) {
                    CompositionLocalProvider(LocalHeroImageLoader provides images.loader) {
                        HomeScreen(viewModel, onOpenVideo = {}, onOpenChannel = {}, onOpenPlaylist = {}, onSignIn = {})
                    }
                }
            }
        }
        waitUntil(timeoutMillis = 5_000) { images.urls.contains(a.maxres()) }
        kotlinx.coroutines.runBlocking { auth.switchTo(accountB.id) }
        waitUntil(timeoutMillis = 5_000) { images.urls.contains(b.maxres()) }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        assertTrue(a.maxres() in images.cancelled)
        val corner = pixel(820.dp, 4.dp)
        assertTrue(corner.blue > 0.1f && corner.red < 0.1f, "B's image only: $corner")
    }

    /** AC-15: WCAG contrast of the scrim constants over a pure-white image (designsystem-v2 AC-2 formula). */
    @Test
    fun ac15ScrimContrast() {
        val white = Color.White
        val text = colors.background.copy(alpha = HeroDefaults.SCRIM_TEXT_ALPHA).compositeOver(white)
        assertTrue(contrast(colors.onSurface, text) >= AA_TEXT)
        assertTrue(contrast(colors.onSurfaceVariant, text) >= AA_TEXT)
        assertTrue(contrast(colors.focusRing, text) >= AA_UI)
        assertTrue(HeroDefaults.BACKDROP_DIMMED_ALPHA >= colors.scrim.alpha)
        val dimmed = colors.background.copy(alpha = HeroDefaults.BACKDROP_DIMMED_ALPHA).compositeOver(white)
        assertTrue(contrast(colors.onSurface, dimmed) >= AA_TEXT)
        assertTrue(contrast(colors.error, dimmed) >= AA_UI)
        assertTrue(contrast(colors.focusRing, dimmed) >= AA_UI)
    }

    private fun contrast(a: Color, b: Color): Double {
        val la = a.luminance().toDouble()
        val lb = b.luminance().toDouble()
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    /** Whether `focusRing` pixels lie within FocusBleed outside the middle of the top, bottom, left, right sides. */
    private fun ComposeUiTest.ringSides(tag: String): List<Boolean> {
        val ring = colors.focusRing
        val map = onRoot().captureToImage().toPixelMap()
        val root = onRoot().getBoundsInRoot()
        val scale = map.width / (root.right - root.left).value
        val b = onNodeWithTag(tag).getBoundsInRoot()
        fun px(v: Dp) = (v.value * scale).toInt()
        val l = px(b.left)
        val t = px(b.top)
        val r = px(b.right)
        val bo = px(b.bottom)
        val band = px(FocusBleed)
        val cx = (l + r) / 2
        val cy = (t + bo) / 2
        fun any(points: List<Pair<Int, Int>>) =
            points.any { (x, y) -> x in 0 until map.width && y in 0 until map.height && map[x, y] == ring }
        return listOf(
            any((1..band).map { cx to t - it }),
            any((0 until band).map { cx to bo + it }),
            any((1..band).map { l - it to cy }),
            any((0 until band).map { r + it to cy }),
        )
    }

    private var probe: ((Int) -> Unit)? = null

    private fun setProbe(block: (Int) -> Unit) {
        probe = block
    }

    private companion object {
        const val Screen = "test_screen"
        const val AA_TEXT = 4.5
        const val AA_UI = 3.0
    }
}
