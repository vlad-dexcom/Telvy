@file:OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)

package tv.telvy.feature.player

import tv.telvy.core.ui.TelvyIcon
import tv.telvy.core.ui.TelvyIconButton
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.down
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.up
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.resetMain
import tv.telvy.core.common.AppResult
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.theme.TelvyMotion
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.designsystem.theme.TelvyTheme
import tv.telvy.core.designsystem.theme.darkTelvyColors
import tv.telvy.core.model.Segment
import tv.telvy.core.model.SegmentCategory
import tv.telvy.core.model.SubtitleTrack
import tv.telvy.data.youtube.api.Chapter
import tv.telvy.data.youtube.testing.FakePlaybackHistory
import tv.telvy.player.api.PlayerController
import tv.telvy.player.api.SegmentAction
import tv.telvy.player.api.SegmentProvider
import tv.telvy.player.api.SubtitleCue
import tv.telvy.player.api.ui.ScaleMode
import tv.telvy.player.api.ui.VideoSurfaceRenderer
import tv.telvy.player.testing.FakePlayerController
import tv.telvy.player.testing.PlayerFixtures
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** player-overlay-restyle AC-2…AC-19 (AC-1: the existing suites stay unchanged; AC-10/AC-11: geometry tests). */
@Suppress("TooManyFunctions", "LargeClass") // one or more tests per AC
class PlayerOverlayRestyleTest {
    private val previousLocale = Locale.getDefault()
    private val colors = darkTelvyColors()
    private val events = mutableListOf<String>()
    private val casts = mutableListOf<CastContext>()

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun tearDown() {
        Locale.setDefault(previousLocale)
        Dispatchers.resetMain()
    }

    /** Fills the video surface with one opaque colour, so scrim pixels can be compared exactly. */
    private class SolidRenderer(private val color: Color) : VideoSurfaceRenderer {
        @Composable
        override fun VideoSurface(controller: PlayerController, modifier: Modifier, scaleMode: ScaleMode) {
            Box(modifier.background(color))
        }
    }

    private class CueController(f: FakePlayerController, override val cues: StateFlow<List<SubtitleCue>>) :
        PlayerController by f

    private class Pip : PictureInPictureControl {
        override val isSupported = true

        override fun enter() = true
    }

    private class Fullscreen : FullscreenControl {
        override val isFullscreen: StateFlow<Boolean> = MutableStateFlow(false)

        override fun setFullscreen(value: Boolean) = Unit
    }

    private class Screen(val h: PlayerHarness, val fake: FakePlayerController)

    @Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
    private fun ComposeUiTest.screen(
        device: DeviceType,
        allOptional: Boolean = false,
        surface: Color = Color.White,
        chapters: List<Chapter> = emptyList(),
        segments: List<Segment> = emptyList(),
        segmentAction: SegmentAction = SegmentAction.Show,
        live: Boolean = false,
        cues: List<SubtitleCue> = emptyList(),
        reducedMotion: Boolean = false,
        subtitles: List<SubtitleTrack> = PlayerFixtures.subtitles,
        size: Pair<Int, Int>? = null,
    ): Screen {
        val fake = FakePlayerController()
        val controller = if (cues.isEmpty()) fake else CueController(fake, MutableStateFlow(cues))
        val engine = FakeEngine(
            controller = controller,
            pictureInPicture = if (allOptional) Pip() else null,
            fullscreen = if (allOptional) Fullscreen() else null,
        )
        val source = PlayerTestData.source().apply {
            val video = PlayerTestData.video.let { if (live) it.copy(isLive = true, duration = null) else it }
            videoDetailsResult = AppResult.Success(PlayerTestData.details.copy(video = video, chapters = chapters))
            val streams = if (live) {
                PlayerFixtures.liveItem(PlayerTestData.videoId).streams.copy(isLive = true)
            } else {
                PlayerFixtures.streamInfo(subtitles = subtitles)
            }
            streamsResult = AppResult.Success(streams)
        }
        val segmentSource = FakeSegmentSource(
            SegmentProvider { segments },
            SegmentCategory.entries.associateWith { segmentAction },
        )
        val history = if (allOptional) FakePlaybackHistory(mapOf(PlayerTestData.videoId to 125.seconds)) else null
        val h = runOnIdle {
            PlayerHarness(
                source = source,
                engine = engine,
                segments = segmentSource,
                history = history ?: tv.telvy.data.youtube.api.PlaybackHistory.None,
            )
        }
        val (width, height) = size ?: when (device) {
            DeviceType.Tv -> 960 to 540
            DeviceType.Phone -> 360 to 640
            DeviceType.Desktop -> 1024 to 640
        }
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                Box(Modifier.requiredSize(width.dp, height.dp)) {
                    TelvyRoot(deviceType = device) {
                        val content = @Composable {
                            PlayerScreen(
                                viewModel = h.viewModel,
                                surfaceRenderer = SolidRenderer(surface),
                                onNavigate = { events += "navigate(${it.videoId})" },
                                onOpenChannel = {},
                                onBack = {},
                                onOpenDetails = if (allOptional && device == DeviceType.Tv) { _ -> } else null,
                                pictureInPicture = engine.pictureInPicture,
                                fullscreen = engine.fullscreen,
                                castButton = if (allOptional) {
                                    { context ->
                                        TelvyIconButton(TelvyIcon.Cast, "Cast", onClick = { casts += context() })
                                    }
                                } else {
                                    null
                                },
                            )
                        }
                        if (reducedMotion) {
                            TelvyTheme(motion = TelvyMotion(reduced = true), content = content)
                        } else {
                            content()
                        }
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle {
            fake.becomeReady()
            if (!live) fake.setDuration(100.seconds)
        }
        waitForIdle()
        return Screen(h, fake)
    }

    private fun ComposeUiTest.press(key: Key, times: Int = 1) = repeat(times) {
        onRoot().performKeyInput { pressKey(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.exists(tag: String): Boolean =
        onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.bounds(tag: String): DpRect = onNodeWithTag(tag, useUnmergedTree = true).getBoundsInRoot()

    private fun ComposeUiTest.pause(s: Screen, at: Duration) {
        runOnIdle {
            s.fake.advanceTo(at)
            s.h.viewModel.pause()
            s.h.viewModel.onUserActivity()
        }
        waitForIdle()
    }

    private fun SemanticsNode.isFocusable(): Boolean = config.getOrNull(SemanticsProperties.Focused) != null

    private fun SemanticsNode.subtree(): List<SemanticsNode> = listOf(this) + children.flatMap { it.subtree() }

    private fun ComposeUiTest.focusableCount(tag: String): Int =
        onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().subtree().count { it.isFocusable() }

    private fun ComposeUiTest.focusedTag(): String? = onAllNodes(hasFocused())
        .fetchSemanticsNodes().firstOrNull()?.config?.getOrNull(SemanticsProperties.TestTag)

    private fun hasFocused() = androidx.compose.ui.test.SemanticsMatcher.expectValue(SemanticsProperties.Focused, true)

    private fun ComposeUiTest.onAllNodes(matcher: androidx.compose.ui.test.SemanticsMatcher) =
        onAllNodes(matcher, useUnmergedTree = false)

    private fun ComposeUiTest.rootPixels(): Pair<PixelMap, DpRect> {
        val root = onNodeWithTag(PlayerTags.ROOT)
        return root.captureToImage().toPixelMap() to root.getBoundsInRoot()
    }

    private fun assertColor(expected: Color, actual: Color, what: String, tolerance: Int = 2) {
        val e = listOf(expected.red, expected.green, expected.blue).map { (it * 255).toInt() }
        val a = listOf(actual.red, actual.green, actual.blue).map { (it * 255).toInt() }
        assertTrue(e.zip(a).all { (x, y) -> abs(x - y) <= tolerance }, "$what: expected $expected, was $actual")
    }

    private fun Color.luma(): Float = 0.299f * red + 0.587f * green + 0.114f * blue

    private fun Color.distanceTo(other: Color): Float =
        maxOf(abs(red - other.red), abs(green - other.green), abs(blue - other.blue)) * 255f

    private fun DpRect.intersects(other: DpRect): Boolean =
        left < other.right && other.left < right && top < other.bottom && other.top < bottom

    private fun DpRect.isInside(window: DpRect): Boolean =
        left >= window.left - 0.5.dp && top >= window.top - 0.5.dp &&
            right <= window.right + 0.5.dp && bottom <= window.bottom + 0.5.dp

    // ---- §4.1 Preserved behaviour -------------------------------------------------------------------------------

    /** AC-2: the pre-existing tags keep their values; controls are single focusable clickable nodes. */
    @Test
    fun restyleAc2TagsAndFocusableNodes() = runComposeUiTest {
        val existing = mapOf(
            PlayerTags.ROOT to "player_root", PlayerTags.LOADING to "player_loading",
            PlayerTags.OVERLAY to "player_overlay", PlayerTags.OVERLAY_TOP to "player_overlay_top",
            PlayerTags.CONTROLS to "player_controls", PlayerTags.PLAY_PAUSE to "player_play_pause",
            PlayerTags.REPLAY to "player_replay", PlayerTags.FORWARD to "player_forward",
            PlayerTags.NEXT to "player_next", PlayerTags.DETAILS to "player_details",
            PlayerTags.SETTINGS to "player_settings", PlayerTags.SUBTITLES to "player_subtitles",
            PlayerTags.TITLE to "player_title", PlayerTags.PIP to "player_pip",
            PlayerTags.FULLSCREEN to "player_fullscreen", PlayerTags.CHANNEL to "player_channel",
            PlayerTags.LIVE to "player_live", PlayerTags.SEEK_BAR to "player_seek_bar",
            PlayerTags.SEEK_FLASH to "player_seek_flash", PlayerTags.TIME to "player_time",
            PlayerTags.CUES to "player_cues", PlayerTags.SKIP to "player_skip", PlayerTags.SKIPPED to "player_skipped",
            PlayerTags.START_OVER to "player_start_over", PlayerTags.RESUMED to "player_resumed",
            PlayerTags.UP_NEXT to "player_up_next", PlayerTags.UP_NEXT_PLAY to "player_up_next_play",
            PlayerTags.ERROR to "player_error", PlayerTags.RETRY to "player_retry", PlayerTags.BACK to "player_back",
            PlayerTags.MENU_PANEL to "player_menu_panel", PlayerTags.MENU_SHEET to "player_menu_sheet",
            PlayerTags.menuEntry(3) to "player_menu_entry_3",
        )
        existing.forEach { (actual, expected) -> assertEquals(expected, actual) }

        screen(DeviceType.Tv, allOptional = true, chapters = listOf(Chapter(0.seconds, "a"), Chapter(5.seconds, "b")))
        val controls = listOf(
            PlayerTags.PLAY_PAUSE, PlayerTags.START_OVER, PlayerTags.REPLAY, PlayerTags.FORWARD, PlayerTags.NEXT,
            PlayerTags.DETAILS, PlayerTags.SETTINGS, PlayerTags.SUBTITLES, PlayerTags.PIP, PlayerTags.FULLSCREEN,
        )
        controls.forEach { tag ->
            assertEquals(1, focusableCount(tag), "$tag focusable nodes")
            assertTrue(SemanticsActions.OnClick in onNodeWithTag(tag).fetchSemanticsNode().config, "$tag OnClick")
        }
        assertEquals(1, focusableCount(PlayerTags.SEEK_BAR))
        assertTrue(
            SemanticsProperties.ProgressBarRangeInfo in onNodeWithTag(PlayerTags.SEEK_BAR).fetchSemanticsNode().config,
        )
        listOf(PlayerTags.TIME, PlayerTags.CHAPTER_TITLE, PlayerTags.KEY_HINTS, PlayerTags.TIME_LINE).forEach { tag ->
            assertEquals(0, focusableCount(tag), "$tag must not be focusable")
        }
    }

    /** AC-3 (TV, Desktop): focus order through every optional control; Down from each focuses the seek bar. */
    @Test
    fun restyleAc3FocusOrderTv() = runComposeUiTest { focusOrder(DeviceType.Tv) }

    @Test
    fun restyleAc3FocusOrderDesktop() = runComposeUiTest { focusOrder(DeviceType.Desktop) }

    private fun ComposeUiTest.focusOrder(device: DeviceType) {
        val s = screen(device, allOptional = true)
        runOnIdle { s.h.viewModel.onUserActivity() }
        waitForIdle()
        onNodeWithTag(PlayerTags.PLAY_PAUSE).assertIsFocused()
        val order = listOfNotNull(
            PlayerTags.PLAY_PAUSE, PlayerTags.START_OVER, PlayerTags.REPLAY, PlayerTags.FORWARD, PlayerTags.NEXT,
            PlayerTags.DETAILS.takeIf { device == DeviceType.Tv }, PlayerTags.SETTINGS, PlayerTags.SUBTITLES,
            PlayerTags.PIP, PlayerTags.FULLSCREEN,
        )
        order.forEachIndexed { index, tag ->
            if (index > 0) press(Key.DirectionRight)
            onNodeWithTag(tag).assertIsFocused()
            press(Key.DirectionDown)
            onNodeWithTag(PlayerTags.SEEK_BAR).assertIsFocused()
            press(Key.DirectionUp)
            onNodeWithTag(tag).assertIsFocused()
        }
        assertTrue(s.h.controller.commands.none { it.startsWith("seek") }, "no seek command")
    }

    /** AC-4 (TV): every menu traps focus, focuses the selected entry and lists menuEntries' rows; MENU_BACK → Main. */
    @Test
    fun restyleAc4MenusTv() = runComposeUiTest {
        val s = screen(DeviceType.Tv)
        val vm = s.h.viewModel
        val menus = listOf(PlayerMenu.Main) + mainMenuItems(vm.state.value.player)
        assertTrue(PlayerMenu.Speed in menus && PlayerMenu.Subtitles in menus)
        menus.forEach { menu ->
            runOnIdle { vm.openMenu(menu) }
            waitForIdle()
            val selected = when (menu) {
                PlayerMenu.Speed -> PlayerViewModel.Speeds.indexOf(1f)
                else -> 0
            }
            onNodeWithTag(PlayerTags.menuEntry(selected)).assertIsFocused()
            if (menu == PlayerMenu.Main) {
                assertEquals(mainMenuItems(vm.state.value.player).size, entryCount())
            }
            if (menu == PlayerMenu.Speed) assertEquals(PlayerViewModel.Speeds.size, entryCount())
            press(Key.DirectionDown, times = 10)
            press(Key.DirectionUp, times = 10)
            press(Key.DirectionLeft)
            press(Key.DirectionRight)
            val focused = onAllNodes(hasFocused()).fetchSemanticsNodes().single().boundsInRoot
            val panel = onNodeWithTag(PlayerTags.MENU_PANEL).fetchSemanticsNode().boundsInRoot
            assertTrue(panel.contains(focused.center), "$menu: focus stays in the panel")
            if (menu != PlayerMenu.Main) {
                onNodeWithTag(PlayerTags.MENU_BACK).performSemanticsAction(SemanticsActions.OnClick)
                waitForIdle()
                assertEquals(PlayerMenu.Main, vm.state.value.menu)
            }
        }
        // Click actions are those of menuEntries: the Speed row for 1.25× selects it.
        runOnIdle { vm.openMenu(PlayerMenu.Speed) }
        waitForIdle()
        onNodeWithTag(PlayerTags.menuEntry(PlayerViewModel.Speeds.indexOf(1.25f)))
            .performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        assertTrue(s.h.controller.commands.contains("setSpeed(1.25)"), s.h.controller.commands.toString())
    }

    private fun ComposeUiTest.entryCount(): Int =
        generateSequence(0) { it + 1 }.takeWhile { exists(PlayerTags.menuEntry(it)) }.count()

    // ---- §4.2 Overlay look --------------------------------------------------------------------------------------

    /** AC-5: one warm gradient — darkest at the edges, video untouched between the panels; no blur anywhere. */
    @Test
    fun restyleAc5Scrim() = runComposeUiTest {
        val s = screen(DeviceType.Tv)
        pause(s, 10.seconds)
        val (pixels, root) = rootPixels()
        val top = bounds(PlayerTags.OVERLAY_TOP)
        val bottom = bounds(PlayerTags.OVERLAY)
        // TV spacing audit (§3.3): the panels sit on the 48/27dp safe area, no extra spacing.m (was 64/43dp).
        assertEquals(48f, (top.left - root.left).value, 0.5f, "top panel start inset")
        assertEquals(27f, (top.top - root.top).value, 0.5f, "top panel top inset")
        assertEquals(27f, (root.bottom - bottom.bottom).value, 0.5f, "bottom panel bottom inset")
        val x = ((root.right - root.left) / 2).value.toInt()
        val topEdge = pixels[x, 0]
        val belowTop = pixels[x, (top.bottom - root.top).value.toInt() + 2]
        val bottomEdge = pixels[x, pixels.height - 1]
        val aboveBottom = pixels[x, (bottom.top - root.top).value.toInt() - 2]
        assertTrue(topEdge.luma() < belowTop.luma(), "top edge darker than below OVERLAY_TOP")
        assertTrue(bottomEdge.luma() < aboveBottom.luma(), "bottom edge darker than above OVERLAY")
        assertColor(Color.White, pixels[x, pixels.height / 2], "window centre is the video")
        assertColor(colors.scrim.compositeOver(Color.White), topEdge, "top edge is colors.scrim over the video")
    }

    /** AC-5: no blur, RenderEffect or dropShadow in :feature:player-ui sources. */
    @Test
    fun restyleAc5NoBlurInSources() {
        val sources = mainSources()
        assertTrue(sources.isNotEmpty())
        sources.forEach { file ->
            val text = file.readText()
            listOf("blur(", "RenderEffect", "dropShadow(").forEach {
                assertFalse(it in text, "${file.name} uses $it")
            }
        }
    }

    private fun mainSources(): List<File> = File("src").listFiles().orEmpty()
        .filter { it.isDirectory && it.name.endsWith("Main") }
        .flatMap { dir -> dir.walkTopDown().filter { it.extension == "kt" }.toList() }

    /** AC-6 (TV, Desktop): large play/pause; tools after the actions; FULLSCREEN flush with the content end. */
    @Test
    fun restyleAc6LayoutTvAndDesktop() {
        listOf(DeviceType.Tv, DeviceType.Desktop).forEach { device ->
            runComposeUiTest {
                screen(device, allOptional = true)
                assertTrue(bounds(PlayerTags.PLAY_PAUSE).height > bounds(PlayerTags.REPLAY).height, "$device")
                val actions = listOfNotNull(
                    PlayerTags.FORWARD,
                    PlayerTags.NEXT,
                    PlayerTags.DETAILS.takeIf { device == DeviceType.Tv },
                )
                val actionsEnd = actions.maxOf { bounds(it).right }
                listOf(PlayerTags.SETTINGS, PlayerTags.SUBTITLES, PlayerTags.PIP, PlayerTags.FULLSCREEN).forEach {
                    assertTrue(bounds(it).left > actionsEnd, "$device: $it after the actions")
                }
                // OVERLAY's tag sits inside its paddings: its bounds are the content area.
                val contentEnd = bounds(PlayerTags.OVERLAY).right
                val end = bounds(PlayerTags.FULLSCREEN).right
                assertTrue(abs((end - contentEnd).value) <= 1f, "$device: flush end $end vs $contentEnd")
            }
        }
    }

    /** AC-6 (Phone 360×640): centred play/pause, replay left, forward right, settings top, all inside the window. */
    @Test
    fun restyleAc6LayoutPhone() = runComposeUiTest {
        screen(DeviceType.Phone, allOptional = true)
        val window = bounds(PlayerTags.ROOT)
        val play = bounds(PlayerTags.PLAY_PAUSE)
        assertTrue(abs(((play.left + play.right) / 2 - (window.left + window.right) / 2).value) <= 1f, "centred")
        assertTrue(bounds(PlayerTags.REPLAY).right <= play.left)
        assertTrue(bounds(PlayerTags.FORWARD).left >= play.right)
        assertTrue(bounds(PlayerTags.SETTINGS).isInside(bounds(PlayerTags.OVERLAY_TOP)), "settings in OVERLAY_TOP")
        // remote-sender AC-S37: the cast button sits in OVERLAY_TOP before Settings.
        assertTrue(bounds(PlayerTags.CAST).isInside(bounds(PlayerTags.OVERLAY_TOP)), "cast in OVERLAY_TOP")
        assertTrue(bounds(PlayerTags.CAST).right <= bounds(PlayerTags.SETTINGS).left, "cast before settings")
        listOf(
            PlayerTags.PLAY_PAUSE, PlayerTags.REPLAY, PlayerTags.FORWARD, PlayerTags.NEXT, PlayerTags.SETTINGS,
            PlayerTags.SUBTITLES, PlayerTags.PIP, PlayerTags.FULLSCREEN, PlayerTags.START_OVER, PlayerTags.SEEK_BAR,
            PlayerTags.CAST,
        ).forEach { assertTrue(bounds(it).isInside(window), "$it inside the window: ${bounds(it)}") }
    }

    /**
     * remote-sender AC-S37: the cast slot is shown on Phone only and hands over the current video, a queue of one
     * without a playlist, and the position read when it is pressed.
     */
    @Test
    fun senderAcS37CastButtonPhoneOnlyWithCurrentContext() {
        runComposeUiTest {
            screen(DeviceType.Phone, allOptional = true)
            onNodeWithTag(PlayerTags.CAST, useUnmergedTree = true).assertExists()
            onNodeWithContentDescription("Cast").performClick()
            waitForIdle()
            val context = casts.single()
            assertEquals(PlayerTestData.videoId, context.videoId)
            assertEquals(null, context.playlistId)
            assertEquals(listOf(PlayerTestData.videoId), context.playlistVideoIds)
            assertEquals(0, context.currentIndex)
            assertEquals(125.seconds, context.position)
        }
        listOf(DeviceType.Tv, DeviceType.Desktop).forEach { device ->
            runComposeUiTest {
                screen(device, allOptional = true)
                onNodeWithTag(PlayerTags.CAST, useUnmergedTree = true).assertDoesNotExist()
            }
        }
    }

    /** AC-7: gold fill + onPrimary icon (Touch); in Remote mode the double ring hugs the fill on every side. */
    @Test
    fun restyleAc7PlayPauseStyle() {
        runComposeUiTest {
            screen(DeviceType.Phone)
            val image = onNodeWithTag(PlayerTags.PLAY_PAUSE).captureToImage().toPixelMap()
            assertColor(colors.primary, image[image.width / 2, image.height / 8 + 2], "gold fill")
            val icon = (0 until image.height).flatMap { y -> (0 until image.width).map { x -> image[x, y] } }
                .count { abs(it.luma() - colors.onPrimary.luma()) < 0.02f }
            assertTrue(icon > 0, "onPrimary icon pixels")
        }
        runComposeUiTest {
            screen(DeviceType.Tv)
            onNodeWithTag(PlayerTags.PLAY_PAUSE).assertIsFocused()
            mainClock.advanceTimeBy(500)
            waitForIdle()
            val (pixels, root) = rootPixels()
            val b = bounds(PlayerTags.PLAY_PAUSE)
            val cx = ((b.left + b.right) / 2 - root.left).value.toInt()
            val cy = ((b.top + b.bottom) / 2 - root.top).value.toInt()
            val radius = ((b.right - b.left) / 2).value.toInt()
            // From inside the gold fill outward on each side: fill, then focusRingInner, then focusRing.
            val sides = listOf("top" to (0 to -1), "bottom" to (0 to 1), "left" to (-1 to 0), "right" to (1 to 0))
            sides.forEach { (side, d) ->
                val line = (radius - 6..radius + 12).map { r -> pixels[cx + d.first * r, cy + d.second * r] }
                val near = { c: Color, target: Color -> c.distanceTo(target) < RingTolerance }
                val fillEnd = line.indexOfLast { near(it, colors.primary) }
                val inner = line.indexOfFirst { near(it, colors.focusRingInner) }
                val ring = line.indexOfFirst { near(it, colors.focusRing) }
                assertTrue(
                    fillEnd >= 0 && inner > fillEnd && ring > inner,
                    "$side: fill $fillEnd inner $inner ring $ring",
                )
                assertTrue(inner - fillEnd <= 2, "$side: focusRingInner directly adjacent to the fill")
            }
        }
    }

    /**
     * library §3.7 / AC-31, player-overlay-restyle §3.3: Start over is a round `TelvyIconButton` (skip-to-start icon)
     * with the localized description and no text, as large as the other icon controls, with the D2 focus ring on TV,
     * and activating it seeks to 0 — on TV, Desktop and Phone.
     */
    @Test
    fun startOverIsALocalizedIconButton() {
        listOf(DeviceType.Tv, DeviceType.Desktop, DeviceType.Phone).forEach { device ->
            runComposeUiTest {
                val s = screen(device, allOptional = true)
                val node = onNodeWithTag(PlayerTags.START_OVER).fetchSemanticsNode()
                assertEquals(
                    listOf("Play from the beginning"),
                    node.config.getOrNull(SemanticsProperties.ContentDescription),
                    "$device description",
                )
                assertNull(node.config.getOrNull(SemanticsProperties.Text), "$device: no text label")
                assertEquals(Role.Button, node.config.getOrNull(SemanticsProperties.Role), "$device role")
                val button = bounds(PlayerTags.START_OVER)
                val replay = bounds(PlayerTags.REPLAY)
                assertEquals(replay.width, button.width, "$device: same width as the replay icon button")
                assertEquals(button.width, button.height, "$device: round")
                if (device == DeviceType.Tv) {
                    val unfocused = ringPixels(button)
                    press(Key.DirectionRight)
                    onNodeWithTag(PlayerTags.START_OVER).assertIsFocused()
                    mainClock.advanceTimeBy(500)
                    waitForIdle()
                    assertTrue(ringPixels(button) > unfocused + 20, "focus ring around the focused icon")
                    press(Key.Enter)
                } else {
                    onNodeWithTag(PlayerTags.START_OVER).performSemanticsAction(SemanticsActions.OnClick)
                    waitForIdle()
                }
                assertEquals("seekTo(0s, User)", s.fake.commands.last(), "$device seek")
                assertFalse(exists(PlayerTags.START_OVER), "$device: hidden after Start over")
            }
        }
        Locale.setDefault(Locale.forLanguageTag("ru"))
        runComposeUiTest {
            screen(DeviceType.Tv, allOptional = true)
            val node = onNodeWithTag(PlayerTags.START_OVER).fetchSemanticsNode()
            assertEquals(listOf("Смотреть с начала"), node.config.getOrNull(SemanticsProperties.ContentDescription))
        }
    }

    /** Pixels of the `focusRing` colour in a band around [b]. */
    private fun ComposeUiTest.ringPixels(b: DpRect): Int {
        val (pixels, root) = rootPixels()
        val left = (b.left - root.left).value.toInt() - 8
        val top = (b.top - root.top).value.toInt() - 8
        val right = (b.right - root.left).value.toInt() + 8
        val bottom = (b.bottom - root.top).value.toInt() + 8
        return (top until bottom).sumOf { y ->
            (left until right).count { x ->
                x in 0 until pixels.width && y in 0 until pixels.height &&
                    pixels[x, y].distanceTo(colors.focusRing) < RingTolerance
            }
        }
    }

    /** AC-8: LIVE is the LiveBadge in the chapter/time line; position-only time; no chapter title; none for VOD. */
    @Test
    fun restyleAc8Live() {
        runComposeUiTest {
            val chapters = listOf(Chapter(0.seconds, "a"), Chapter(5.seconds, "b"))
            val s = screen(DeviceType.Tv, live = true, chapters = chapters)
            val st = s.h.viewModel.state.value
            assertTrue(exists(PlayerTags.LIVE), "live=${st.player.isLive} overlay=${st.overlayVisible} ${st.error}")
            onNodeWithTag(PlayerTags.LIVE, useUnmergedTree = true).assertExists()
            onNodeWithText("LIVE", useUnmergedTree = true).assertExists()
            assertEquals(0, focusableCount(PlayerTags.LIVE))
            assertTrue(bounds(PlayerTags.LIVE).isInside(bounds(PlayerTags.TIME_LINE)))
            val time = onNodeWithTag(PlayerTags.TIME).fetchSemanticsNode().config[SemanticsProperties.Text]
            assertFalse("/" in time.joinToString(), "position only: $time")
            assertFalse(exists(PlayerTags.CHAPTER_TITLE))
        }
        runComposeUiTest {
            screen(DeviceType.Tv)
            assertFalse(exists(PlayerTags.LIVE))
        }
        assertTrue(mainSources().none { "LiveRed" in it.readText() })
    }

    // ---- §4.3 Seek bar ------------------------------------------------------------------------------------------

    private fun ComposeUiTest.trackRows(): Int {
        val image = onNodeWithTag(PlayerTags.SEEK_BAR).captureToImage().toPixelMap()
        val x = image.width * 9 / 10
        val background = image[x, 0].luma()
        return (0 until image.height).count { y -> image[x, y].luma() - background > TrackLumaDelta }
    }

    /** AC-9 (TV): 4 dp → 8 dp after focus, in the draw phase only (bounds unchanged); snapped with reduced motion. */
    @Test
    fun restyleAc9GrowthWithoutReflow() {
        runComposeUiTest {
            val s = screen(DeviceType.Tv, surface = Color.Black)
            pause(s, 10.seconds)
            val before = listOf(PlayerTags.SEEK_BAR, PlayerTags.CONTROLS, PlayerTags.TIME).map { bounds(it) }
            assertEquals(4, trackRows(), "unfocused")
            mainClock.autoAdvance = false
            onRoot().performKeyInput { pressKey(Key.DirectionDown) }
            mainClock.advanceTimeBy(TelvyMotion().fastMillis + FrameMillis)
            onNodeWithTag(PlayerTags.SEEK_BAR).assertIsFocused()
            assertEquals(8, trackRows(), "focused")
            assertEquals(before, listOf(PlayerTags.SEEK_BAR, PlayerTags.CONTROLS, PlayerTags.TIME).map { bounds(it) })
        }
        runComposeUiTest {
            val s = screen(DeviceType.Tv, surface = Color.Black, reducedMotion = true)
            pause(s, 10.seconds)
            mainClock.autoAdvance = false
            onRoot().performKeyInput { pressKey(Key.DirectionDown) }
            mainClock.advanceTimeByFrame()
            assertEquals(8, trackRows(), "reduced motion: first frame")
        }
        runComposeUiTest {
            val s = screen(DeviceType.Phone, surface = Color.Black)
            pause(s, 10.seconds)
            val bar = onNodeWithTag(PlayerTags.SEEK_BAR)
            assertEquals(4, trackRows())
            bar.performTouchInput { down(center) }
            mainClock.advanceTimeBy(TelvyMotion().fastMillis + FrameMillis)
            assertEquals(8, trackRows(), "pressed")
            bar.performTouchInput { up() }
            waitForIdle()
            assertEquals(4, trackRows(), "released")
        }
    }

    /** AC-11 (UI): the current chapter title, literally; absent without chapters. */
    @Test
    fun restyleAc11ChapterTitle() {
        runComposeUiTest {
            val chapters = listOf(Chapter(0.seconds, "One"), Chapter(60.seconds, "<b>x</b>"), Chapter(80.seconds, "3"))
            val s = screen(DeviceType.Desktop, chapters = chapters)
            pause(s, 75.seconds)
            val text = onNodeWithTag(PlayerTags.CHAPTER_TITLE).fetchSemanticsNode().config[SemanticsProperties.Text]
            assertEquals("<b>x</b>", text.joinToString())
        }
        runComposeUiTest {
            val s = screen(DeviceType.Desktop)
            pause(s, 75.seconds)
            assertFalse(exists(PlayerTags.CHAPTER_TITLE))
        }
    }

    // ---- §4.4 Cues ----------------------------------------------------------------------------------------------

    /** AC-12: in every device type and state, the cue never intersects the panels, prompts, hints or menus. */
    @Test
    fun restyleAc12CuesNeverCovered() {
        listOf(DeviceType.Tv, DeviceType.Desktop, DeviceType.Phone).forEach { device ->
            runComposeUiTest { cueStates(device) }
        }
    }

    private fun ComposeUiTest.cueStates(device: DeviceType) {
        val prompt = Segment(12.seconds, 120.seconds, SegmentCategory.Sponsor)
        val s = screen(
            device,
            cues = listOf(SubtitleCue("Line one of a long subtitle cue\nline two\nline three")),
            segments = listOf(prompt),
            segmentAction = SegmentAction.Ask,
            allOptional = true,
        )
        val obstacles = listOf(
            PlayerTags.CONTROLS,
            PlayerTags.SEEK_BAR,
            PlayerTags.TIME_LINE,
            PlayerTags.KEY_HINTS,
            PlayerTags.SKIP,
            PlayerTags.UP_NEXT,
            PlayerTags.MENU_PANEL,
            PlayerTags.MENU_SHEET,
        )

        fun check(state: String) {
            val cue = bounds(PlayerTags.CUES)
            obstacles.filter { exists(it) }.forEach {
                assertFalse(cue.intersects(bounds(it)), "$device/$state: CUES $cue intersects $it ${bounds(it)}")
            }
            val node = onNodeWithTag(PlayerTags.CUES).fetchSemanticsNode().config
            assertEquals(LiveRegionMode.Polite, node[SemanticsProperties.LiveRegion])
        }
        pause(s, 10.seconds)
        if (device == DeviceType.Tv) assertTrue(exists(PlayerTags.KEY_HINTS))
        check("overlay")
        runOnIdle { s.h.viewModel.togglePlayPause() }
        waitForIdle()
        runOnIdle { s.fake.advanceTo(13.seconds) }
        waitForIdle()
        runOnIdle { s.fake.finish() }
        waitForIdle()
        val st = s.h.viewModel.state.value
        assertTrue(
            exists(PlayerTags.SKIP) && exists(PlayerTags.UP_NEXT),
            "$device: Skip and Up next shown: ${st.segmentPrompt} ${st.upNext} ${s.h.viewModel.progress.value} " +
                "${st.player.status}",
        )
        check("prompts")
        runOnIdle { s.h.viewModel.openMenu(PlayerMenu.Subtitles) }
        waitForIdle()
        check("menu")
        runOnIdle { s.h.viewModel.closeMenu() }
        waitForIdle()
        assertTrue(mainSources().none { "CueLiftedPadding" in it.readText() }, "no constant lift")
    }

    // ---- §4.5 Menus ---------------------------------------------------------------------------------------------

    /** AC-13 (TV): ✓ + RadioButton on the selected speed; same text start; Main rows split title/value; sel ≠ focus. */
    @Test
    fun restyleAc13MenuRows() = runComposeUiTest {
        val s = screen(DeviceType.Tv)
        runOnIdle { s.h.viewModel.selectSpeed(1.25f) }
        runOnIdle { s.h.viewModel.openMenu(PlayerMenu.Speed) }
        waitForIdle()
        val selected = PlayerViewModel.Speeds.indexOf(1.25f)
        val starts = mutableSetOf<Float>()
        PlayerViewModel.Speeds.indices.forEach { i ->
            val row = onNodeWithTag(PlayerTags.menuEntry(i)).fetchSemanticsNode()
            assertEquals(i == selected, row.config[SemanticsProperties.Selected], "row $i selected")
            assertEquals(Role.RadioButton, row.config[SemanticsProperties.Role])
            val unmerged = onNodeWithTag(PlayerTags.menuEntry(i), useUnmergedTree = true).fetchSemanticsNode()
            val hasCheck = unmerged.subtree()
                .any { it.config.getOrNull(SemanticsProperties.TestTag) == PlayerTags.MENU_CHECK }
            assertEquals(i == selected, hasCheck, "row $i ✓")
            starts += unmerged.subtree().first { SemanticsProperties.Text in it.config }.positionInRoot.x
        }
        assertEquals(1, starts.size, "same text start x: $starts")

        onNodeWithTag(PlayerTags.menuEntry(selected)).assertIsFocused()
        mainClock.advanceTimeBy(500)
        val focused = onNodeWithTag(PlayerTags.menuEntry(selected)).captureToImage().toPixelMap()
        press(Key.DirectionDown)
        mainClock.advanceTimeBy(500)
        val unfocused = onNodeWithTag(PlayerTags.menuEntry(selected)).captureToImage().toPixelMap()
        assertNotEquals(focused.toList(), unfocused.toList(), "selected ≠ focused")

        runOnIdle { s.h.viewModel.openMenu(PlayerMenu.Main) }
        waitForIdle()
        val speed = mainMenuItems(s.h.viewModel.state.value.player).indexOf(PlayerMenu.Speed)
        val row = onNodeWithTag(PlayerTags.menuEntry(speed))
        assertEquals(Role.Button, row.fetchSemanticsNode().config[SemanticsProperties.Role])
        assertEquals(listOf("Speed: 1.25×"), row.fetchSemanticsNode().config[SemanticsProperties.ContentDescription])
        val texts = onNodeWithTag(PlayerTags.menuEntry(speed), useUnmergedTree = true).fetchSemanticsNode().subtree()
            .mapNotNull { it.config.getOrNull(SemanticsProperties.Text)?.joinToString() }
        assertEquals(listOf("Speed", "1.25×"), texts)
    }

    private fun PixelMap.toList(): List<Color> =
        (0 until height).flatMap { y -> (0 until width).map { x -> this[x, y] } }

    /** AC-14: side panel 360 dp flush with the content end (TV/Desktop); 60 % sheet that scrolls (Phone). */
    @Test
    fun restyleAc14Containers() {
        listOf(DeviceType.Tv to 48.dp, DeviceType.Desktop to 0.dp).forEach { (device, overscan) ->
            runComposeUiTest {
                val s = screen(device)
                runOnIdle { s.h.viewModel.openMenu(PlayerMenu.Main) }
                waitForIdle()
                val panel = bounds(PlayerTags.MENU_PANEL)
                assertTrue(abs((panel.right - panel.left).value - 360f) <= 1f, "$device width ${panel.width}")
                assertTrue(abs((bounds(PlayerTags.ROOT).right - overscan - panel.right).value) <= 1f, "$device end")
            }
        }
        runComposeUiTest {
            val tracks = SubtitleLanguages.map {
                SubtitleTrack("https://www.youtube.com/api/timedtext?lang=$it", it, false)
            }
            val s = screen(DeviceType.Phone, subtitles = tracks)
            runOnIdle { s.h.viewModel.openMenu(PlayerMenu.Subtitles) }
            waitForIdle()
            val sheet = bounds(PlayerTags.MENU_SHEET)
            assertTrue(sheet.height <= 640.dp * 0.6f + 1.dp, "sheet height ${sheet.height}")
            val last = PlayerTags.menuEntry(tracks.size)
            onNodeWithTag(last).performScrollTo().assertIsDisplayed()
            runOnIdle { s.h.viewModel.openMenu(PlayerMenu.Main) }
            runOnIdle { s.h.viewModel.openMenu(PlayerMenu.Subtitles) }
            waitForIdle()
            press(Key.DirectionDown, times = tracks.size + 2)
            onNodeWithTag(last).assertIsFocused()
            onNodeWithTag(PlayerTags.ROOT).performTouchInput { click(center.copy(y = 40f)) }
            mainClock.advanceTimeBy(500)
            waitForIdle()
            assertNull(s.h.viewModel.state.value.menu, "a tap outside the sheet closes the menu")
        }
    }

    // ---- §4.6 SponsorBlock and Up next -------------------------------------------------------------------------

    /** AC-15: Skip pill with icon and action; Skipped toast; segment and played colours on the bar. */
    @Test
    fun restyleAc15SkipSkippedAndColours() {
        runComposeUiTest {
            val segment = Segment(10.seconds, 20.seconds, SegmentCategory.Sponsor)
            val s = screen(DeviceType.Tv, segments = listOf(segment), segmentAction = SegmentAction.Ask)
            runOnIdle { s.fake.advanceTo(12.seconds) }
            waitForIdle()
            onNodeWithText("Skip sponsor").assertExists()
            onNodeWithTag(PlayerTags.SKIP_ICON, useUnmergedTree = true).assertExists()
            onNodeWithTag(PlayerTags.SKIP).performSemanticsAction(SemanticsActions.OnClick)
            waitForIdle()
            assertTrue(s.h.controller.commands.last().startsWith("seekTo(20s"), s.h.controller.commands.last())
        }
        runComposeUiTest {
            val segment = Segment(10.seconds, 20.seconds, SegmentCategory.Sponsor)
            val s = screen(DeviceType.Tv, segments = listOf(segment), segmentAction = SegmentAction.Skip)
            runOnIdle { s.fake.advanceTo(12.seconds) }
            waitForIdle()
            assertTrue(
                exists(PlayerTags.SKIPPED),
                "skipped=${s.h.viewModel.state.value.skipped} ${s.h.controller.commands}",
            )
            val toast = onNodeWithTag(PlayerTags.SKIPPED, useUnmergedTree = true).fetchSemanticsNode()
            val text = toast.subtree().mapNotNull { it.config.getOrNull(SemanticsProperties.Text) }.flatten()
            assertEquals("Skipped: sponsor", text.joinToString())
            assertEquals(LiveRegionMode.Polite, toast.config[SemanticsProperties.LiveRegion])
            assertEquals(0, focusableCount(PlayerTags.SKIPPED))
        }
        runComposeUiTest {
            val segment = Segment(10.seconds, 20.seconds, SegmentCategory.Sponsor)
            val s = screen(DeviceType.Desktop, segments = listOf(segment))
            pause(s, 0.seconds)
            assertColor(colors.segmentMarker, barPixel(0.15f), "segment")
            pause(s, 50.seconds)
            assertColor(colors.primary, barPixel(0.15f), "played above the segment")
        }
    }

    private fun ComposeUiTest.barPixel(fraction: Float): Color {
        val image = onNodeWithTag(PlayerTags.SEEK_BAR).captureToImage().toPixelMap()
        return image[(image.width * fraction).toInt(), image.height / 2]
    }

    /** AC-16: Up next card with label, title, thumbnail and a 60 % countdown bar at 3 s; no bar without countdown. */
    @Test
    fun restyleAc16UpNextCard() = runComposeUiTest {
        val h = runOnIdle { PlayerHarness() }
        val upNext = MutableStateFlow(UpNext(PlayerTestData.next, 3.seconds))
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                TelvyRoot(deviceType = DeviceType.Desktop) {
                    val value by upNext.collectAsState()
                    UpNextCard(value, h.viewModel)
                }
            }
        }
        waitForIdle()
        onNodeWithText("Up next in 3 s").assertExists()
        onNodeWithText(PlayerTestData.next.title).assertExists()
        onNodeWithTag(PlayerTags.UP_NEXT_THUMBNAIL, useUnmergedTree = true).assertExists()
        val bar = onNodeWithTag(PlayerTags.UP_NEXT_COUNTDOWN, useUnmergedTree = true).captureToImage().toPixelMap()
        val filled = (0 until bar.width)
            .count { x -> bar[x, bar.height / 2].distanceTo(colors.primary) < RingTolerance }
        assertTrue(abs(filled.toFloat() / bar.width - 0.6f) <= 0.02f, "filled ${filled.toFloat() / bar.width}")
        upNext.value = UpNext(PlayerTestData.next, null)
        waitForIdle()
        onNodeWithText("Up next").assertExists()
        assertFalse(exists(PlayerTags.UP_NEXT_COUNTDOWN))
        h.clear()
    }

    /** AC-16: Play now and Cancel keep their actions (AC-36). */
    @Test
    fun restyleAc16UpNextActions() = runComposeUiTest {
        val s = screen(DeviceType.Desktop)
        runOnIdle { s.fake.finish() }
        waitForIdle()
        assertTrue(exists(PlayerTags.UP_NEXT))
        onNodeWithText("Cancel").performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        assertNull(s.h.viewModel.state.value.upNext)
        assertFalse(exists(PlayerTags.UP_NEXT))
    }

    // ---- §4.7 Key hints -----------------------------------------------------------------------------------------

    private fun ComposeUiTest.hints(): List<String> =
        onNodeWithTag(PlayerTags.KEY_HINTS, useUnmergedTree = true).fetchSemanticsNode().children
            .map { it.config[SemanticsProperties.ContentDescription].joinToString() }

    /** AC-17: context-sensitive, localized, never focusable, TV only, hidden with a menu. */
    @Test
    fun restyleAc17KeyHints() {
        runComposeUiTest {
            val s = screen(DeviceType.Tv)
            onNodeWithTag(PlayerTags.PLAY_PAUSE).assertIsFocused()
            assertEquals(listOf("OK Select", "◀ ▶ Move", "BACK Hide controls"), hints())
            press(Key.DirectionDown)
            // progressive-seek AC-13 replaced "Seek 10 s".
            assertEquals(listOf("◀ ▶ Seek, hold to speed up", "BACK Hide controls"), hints())
            assertEquals(0, focusableCount(PlayerTags.KEY_HINTS))
            listOf(Key.DirectionDown, Key.DirectionUp, Key.DirectionRight, Key.DirectionLeft).forEach { key ->
                press(key, times = 3)
                runOnIdle { s.h.viewModel.onUserActivity() }
                assertNotEquals(PlayerTags.KEY_HINTS, focusedTag())
            }
            runOnIdle { s.h.viewModel.openMenu(PlayerMenu.Main) }
            waitForIdle()
            assertFalse(exists(PlayerTags.KEY_HINTS))
        }
        listOf(DeviceType.Desktop, DeviceType.Phone).forEach { device ->
            runComposeUiTest {
                screen(device)
                assertFalse(exists(PlayerTags.KEY_HINTS), "$device")
            }
        }
        runComposeUiTest {
            Locale.setDefault(Locale.forLanguageTag("ru"))
            screen(DeviceType.Tv)
            assertEquals(listOf("OK Выбрать", "◀ ▶ Перейти", "НАЗАД Скрыть панель"), hints())
        }
    }

    // ---- §4.8 Cross-cutting -------------------------------------------------------------------------------------

    /** AC-18: no Color.White in main sources; Color.Black only for the player root and ErrorOverlay. */
    @Test
    fun restyleAc18TokenOnlyColours() {
        val sources = mainSources()
        assertTrue(sources.none { "Color.White" in it.readText() })
        val black = sources.flatMap { f -> Regex("""Color\.Black""").findAll(f.readText()).map { f.name }.toList() }
        // Root and ErrorOverlay letterbox, plus the unavailable engine's (empty) video surface, a letterbox too.
        assertEquals(listOf("PlayerEngine.kt", "PlayerOverlay.kt", "PlayerScreen.kt"), black.sorted())
    }

    /** AC-19: paused with the overlay visible on TV, one second applies no state change (nothing recomposes). */
    @Test
    fun restyleAc19NoInfiniteAnimation() = runComposeUiTest {
        val s = screen(DeviceType.Tv)
        pause(s, 10.seconds)
        mainClock.advanceTimeBy(1000)
        waitForIdle()
        var applied = 0
        val handle = Snapshot.registerApplyObserver { changed, _ -> if (changed.isNotEmpty()) applied++ }
        try {
            mainClock.advanceTimeBy(1000)
            waitForIdle()
        } finally {
            handle.dispose()
        }
        assertEquals(0, applied, "state changes while idle")
        assertTrue(exists(PlayerTags.OVERLAY))
    }

    private companion object {
        const val TrackLumaDelta = 0.03f
        const val RingTolerance = 8f
        const val FrameMillis = 16L
        val SubtitleLanguages = listOf(
            "en", "de", "fr", "es", "it", "pt", "nl", "sv", "pl", "cs",
            "tr", "ja", "ko", "zh", "ar", "he", "fi", "da", "no", "uk",
        )
    }
}

private val DpRect.width get() = right - left
private val DpRect.height get() = bottom - top
