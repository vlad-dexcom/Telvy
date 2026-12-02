package tv.telvy.core.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.designsystem.theme.telvyTypography
import tv.telvy.core.model.Channel
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Playlist
import tv.telvy.core.model.PlaylistId
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** cards-and-rows-restyle AC-1…AC-10 and AC-14: cards, badges and card-sized skeletons. */
@OptIn(ExperimentalTestApi::class)
@Suppress("TooManyFunctions", "LargeClass") // One test per acceptance criterion, plus helpers.
class CardsRestyleTest {
    private val previous = Locale.getDefault()

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restore() = Locale.setDefault(previous)

    private val channel = Channel(ChannelId("UC" + "c".repeat(22)), "Blender", emptyList(), subscriberCount = 12_345)
    private val playlist = Playlist(PlaylistId("PL" + "p".repeat(16)), "Mix", ChannelRef(channel.id, "Blender"), 12)

    // --- AC-1 / AC-2: semantics byte-for-byte v1 ---

    /** cards-and-rows-restyle AC-1 (en): VideoCard's content description is v1's for VOD, live, progress, branded. */
    @Test
    fun ac1VideoCardDescriptionIsV1English() = runComposeUiTest {
        var video by mutableStateOf(restyleVideo())
        var progress by mutableStateOf<Float?>(null)
        var branding by mutableStateOf<VideoBranding?>(null)
        screen(DeviceType.Desktop) {
            CompositionLocalProvider(LocalVideoBranding provides VideoBrandingProvider { branding }) {
                VideoCard(video, onClick = {}, progress = progress, modifier = Modifier.width(240.dp).testTag("card"))
            }
        }
        val meta = "3 days ago"
        fun expect(description: String) {
            waitForIdle()
            onNodeWithTag("card")
                .assert(hasContentDescription(description))
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        }
        expect("Big Buck Bunny by Blender, 4:05, $meta")
        video = restyleVideo(live = true)
        expect("Big Buck Bunny by Blender, LIVE, $meta")
        video = restyleVideo()
        progress = 0.4f
        expect("Big Buck Bunny by Blender, 4:05, $meta, Watched 40%")
        progress = null
        branding = VideoBranding(title = "Branded title", thumbnail = null)
        video = restyleVideo(n = 1)
        expect("Branded title by Blender, 4:05, $meta")
        onNodeWithTag("card").assert(hasText("Branded title"))
    }

    /** cards-and-rows-restyle AC-1 (ru): the same v1 formula with the ru resources (live, progress). */
    @Test
    fun ac1VideoCardDescriptionIsV1Russian() = runComposeUiTest {
        Locale.setDefault(Locale.forLanguageTag("ru"))
        var live by mutableStateOf(false)
        screen(DeviceType.Tv) {
            VideoCard(restyleVideo(live = live), onClick = {}, progress = 0.4f, modifier = Modifier.testTag("card"))
        }
        val meta = onNode(hasText("назад", substring = true), useUnmergedTree = true)
            .fetchSemanticsNode().config[SemanticsProperties.Text].single().text
        onNodeWithTag(
            "card"
        ).assert(hasContentDescription("Big Buck Bunny, канал Blender, 4:05, $meta, Просмотрено 40%"))
        live = true
        waitForIdle()
        onNodeWithTag("card")
            .assert(hasContentDescription("Big Buck Bunny, канал Blender, В ЭФИРЕ, $meta, Просмотрено 40%"))
            .assert(hasText("В ЭФИРЕ"))
    }

    /** cards-and-rows-restyle AC-2: ChannelCard / PlaylistCard keep v1's Role, click action and description. */
    @Test
    fun ac2ChannelAndPlaylistCardSemanticsAreV1() = runComposeUiTest {
        var subscribers by mutableStateOf<Long?>(12_345)
        var subtitle by mutableStateOf<String?>(null)
        var count by mutableStateOf<Int?>(12)
        var clicks = 0
        screen(DeviceType.Desktop) {
            Column {
                ChannelCard(
                    channel.copy(subscriberCount = subscribers),
                    onClick = { clicks++ },
                    subtitle = subtitle,
                    modifier = Modifier.width(240.dp).testTag("channel"),
                )
                PlaylistCard(playlist.copy(videoCount = count), onClick = { clicks++ }, Modifier.testTag("playlist"))
            }
        }
        val button = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        val clickable = SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick)
        fun check(channelDescription: String, playlistDescription: String) {
            waitForIdle()
            onNodeWithTag("channel").assert(hasContentDescription(channelDescription)).assert(button).assert(clickable)
            onNodeWithTag("playlist").assert(hasContentDescription(playlistDescription)).assert(button)
                .assert(clickable)
        }
        check("Channel Blender, 12K subscribers", "Playlist Mix, 12 videos")
        subscribers = null
        subtitle = "Official"
        count = null
        check("Channel Blender, Official", "Playlist Mix")
        subscribers = 12_345
        check("Channel Blender, 12K subscribers, Official", "Playlist Mix")
        onNodeWithTag("channel").performSemanticsActionClick()
        onNodeWithTag("playlist").performSemanticsActionClick()
        assertEquals(2, clicks)
    }

    // --- AC-4 / AC-5: pixels and colours ---

    /**
     * cards-and-rows-restyle AC-4: card fill `surface`; DurationBadge `scrim` fill with `onScrim` text; LIVE badge
     * `live` fill and no duration; a 3dp progress bar `primary` over 40 % and `outlineStrong` track over the rest;
     * without progress the badge sits `spacing.xs` above the thumbnail bottom, with it 3dp higher.
     */
    @Test
    fun ac4VideoCardPixels() = runComposeUiTest {
        var live by mutableStateOf(false)
        var progress by mutableStateOf<Float?>(null)
        screen(DeviceType.Desktop) {
            Box(Modifier.padding(24.dp)) {
                VideoCard(restyleVideo(live = live), {}, Modifier.width(240.dp).testTag("card"), progress = progress)
            }
        }
        val card = onNodeWithTag("card").bounds()
        val thumbBottom = card.top + 240.dp * 9f / 16f
        val thumb = Colors.surfaceVariant // TelvyImage placeholder: no thumbnails in the fixture
        var px = Pixels(this)
        assertTrue(px[card.left + 4.dp, card.bottom - 4.dp].near(Colors.surface), "card fill")

        val duration = textNode("4:05").bounds()
        assertTrue(px[duration.left - 4.dp, duration.centerY()].near(over(Colors.scrim, thumb)), "duration fill")
        assertTrue(px.all(duration).any { it.near(Colors.onScrim) }, "duration text")
        assertEquals((thumbBottom - 4.dp).value, (duration.bottom + 2.dp).value, 0.6f, "badge inset spacing.xs")

        progress = 0.4f
        waitForIdle()
        px = Pixels(this)
        val bar = onNodeWithTag(VideoCardTags.PROGRESS, useUnmergedTree = true).bounds()
        assertEquals(3f, (bar.bottom - bar.top).value, 0.01f, "bar height")
        assertEquals(thumbBottom.value, bar.bottom.value, 0.6f, "bar at the thumbnail bottom")
        val barY = bar.centerY()
        assertTrue(px[bar.left + (bar.right - bar.left) * 0.2f, barY].near(Colors.primary), "watched part")
        assertTrue(px[bar.left + (bar.right - bar.left) * 0.38f, barY].near(Colors.primary), "watched part end")
        val track = over(Colors.outlineStrong, thumb)
        assertTrue(px[bar.left + (bar.right - bar.left) * 0.42f, barY].near(track), "track starts at 40 %")
        assertTrue(px[bar.left + (bar.right - bar.left) * 0.9f, barY].near(track), "track")
        val lifted = textNode("4:05").bounds()
        assertEquals((thumbBottom - 4.dp - 3.dp).value, (lifted.bottom + 2.dp).value, 0.6f, "badge lifted by bar")

        progress = 0f
        live = true
        waitForIdle()
        px = Pixels(this)
        onNodeWithTag(VideoCardTags.PROGRESS, useUnmergedTree = true).assertDoesNotExist()
        textNode("4:05").assertDoesNotExist()
        val liveText = textNode("LIVE").bounds()
        assertTrue(px[liveText.right + 4.dp, liveText.centerY()].near(Colors.live), "live fill")
        assertEquals((thumbBottom - 4.dp).value, (liveText.bottom + 2.dp).value, 0.6f, "LIVE bottom-end")
        assertTrue(liveText.right > card.right - 24.dp, "LIVE at the end")
    }

    /** cards-and-rows-restyle AC-5: metadata colours and title style (text-layout style probe). */
    @Test
    fun ac5MetadataColoursAndTitleStyle() = runComposeUiTest {
        screen(DeviceType.Phone) {
            Column {
                VideoCard(restyleVideo(), onClick = {}, modifier = Modifier.width(240.dp))
                ChannelCard(channel, onClick = {}, subtitle = "Official", modifier = Modifier.width(240.dp))
            }
        }
        val typography = telvyTypography(DeviceType.Phone)
        val title = textNode("Big Buck Bunny").textLayout().layoutInput.style
        assertEquals(Colors.onSurface, title.color)
        assertEquals(typography.titleMedium.fontSize, title.fontSize)
        assertEquals(FontWeight.SemiBold, title.fontWeight)
        assertEquals(Colors.onSurfaceVariant, onAllText("Blender")[0].color, "channel line")
        assertEquals(Colors.onSurfaceMuted, textNode("3 days ago").textLayout().layoutInput.style.color)
        assertEquals(
            typography.labelMedium.fontSize,
            textNode("3 days ago").textLayout().layoutInput.style.fontSize
        )
        assertEquals(Colors.onSurfaceMuted, textNode("12K subscribers").textLayout().layoutInput.style.color)
        assertEquals(Colors.onSurfaceMuted, textNode("Official").textLayout().layoutInput.style.color)
        assertEquals(Colors.onSurface, onAllText("Blender")[1].color, "channel card name")
    }

    /**
     * User decision 2026-12-02 (cards-and-rows-restyle §3.2): the card's metadata line is only the date. A video with
     * the server's localized date (2026 TV tiles) shows it as is; a video with a count and an instant shows only the
     * relative date; neither shows the views.
     */
    @Test
    fun cardMetadataLineIsOnlyTheDate() = runComposeUiTest {
        Locale.setDefault(Locale.forLanguageTag("ru"))
        val server = restyleVideo().copy(publishedText = "5 часов назад")
        screen(DeviceType.Tv) {
            Row {
                VideoCard(server, onClick = {}, modifier = Modifier.width(240.dp).testTag("server"))
                VideoCard(restyleVideo(n = 1), onClick = {}, modifier = Modifier.width(240.dp).testTag("numeric"))
            }
        }
        assertEquals(Colors.onSurfaceMuted, textNode("5 часов назад").textLayout().layoutInput.style.color)
        onNodeWithTag("server").assert(hasContentDescription("Big Buck Bunny, канал Blender, 4:05, 5 часов назад"))
        onNode(hasText("просмотр", substring = true), useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("numeric").assert(hasContentDescription("назад", substring = true))
            .assert(hasContentDescription("просмотр", substring = true).not())
    }

    /**
     * TV bug (loose card titles): on TV a 2-line title's baselines are about 1.25 × the font size apart (≤ 1.3 with
     * rounding; 1.5 before), and after a 1-line title the channel line follows the title's line directly; both cards
     * keep the same height.
     */
    @Test
    fun tvTitleLinesAreTightAndShortTitlesKeepTheLinesClose() = runComposeUiTest {
        val long = "A long title that wraps over two lines in a narrow card for sure"
        screen(DeviceType.Tv) {
            Row {
                VideoCard(restyleVideo(title = long), {}, Modifier.width(240.dp).testTag("long"))
                VideoCard(restyleVideo(n = 1, title = "Short"), {}, Modifier.width(240.dp).testTag("short"))
            }
        }
        val title = textNode(long).textLayout()
        assertEquals(2, title.lineCount)
        val fontPx = title.layoutInput.style.fontSize.value * title.layoutInput.density.fontScale *
            title.layoutInput.density.density
        val pitch = title.getLineBaseline(1) - title.getLineBaseline(0)
        assertTrue(pitch <= fontPx * 1.3f, "title line pitch $pitch for font $fontPx")
        val short = onNode(hasText("Short"), useUnmergedTree = true).getBoundsInRoot()
        val shortLayout = textNode("Short").textLayout()
        val channel = onAllNodes(hasText("Blender") and hasAnyAncestor(hasTestTag("short")), useUnmergedTree = true)
            .onFirst().getBoundsInRoot()
        val firstLineBottom = short.top + (shortLayout.getLineBottom(0) / shortLayout.layoutInput.density.density).dp
        assertEquals(firstLineBottom.value, channel.top.value, 1f, "channel line right under a 1-line title")
        assertEquals(
            onNodeWithTag("long").getBoundsInRoot().height,
            onNodeWithTag("short").getBoundsInRoot().height,
            "equal card heights",
        )
    }

    private fun androidx.compose.ui.test.ComposeUiTest.onAllText(text: String) =
        onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().map { node ->
            val results = mutableListOf<androidx.compose.ui.text.TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(results)
            results.single().layoutInput.style
        }

    // --- AC-6 / AC-14: deterministic size, skeletons of the same size ---

    private val longTitle = List(5) { "A very long title line number $it that wraps" }.joinToString(" ")

    private val shapes: Map<CardKind, List<@Composable (Modifier) -> Unit>> = mapOf(
        CardKind.Video to listOf(
            { m -> VideoCard(restyleVideo(), {}, m) },
            { m -> VideoCard(restyleVideo(title = longTitle), {}, m) },
            { m -> VideoCard(restyleVideo(title = "", channel = "", viewCount = null), {}, m) },
            { m -> VideoCard(restyleVideo(live = true), {}, m) },
            { m -> VideoCard(restyleVideo(duration = 1.hours + 2.minutes + 3.seconds), {}, m, progress = 0.4f) },
        ),
        CardKind.Playlist to listOf(
            { m -> PlaylistCard(playlist, {}, m) },
            { m -> PlaylistCard(playlist.copy(title = longTitle, owner = null, videoCount = null), {}, m) },
        ),
        CardKind.Channel to listOf(
            { m -> ChannelCard(channel, {}, m) },
            { m -> ChannelCard(channel.copy(name = longTitle, subscriberCount = null), {}, m, subtitle = "Sub") },
            { m -> ChannelCard(channel.copy(name = ""), {}, m, subtitle = null) },
        ),
    )

    private class Case(val device: DeviceType, val width: Dp, val content: @Composable (Modifier) -> Unit)

    /** Measures every case in one composition: (device, width, content) → bounds of the tagged card. */
    private fun measure(cases: List<Case>): List<DpRect> {
        val result = mutableListOf<DpRect>()
        runComposeUiTest {
            var case by mutableStateOf(cases.first())
            setContent {
                Box(Modifier.requiredSize(1000.dp, 800.dp)) {
                    TelvyRoot(deviceType = case.device) { case.content(Modifier.width(case.width).testTag("card")) }
                }
            }
            cases.forEach {
                case = it
                waitForIdle()
                result += onNodeWithTag("card").bounds()
            }
        }
        return result
    }

    /** cards-and-rows-restyle AC-6: equal heights for every data shape; TV cards are taller than phone cards. */
    @Test
    fun ac6CardHeightIsDeterministic() {
        val devices = listOf(DeviceType.Phone, DeviceType.Tv)
        val heights = devices.associateWith { device ->
            shapes.mapValues { (_, variants) ->
                measure(variants.map { Case(device, 240.dp, it) }).map { (it.bottom - it.top).value }
            }
        }
        heights.forEach { (device, kinds) ->
            kinds.forEach { (kind, values) ->
                assertTrue(values.all { kotlin.math.abs(it - values[0]) < 0.01f }, "$device $kind heights $values")
            }
        }
        shapes.keys.forEach { kind ->
            assertTrue(
                heights.getValue(DeviceType.Tv).getValue(kind)[0] > heights.getValue(DeviceType.Phone).getValue(kind)[0]
            )
        }
    }

    /** cards-and-rows-restyle AC-14: SkeletonCard bounds equal the real card's for every kind, width and shape. */
    @Test
    fun ac14SkeletonMatchesCardExactly() {
        val cases = mutableListOf<Case>()
        val labels = mutableListOf<String>()
        for (device in listOf(DeviceType.Phone, DeviceType.Tv)) {
            for (width in listOf(160.dp, 240.dp, 320.dp)) {
                for ((kind, variants) in shapes) {
                    cases += Case(device, width) { m -> SkeletonCard(kind, m) }
                    labels += "$device $width $kind skeleton"
                    variants.forEachIndexed { i, v ->
                        cases += Case(device, width, v)
                        labels += "$device $width $kind #$i"
                    }
                }
            }
        }
        val bounds = measure(cases)
        var skeleton = bounds[0]
        bounds.forEachIndexed { i, b ->
            if (labels[i].endsWith("skeleton")) {
                skeleton = b
            } else {
                assertEquals(skeleton.size(), b.size(), labels[i])
            }
        }
    }

    private fun DpRect.size() = Pair(Math.round((right - left).value * 100), Math.round((bottom - top).value * 100))

    // --- AC-3: no extra focusables, Enter clicks once ---

    /** cards-and-rows-restyle AC-3: focusables in a row = items (+ TV "All" tile); Enter/Center click once. */
    @Test
    fun ac3CardsAddNoFocusables() {
        listOf(CardKind.Video, CardKind.Playlist, CardKind.Channel).forEach { kind ->
            listOf(false, true).forEach { withAll ->
                runComposeUiTest {
                    var clicks = 0
                    screen(DeviceType.Tv, width = 1400.dp) {
                        ContentRow(
                            "Row",
                            PagedList(listOf(0, 1), isLoading = false, error = null, endReached = true),
                            key = { it },
                            onLoadMore = {},
                            onRetry = {},
                            onShowAll = if (withAll) ({}) else null,
                            skeleton = kind,
                        ) { i ->
                            val m = Modifier.testTag("item$i")
                            when (kind) {
                                CardKind.Video -> VideoCard(restyleVideo(i), { clicks++ }, m)
                                CardKind.Playlist -> PlaylistCard(playlist, { clicks++ }, m)
                                CardKind.Channel -> ChannelCard(channel, { clicks++ }, m)
                            }
                        }
                    }
                    val focusables = onAllNodes(isFocusable, useUnmergedTree = true).fetchSemanticsNodes().size
                    assertEquals(2 + if (withAll) 1 else 0, focusables, "$kind all=$withAll")
                    onNodeWithTag("item0").requestFocus()
                    press(Key.Enter)
                    press(Key.DirectionCenter)
                    assertEquals(2, clicks, "$kind clicks")
                }
            }
        }
    }

    // --- AC-7…AC-10: badges ---

    /** cards-and-rows-restyle AC-7: LiveBadge text (en, ru), static onLive dot, no animation. */
    @Test
    fun ac7LiveBadge() {
        runComposeUiTest {
            screen(DeviceType.Phone) { Box(Modifier.padding(24.dp)) { LiveBadge(Modifier.testTag("live")) } }
            onNodeWithTag("live").assert(hasAnyDescendant(hasText("LIVE")))
            val text = textNode("LIVE").bounds()
            val badge = onNodeWithTag("live").bounds()
            val px = Pixels(this)
            // The dot: 6dp, between the start padding (spacing.s) and the text.
            assertTrue(px[badge.left + 8.dp + 3.dp, badge.centerY()].near(Colors.onLive), "dot")
            assertTrue(px[badge.left + 4.dp, badge.centerY()].near(Colors.live), "fill")
            assertTrue(text.left > badge.left + 8.dp + 6.dp, "dot before text")
            mainClock.autoAdvance = true
            val first = onNodeWithTag("live").captureToImage()
            mainClock.advanceTimeBy(500)
            waitForIdle()
            assertTrue(first.samePixels(onNodeWithTag("live").captureToImage()), "no animation")
        }
        runComposeUiTest {
            Locale.setDefault(Locale.forLanguageTag("ru"))
            screen(DeviceType.Phone) { LiveBadge(Modifier.testTag("live")) }
            onNodeWithTag("live").assert(hasAnyDescendant(hasText("В ЭФИРЕ")))
        }
    }

    /** cards-and-rows-restyle AC-8: DurationBadge text, zero size for null/negative, tabular numbers. */
    @Test
    fun ac8DurationBadge() = runComposeUiTest {
        screen(DeviceType.Desktop) {
            Column {
                DurationBadge(4.minutes + 5.seconds, Modifier.testTag("short"))
                DurationBadge(1.hours + 2.minutes + 3.seconds, Modifier.testTag("long"))
                Box(Modifier.testTag("null")) { DurationBadge(null) }
                Box(Modifier.testTag("negative")) { DurationBadge((-5).seconds) }
            }
        }
        onNodeWithTag("short").assert(hasAnyDescendant(hasText("4:05")))
        onNodeWithTag("long").assert(hasAnyDescendant(hasText("1:02:03")))
        assertEquals("tnum", textNode("4:05").textLayout().layoutInput.style.fontFeatureSettings)
        listOf("null", "negative").forEach {
            val b = onNodeWithTag(it).bounds()
            assertEquals(0f, (b.right - b.left).value, it)
            assertEquals(0f, (b.bottom - b.top).value, it)
            onNodeWithTag(it).assert(!hasAnyDescendant(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)))
        }
    }

    /** cards-and-rows-restyle AC-9: QualityBadge colours, small corner radius, not focusable. */
    @Test
    fun ac9QualityBadge() = runComposeUiTest {
        screen(DeviceType.Desktop) {
            Column(Modifier.padding(24.dp)) {
                QualityBadge("4K", Modifier.testTag("standard"))
                QualityBadge("HDR", Modifier.padding(top = 24.dp).testTag("a11y"), QualityBadgeStyle.Accessibility)
            }
        }
        val px = Pixels(this)
        val standard = onNodeWithTag("standard").bounds()
        assertTrue(px.all(textNode("4K").bounds()).any { it.near(Colors.primary) }, "standard text primary")
        assertTrue(px.all(textNode("HDR").bounds()).any { it.near(Colors.onSurfaceVariant) }, "a11y text")
        assertTrue(px.all(textNode("HDR").bounds()).none { it.near(Colors.primary) }, "a11y not primary")
        assertTrue(px[standard.left + 2.dp, standard.centerY()].near(Colors.surfaceVariant), "fill")
        // The very corner pixel is outside the 4dp radius: background, not fill.
        assertTrue(!px[standard.left, standard.top].near(Colors.surfaceVariant), "rounded corner")
        assertTrue(px[standard.left, standard.top].near(Colors.background), "corner shows the background")
        assertEquals(0, onAllNodes(isFocusable, useUnmergedTree = true).fetchSemanticsNodes().size)
    }

    /** cards-and-rows-restyle AC-10: PlaylistCard count badge (plural, PlaylistPlay icon, scrim); none for null. */
    @Test
    fun ac10PlaylistCountBadge() = runComposeUiTest {
        var count by mutableStateOf<Int?>(12)
        screen(DeviceType.Desktop) {
            Box(Modifier.padding(24.dp)) {
                PlaylistCard(playlist.copy(videoCount = count), {}, Modifier.width(240.dp).testTag("card"))
            }
        }
        val text = textNode("12 videos").bounds()
        val px = Pixels(this)
        // Icon (16dp, onScrim) left of the text after a spacing.xs gap; scrim fill around both.
        val icon = DpRect(text.left - 4.dp - 16.dp, text.top, text.left - 4.dp, text.bottom)
        assertTrue(px.all(icon).any { it.near(Colors.onScrim) }, "PlaylistPlay icon")
        assertTrue(px[icon.left - 4.dp, text.centerY()].near(over(Colors.scrim, Colors.surfaceVariant)), "scrim")
        count = null
        waitForIdle()
        onNode(hasText("videos", substring = true), useUnmergedTree = true).assertDoesNotExist()
    }

    private fun DpRect.centerY(): Dp = (top + bottom) / 2
}

@OptIn(ExperimentalTestApi::class)
private fun androidx.compose.ui.test.SemanticsNodeInteraction.performSemanticsActionClick() {
    fetchSemanticsNode().config[SemanticsActions.OnClick].action!!.invoke()
}
