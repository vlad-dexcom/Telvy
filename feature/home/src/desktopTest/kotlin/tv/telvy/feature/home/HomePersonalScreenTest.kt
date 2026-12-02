package tv.telvy.feature.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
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
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.getString
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AuthRequiredReason
import tv.telvy.core.designsystem.adaptive.DeviceType
import tv.telvy.core.designsystem.theme.TelvyRoot
import tv.telvy.core.designsystem.theme.darkTelvyColors
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.core.resources.Res
import tv.telvy.core.resources.home_chip_for_you
import tv.telvy.core.resources.home_notice_empty
import tv.telvy.core.resources.home_notice_sign_in_again
import tv.telvy.core.resources.home_notice_unavailable
import tv.telvy.core.resources.home_personal_recommended
import tv.telvy.core.resources.home_topic_gaming
import tv.telvy.core.resources.home_topic_music
import tv.telvy.core.resources.home_topic_news
import tv.telvy.core.resources.home_topic_sports
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.FeedSection
import tv.telvy.data.youtube.api.HomeTopic
import tv.telvy.data.youtube.api.TrendingCategory.Live
import tv.telvy.data.youtube.api.TrendingCategory.Music
import tv.telvy.data.youtube.testing.FakeAuthenticatedYouTube
import java.io.File
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** home-personalized PR-H2: personal HomeScreen (AC-15 progress, AC-22, AC-24, AC-25, AC-27). */
@OptIn(ExperimentalTestApi::class)
@Suppress("TooManyFunctions") // One test per acceptance criterion, plus helpers.
class HomePersonalScreenTest {
    private val previous = Locale.getDefault()
    private val source = TrendingSource().apply {
        first[Live] = page(1..5, "l")
        first[Music] = page(1..5, "m")
    }
    private val auth = TestAuthRepository(accounts = listOf(accountA), active = accountA)
    private val channelEntry = FeedEntry(ContentItem.ChannelItem(fixtureChannel, null, null))
    private val youtube = FakeAuthenticatedYouTube().apply {
        homeFeedResults = mapOf(
            HomeTopic.ForYou to feed(
                FeedSection(
                    "Recommended",
                    listOf(entry(1, "r", progress = 0.5f)) + (2..5).map { entry(it, "r") },
                    null,
                ),
                FeedSection("Top channels", listOf(channelEntry), null),
                FeedSection("Mixes", listOf(FeedEntry(ContentItem.PlaylistItem(fixturePlaylist))), null),
            ),
            HomeTopic.Music to feed(shelf("Music shelf", 1..3, "mu")),
        )
    }
    private val videos = mutableListOf<VideoId>()
    private val channels = mutableListOf<ChannelId>()
    private val playlists = mutableListOf<PlaylistId>()
    private var signIns = 0

    @BeforeTest
    fun english() = Locale.setDefault(Locale.ENGLISH)

    @AfterTest
    fun restore() = Locale.setDefault(previous)

    private fun ComposeUiTest.home(deviceType: DeviceType, width: Int, height: Int, await: String) {
        val viewModel = HomeViewModel(source, auth = { auth }, youtube = { youtube })
        setContent {
            Box(Modifier.requiredSize(width.dp, height.dp)) {
                TelvyRoot(deviceType = deviceType) {
                    HomeScreen(
                        viewModel,
                        onOpenVideo = { videos += it },
                        onOpenChannel = { channels += it },
                        onOpenPlaylist = { playlists += it },
                        onSignIn = { signIns++ },
                    )
                }
            }
        }
        waitUntil(timeoutMillis = 5_000) { exists(await) }
        waitForIdle()
    }

    private fun ComposeUiTest.exists(tag: String) = onAllNodes(hasTestTag(tag)).fetchSemanticsNodes().isNotEmpty()

    private fun ComposeUiTest.press(key: Key) {
        onRoot().performKeyInput { pressKey(key) }
        waitForIdle()
    }

    private fun ComposeUiTest.card(n: Int, prefix: String) = onNodeWithTag(HomeTags.card(video(n, prefix).id))

    private val firstVideoTag = HomeTags.card(video(1, "r").id)

    /**
     * AC-22 (TV): initial focus on the first card of the first personal row; Up reaches the chips; focus alone
     * requests nothing and Enter selects; D-pad between rows/cards; Enter opens video, channel and playlist cards.
     * AC-15: the entry's progress reaches the VideoCard.
     */
    @Test
    fun ac22TvFocusChipsAndCards() = runComposeUiTest {
        home(DeviceType.Tv, 1920, 1080, await = firstVideoTag)
        card(1, "r").assertIsFocused()
        onNode(hasTestTag("video_card_progress") and hasAnyAncestor(hasTestTag(firstVideoTag)), useUnmergedTree = true)
            .assertExists()
        val second = hasTestTag(HomeTags.card(video(2, "r").id))
        onNode(hasTestTag("video_card_progress") and hasAnyAncestor(second), useUnmergedTree = true)
            .assertDoesNotExist()

        press(Key.DirectionRight)
        card(2, "r").assertIsFocused()
        press(Key.Enter)
        assertEquals(listOf(video(2, "r").id), videos)

        press(Key.DirectionDown)
        onNodeWithTag(HomeTags.channelCard(fixtureChannel.id)).assertIsFocused()
        press(Key.Enter)
        assertEquals(listOf(fixtureChannel.id), channels)
        press(Key.DirectionDown)
        onNodeWithTag(HomeTags.playlistCard(fixturePlaylist.id)).assertIsFocused()
        press(Key.Enter)
        assertEquals(listOf(fixturePlaylist.id), playlists)

        press(Key.DirectionUp)
        press(Key.DirectionUp)
        press(Key.DirectionUp)
        onNode(isFocused() and hasAnyAncestor(hasTestTag(HomeTags.CHIPS))).assertExists()
        val calls = youtube.calls
        // Move to the Music chip (ForYou, Music, …): focus alone requests nothing.
        repeat(HomeViewModel.DefaultTopics.size) {
            if (onAllNodes(isFocused() and hasText("Music")).fetchSemanticsNodes().isEmpty()) press(Key.DirectionRight)
        }
        onNode(isFocused() and hasText("Music")).assertExists()
        waitForIdle()
        assertEquals(calls, youtube.calls)
        press(Key.Enter)
        waitUntil(timeoutMillis = 5_000) { exists(HomeTags.card(video(1, "mu").id)) }
        assertEquals("homeFeed(Music)", youtube.calls.last())
        press(Key.DirectionDown)
        card(1, "mu").assertIsFocused()
    }

    /**
     * TV bug (chips overdrawn): rows scrolled up pass under the chip row, never over it. At every scroll offset the
     * chip row's pixels outside the chips are the screen `background` (the list's focus-glow bleed reaches 35dp above
     * its top, into the chips; without the opaque chip backing drawn above the list, rows showed there as a strip).
     */
    @Test
    fun tvRowsScrollUnderTheChips() = runComposeUiTest {
        youtube.homeFeedResults = youtube.homeFeedResults +
            (
                HomeTopic.ForYou to feed(
                    shelf("Shelf 1", 1..5, "s1"),
                    shelf("Shelf 2", 1..5, "s2"),
                    shelf("Shelf 3", 1..5, "s3"),
                    shelf("Shelf 4", 1..5, "s4"),
                    shelf("Shelf 5", 1..5, "s5"),
                    shelf("Shelf 6", 1..5, "s6"),
                )
                )
        home(DeviceType.Tv, 960, 540, await = HomeTags.card(video(1, "s1").id))
        val background = darkTelvyColors().background
        val root = onRoot().getBoundsInRoot()
        val chipsBounds = onNodeWithTag(HomeTags.CHIPS).getBoundsInRoot()
        val chips = generateSequence(0) { it + 1 }.takeWhile { exists(HomeTags.chip(it)) }
            .map { onNodeWithTag(HomeTags.chip(it)).getBoundsInRoot() }.toList()
        assertTrue(chips.isNotEmpty())
        val list = onNodeWithTag(HomeTags.LIST)
        var checked = 0
        repeat(ScrollSteps) {
            list.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, ScrollStepPx) }
            waitForIdle()
            val map = onRoot().captureToImage().toPixelMap()
            val scale = map.width / (root.right - root.left).value
            val top = (chipsBounds.top.value * scale).toInt()
            val bottom = (chipsBounds.bottom.value * scale).toInt()
            val left = (chipsBounds.left.value * scale).toInt()
            val right = (chipsBounds.right.value * scale).toInt().coerceAtMost(map.width)
            for (y in top until bottom) {
                for (x in left until right) {
                    val inChip = chips.any { c ->
                        x >= (c.left.value * scale).toInt() - 1 && x <= (c.right.value * scale).toInt() + 1 &&
                            y >= (c.top.value * scale).toInt() - 1 && y <= (c.bottom.value * scale).toInt() + 1
                    }
                    if (!inChip) {
                        assertEquals(background, map[x, y], "content drawn over the chips at $x,$y (step $it)")
                        checked++
                    }
                }
            }
        }
        assertTrue(checked > 0)
    }

    /** AC-24 (TV): chips only in personal mode, no notice; row titles from YouTube, untitled → "Recommended". */
    @Test
    fun ac24TvPersonalLayout() = runComposeUiTest {
        youtube.homeFeedResults = youtube.homeFeedResults +
            (HomeTopic.ForYou to feed(shelf(null, 1..3, "r"), shelf("Mixes", 1..2, "x")))
        home(DeviceType.Tv, 1920, 1080, await = firstVideoTag)
        onNodeWithTag(HomeTags.CHIPS).assertExists()
        onNodeWithTag(HomeTags.NOTICE).assertDoesNotExist()
        listOf("For you", "Music", "Gaming", "News", "Sports", "Recommended", "Mixes").forEach {
            onNode(hasText(it)).assertExists()
        }
    }

    /**
     * AC-24 (TV, fallback): public rows with the notice and no chips; Up from the first card reaches the notice action
     * (Sign in for SignInAgain); Enter on it calls onSignIn.
     */
    @Test
    fun ac24TvFallbackNoticeIsReachable() = runComposeUiTest {
        youtube.homeFeedResults =
            mapOf(HomeTopic.ForYou to failure(AppError.AuthRequired(AuthRequiredReason.ReauthRequired, "401")))
        home(DeviceType.Tv, 1920, 1080, await = HomeTags.card(video(1, "l").id))
        onNodeWithTag(HomeTags.CHIPS).assertDoesNotExist()
        onNode(hasText("Sign in again to see your recommendations. Showing popular videos.")).assertExists()
        card(1, "l").assertIsFocused()
        press(Key.DirectionUp)
        onNodeWithTag(HomeTags.NOTICE_ACTION).assertIsFocused()
        onNode(hasText("Sign in") and hasAnyAncestor(hasTestTag(HomeTags.NOTICE_ACTION)), useUnmergedTree = true)
            .assertExists()
        press(Key.Enter)
        assertEquals(1, signIns)
    }

    /** AC-24 (Phone compact): chips scroll horizontally; the notice spans the full width with its Retry. */
    @Test
    fun ac24PhoneCompactLayouts() = runComposeUiTest {
        home(DeviceType.Phone, 360, 640, await = firstVideoTag)
        onNodeWithTag(HomeTags.CHIPS).assertExists()
        val chips = onNodeWithTag(HomeTags.CHIPS).fetchSemanticsNode()
        assertTrue(chips.config.contains(SemanticsProperties.HorizontalScrollAxisRange))
    }

    /** AC-24 (Phone compact, fallback): full-width notice with Retry; Retry asks for the personal feed again. */
    @Test
    fun ac24PhoneFallbackNotice() = runComposeUiTest {
        youtube.homeFeedResults = mapOf(HomeTopic.ForYou to failure(AppError.Http(400, "bad request")))
        home(DeviceType.Phone, 360, 640, await = HomeTags.NOTICE)
        val list = onNodeWithTag(HomeTags.LIST).getBoundsInRoot()
        val notice = onNodeWithTag(HomeTags.NOTICE).getBoundsInRoot()
        assertEquals(list.left, notice.left)
        assertEquals(list.right, notice.right)
        onNode(hasText("Retry") and hasAnyAncestor(hasTestTag(HomeTags.NOTICE_ACTION)), useUnmergedTree = true)
            .assertExists()
        youtube.homeFeedResults = mapOf(HomeTopic.ForYou to feed(shelf("Recommended", 1..3, "r")))
        onNodeWithTag(HomeTags.NOTICE_ACTION).performSemanticsAction(SemanticsActions.OnClick)
        waitUntil(timeoutMillis = 5_000) { exists(firstVideoTag) }
        onNodeWithTag(HomeTags.NOTICE).assertDoesNotExist()
    }

    /** AC-24 (Desktop): chips and rows, first card focused. */
    @Test
    fun ac24DesktopLayout() = runComposeUiTest {
        home(DeviceType.Desktop, 1280, 800, await = firstVideoTag)
        onNodeWithTag(HomeTags.CHIPS).assertExists()
        card(1, "r").assertIsFocused()
    }

    /** AC-25: Russian locale shows the Russian chip and notice texts. */
    @Test
    fun ac25RussianChipAndNotice() = runComposeUiTest {
        Locale.setDefault(Locale.forLanguageTag("ru"))
        youtube.homeFeedResults = mapOf(HomeTopic.ForYou to feed())
        home(DeviceType.Desktop, 1280, 800, await = HomeTags.NOTICE)
        onNode(hasText("У YouTube пока нет рекомендаций для этого аккаунта. Показаны популярные видео.")).assertExists()
        onNode(hasText("Повторить")).assertExists()
    }

    /** AC-25: every §3.5 key exists in English and Russian. */
    @Test
    fun ac25StringsExistInBothLanguages() = runBlocking {
        val expected = mapOf(
            Res.string.home_chip_for_you to ("For you" to "Для вас"),
            Res.string.home_topic_music to ("Music" to "Музыка"),
            Res.string.home_topic_gaming to ("Gaming" to "Игры"),
            Res.string.home_topic_news to ("News" to "Новости"),
            Res.string.home_topic_sports to ("Sports" to "Спорт"),
            Res.string.home_personal_recommended to ("Recommended" to "Рекомендации"),
            Res.string.home_notice_sign_in_again to (
                "Sign in again to see your recommendations. Showing popular videos." to
                    "Войдите снова, чтобы видеть свои рекомендации. Показаны популярные видео."
                ),
            Res.string.home_notice_unavailable to (
                "Your recommendations couldn't be loaded. Showing popular videos." to
                    "Не удалось загрузить ваши рекомендации. Показаны популярные видео."
                ),
            Res.string.home_notice_empty to (
                "YouTube has no recommendations for this account yet. Showing popular videos." to
                    "У YouTube пока нет рекомендаций для этого аккаунта. Показаны популярные видео."
                ),
        )
        expected.forEach { (resource, texts) ->
            Locale.setDefault(Locale.ENGLISH)
            assertEquals(texts.first, getString(resource))
            Locale.setDefault(Locale.forLanguageTag("ru"))
            assertEquals(texts.second, getString(resource))
        }
    }

    /** AC-27: :feature:home main code references no database, settings write API or file API. */
    @Test
    fun ac27NoPersistenceInMainCode() {
        val forbidden = listOf("tv.telvy.core.database", "tv.telvy.core.settings", "okio.", "java.io", "FileSystem")
        val sources = File("src/commonMain").walkTopDown().filter { it.extension == "kt" }.toList()
        assertTrue(sources.isNotEmpty())
        sources.forEach { file ->
            val text = file.readText()
            forbidden.forEach { assertTrue(it !in text, "${file.name} references $it") }
        }
    }

    private companion object {
        const val ScrollSteps = 12
        const val ScrollStepPx = 37f
    }
}
