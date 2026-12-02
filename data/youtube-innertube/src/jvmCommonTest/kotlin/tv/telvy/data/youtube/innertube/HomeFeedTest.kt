@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.data.youtube.innertube

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AuthRequiredReason
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.FeedChip
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.FeedSection
import tv.telvy.data.youtube.api.HomeFeed
import tv.telvy.data.youtube.api.HomeTopic
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.WatchProgress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** home-personalized AC-1…AC-8 on the synthetic home fixtures (tools/generate_synthetic_fixtures.py). */
@Suppress("TooManyFunctions")
class HomeFeedTest {
    private val channel3 = ChannelId("UCx1Synthetic0Channel003")
    private val channel4 = ChannelId("UCx1Synthetic0Channel004")

    private val FeedEntry.videoId get() = assertIs<ContentItem.VideoItem>(item).video.id.value.removePrefix("synthVid")

    private fun FeedSection.ids(): List<String> = items.map { it.videoId }

    private val Sent.json: JsonObject get() = Json.parseToJsonElement(body!!).jsonObject

    private fun Sent.field(name: String): String? = json[name]?.jsonPrimitive?.content

    private fun Sent.client(name: String): String =
        json["context"]!!.jsonObject["client"]!!.jsonObject[name]!!.jsonPrimitive.content

    private fun AppError.authReason(): AuthRequiredReason = assertIs<AppError.AuthRequired>(this).reason

    @Test
    fun ac1ApiGainsOnlyHomeFeedMembersAndTypes() {
        val methods = AuthenticatedYouTube::class.java.declaredMethods.map { it.name.substringBefore('-') }
            .filterNot { it.contains('$') }.toSet()
        assertEquals(
            setOf(
                "subscriptionsFeed", "recommendations", "homeFeed", "homeFeedPage", "sectionItems", "history",
                "subscribedChannels", "myPlaylists", "playlistEntries", "saveTargets", "addToPlaylist",
                "removeFromPlaylist", "videoState", "setRating", "subscribe", "unsubscribe", "startWatchSession",
                "removeFromHistory", // continue-watching §3.1
            ),
            methods,
        )
        assertEquals(listOf("ForYou", "Music", "Gaming", "News", "Sports"), HomeTopic.entries.map { it.name })
        val chip = FeedChip("t", PageToken("p"))
        assertEquals("t" to PageToken("p"), chip.component1() to chip.component2())
        val feed = HomeFeed(listOf(chip), emptyList(), null)
        assertEquals(Triple(listOf(chip), emptyList<FeedSection>(), null), Triple(feed.chips, feed.sections, feed.next))
    }

    @Test
    fun ac2EachFeedSendsItsBrowseIdOrContinuationWithTvClientAndYouTubeHl() = envTest {
        signIn("a")
        load("home-2025", 2)
        load("home-topics")
        val youtube = youtube(InnerTubeEnv.Config.copy(languageTag = "ru-US", country = "US"))
        val first = youtube.homeFeed().success()
        youtube.homeFeedPage(assertNotNull(first.next)).success()
        youtube.updateLocale("en-GB", "GB")
        val music = youtube.homeFeed(HomeTopic.Music).success()
        youtube.homeFeedPage(assertNotNull(music.next)).success()
        youtube.homeFeed(HomeTopic.Gaming).success()
        youtube.homeFeed(HomeTopic.News).success()
        youtube.homeFeed(HomeTopic.Sports).success()

        assertEquals(List(innerTube.size) { "browse" }, innerTube.map { it.endpoint })
        assertEquals(
            listOf("default", null, "FEtopics_music", null, "FEtopics_gaming", "FEtopics_news", "FEtopics_sports"),
            innerTube.map { it.field("browseId") },
        )
        assertEquals(
            listOf(null, "4qmFsgSyntheticHomePage2", null, "4qmFsgSyntheticMusicPage2", null, null, null),
            innerTube.map { it.field("continuation") },
        )
        assertEquals(listOf("ru", "ru", "en-GB", "en-GB", "en-GB", "en-GB", "en-GB"), innerTube.map { it.client("hl") })
        innerTube.forEach {
            assertEquals(TvClient.NAME, it.client("clientName"))
            assertEquals(TvClient.VERSION, it.client("clientVersion"))
        }
    }

    @Test
    fun ac3The2025HomeShapeIsParsed() = envTest {
        val a = signIn("a")
        load("home-2025", 1)
        val youtube = youtube()
        val feed = youtube.homeFeed().success()
        assertEquals(emptyList(), feed.chips)
        assertNotNull(feed.next)
        // avatarLockup titles; untitled GRID_XL rows in order; Shorts shelves, the all-Shorts shelf and ads are gone.
        assertEquals(
            listOf("Synthetic recommended row", null, null, "Synthetic top channels", "Synthetic mixes row"),
            feed.sections.map { it.title },
        )
        val recommended = feed.sections[0]
        assertEquals(listOf("011", "012", "013"), recommended.ids())
        assertNotNull(recommended.next)
        // Channel ID only in onLongPressCommand; the name is the first line text.
        recommended.items.forEach {
            val video = assertIs<ContentItem.VideoItem>(it.item).video
            assertEquals(ChannelRef(channel3, "Synthetic Channel Three"), video.channel)
        }
        assertEquals(WatchProgress(0.4f), recommended.items[2].progress)
        assertEquals(listOf("014", "015"), feed.sections[1].ids())
        assertNull(feed.sections[1].next)
        assertEquals(listOf("016"), feed.sections[2].ids())
        val channels = feed.sections[3]
        assertEquals(
            listOf(channel3, channel4),
            channels.items.map { assertIs<ContentItem.ChannelItem>(it.item).channel.id },
        )
        assertNotNull(channels.next)
        assertIs<ContentItem.PlaylistItem>(feed.sections[4].items.single().item)

        val all = feed.sections.flatMap { it.items }
            .mapNotNull { (it.item as? ContentItem.VideoItem)?.video?.id?.value }
        listOf(40, 41, 42, 43, 47, 48, 49).forEach { n -> assertTrue("synthVid%03d".format(n) !in all, "$n returned") }

        // Shelf continuations are sectionItems (Section) tokens.
        listOf(recommended to "4qmFsgSyntheticHomeRecShelf", channels to "4qmFsgSyntheticHomeChannelsShelf")
            .forEach { (section, continuation) ->
                val decoded = PageTokens.decode(assertNotNull(section.next), a, TokenKind.Section)
                assertEquals(continuation, assertIs<PageTokens.Decoded.Ok>(decoded).continuation)
            }
    }

    /** Regression (TV Home stayed public after sign-in): 2026 tiles carry no channel ID and must not be dropped. */
    @Test
    fun the2026HomeTilesWithoutAChannelIdAreKept() = envTest {
        signIn("a")
        load("home-2026")
        val feed = youtube().homeFeed().success()
        assertEquals(listOf("Synthetic panel row", null), feed.sections.map { it.title })
        assertEquals(listOf("021", "022"), feed.sections[0].ids())
        assertEquals(listOf("023"), feed.sections[1].ids())
        feed.sections.flatMap { it.items }.forEach {
            val video = assertIs<ContentItem.VideoItem>(it.item).video
            assertEquals(ChannelRef(null, "Synthetic Channel Five"), video.channel)
        }
        assertEquals(WatchProgress(0.25f), feed.sections[0].items[1].progress)
    }

    /**
     * TV bug (no views or date on the cards): the 2026 tiles' metadata line (badge, localized views, "•", relative
     * date) reaches the video as the server's texts, in Russian and in English.
     */
    @Test
    fun the2026TileMetadataLineIsKeptAsLocalizedText() {
        val expected = mapOf(
            "ru" to listOf(
                listOf("1,2 тыс. просмотров", "3 дня назад"),
                listOf("5 млн просмотров", "1 год назад"),
                listOf("870 просмотров"),
            ),
            "en" to listOf(listOf("1.2K views", "3 days ago"), listOf("5M views", "1 year ago"), listOf("870 views")),
        )
        expected.forEach { (lang, lines) ->
            envTest { metadataLines(lang, lines) }
        }
    }

    private suspend fun InnerTubeEnv.metadataLines(lang: String, lines: List<List<String>>) {
        signIn("a")
        load("home-2026-$lang")
        val videos = youtube().homeFeed().success().sections.single().items
            .map { assertIs<ContentItem.VideoItem>(it.item).video }
        assertEquals(lines, videos.map { it.metadata }, lang)
        videos.forEach { assertEquals(ChannelRef(null, "Synthetic Channel Five"), it.channel) }
    }

    /** A first page whose tiles are all dropped is a parsing failure, never an empty feed (no PersonalEmpty). */
    @Test
    fun aFirstPageWhoseTilesAreAllDroppedIsAParsingFailure() = envTest {
        signIn("a")
        load("home-unknown-tiles")
        assertIs<AppError.Parsing>(youtube().homeFeed().failure())
    }

    @Test
    fun ac4ChipsAreListedAndAChipPageIsLoaded() = envTest {
        signIn("a")
        load("home-chips")
        val youtube = youtube()
        val feed = youtube.homeFeed(HomeTopic.ForYou).success()
        assertEquals(
            listOf("Synthetic chip recommended", "Synthetic chip live", "Synthetic chip next"),
            feed.chips.map { it.title },
        )
        // The chip-only shelf is not a section.
        assertEquals(listOf("Synthetic chips first row"), feed.sections.map { it.title })
        assertEquals(listOf("021"), feed.sections.single().ids())

        val recommended = youtube.homeFeedPage(feed.chips[0].page).success()
        assertEquals("4qmFsgSyntheticChipRecommended", innerTube.last().field("continuation"))
        assertEquals(listOf("Synthetic chip shelf"), recommended.sections.map { it.title })
        assertNotNull(recommended.sections.single().next)
        assertNotNull(recommended.next)
        assertEquals(emptyList(), recommended.chips)

        val live = youtube.homeFeedPage(feed.chips[1].page).success()
        assertEquals("4qmFsgSyntheticChipLive", innerTube.last().field("continuation"))
        val flat = live.sections.single()
        assertNull(flat.title)
        assertEquals(listOf("023", "024"), flat.ids())
        assertNotNull(flat.next)
        assertNull(live.next)
    }

    @Test
    fun ac5SecondaryNavSectionsComeFromTheFirstTab() = envTest {
        signIn("a")
        load("home-nav")
        val feed = youtube().homeFeed().success()
        assertEquals(listOf("Synthetic first tab"), feed.sections.map { it.title })
        assertEquals(listOf("025"), feed.sections.single().ids())
    }

    @Test
    fun ac6VerticalPagingEndsAndLaterAndTopicPagesHaveNoChips() = envTest {
        signIn("a")
        load("home-2025")
        load("home-topics", 2)
        val youtube = youtube()
        val first = youtube.homeFeed().success()
        val second = youtube.homeFeedPage(assertNotNull(first.next)).success()
        assertEquals(emptyList(), second.chips)
        assertEquals(listOf(null, "Synthetic topic row"), second.sections.map { it.title })
        assertEquals(listOf("017", "014"), second.sections[0].ids())
        assertEquals(
            ChannelRef(channel4, "Synthetic Channel Four"),
            assertIs<ContentItem.VideoItem>(second.sections[1].items.single().item).video.channel,
        )
        val last = youtube.homeFeedPage(assertNotNull(second.next)).success()
        assertEquals(listOf("Synthetic last row"), last.sections.map { it.title })
        assertNull(last.next)

        // The music page carries a chip cloud: topics never report chips.
        val music = youtube.homeFeed(HomeTopic.Music).success()
        assertEquals(emptyList(), music.chips)
        assertEquals(listOf("Synthetic music row"), music.sections.map { it.title })
        val musicMore = youtube.homeFeedPage(assertNotNull(music.next)).success()
        assertEquals(emptyList(), musicMore.chips)
        assertNull(musicMore.next)
    }

    @Test
    fun ac7TokensAreBoundToAccountAndMethodAndRecommendationsMatchHomeFeed() = envTest {
        val a = signIn("a")
        load("home-chips", 1)
        load("home-2025", 1)
        load("home-2025", 1)
        val youtube = youtube()
        val chips = youtube.homeFeed().success()
        val home = youtube.homeFeed().success()
        val recommendations = youtube.recommendations().success()
        assertEquals(home.sections, recommendations.items)
        val decoded = PageTokens.decode(assertNotNull(recommendations.next), a, TokenKind.Recommendations)
        assertEquals("4qmFsgSyntheticHomePage2", assertIs<PageTokens.Decoded.Ok>(decoded).continuation)
        val sentBefore = sent.size

        val history = assertNotNull(PageTokens.encode(a, TokenKind.History, "4qmFsgSyntheticHistory"))
        assertIs<AppError.Parsing>(youtube.homeFeedPage(history).failure())
        assertIs<AppError.Parsing>(youtube.homeFeedPage(PageToken("garbage")).failure())
        // recommendations(page) only continues its own (Recommendations) tokens.
        listOf(chips.chips.first().page, assertNotNull(home.next)).forEach {
            assertIs<AppError.Parsing>(youtube.recommendations(it).failure())
        }

        signIn("b")
        listOf(chips.chips.first().page, assertNotNull(home.next), assertNotNull(recommendations.next)).forEach {
            assertEquals(AuthRequiredReason.NotSignedIn, youtube.homeFeedPage(it).failure().authReason())
        }
        assertEquals(sentBefore, sent.size, "no request for a rejected token")
    }

    @Test
    fun ac8EveryHomeRequestCarriesTheActiveAccountsToken() = envTest {
        signIn("a")
        load("home-2025", 2)
        val youtube = youtube()
        youtube.homeFeedPage(assertNotNull(youtube.homeFeed().success().next)).success()
        assertEquals(2, sent.size)
        sent.forEach {
            assertTrue(it.url.toString().startsWith("https://www.youtube.com/youtubei/v1/browse"))
            assertEquals("Bearer ${token("a")}", it.authorization)
        }
    }

    @Test
    fun ac8GuestHomeCallsSendNothing() = envTest {
        val youtube = youtube()
        listOf(
            youtube.homeFeed().failure(),
            youtube.homeFeed(HomeTopic.Sports).failure(),
            youtube.homeFeedPage(PageToken("v1.anything")).failure(),
        ).forEach { assertEquals(AuthRequiredReason.NotSignedIn, it.authReason()) }
        assertEquals(emptyList(), sent.map { it.url.toString() })
    }

    @Test
    fun ac8UnauthorizedTwiceIsReauthAndBadRequestIsHttp400() = envTest {
        signIn("a")
        val youtube = youtube()
        script = { if (it.isInnerTube) Reply.Status(401) else null }
        assertEquals(AuthRequiredReason.ReauthRequired, youtube.homeFeed().failure().authReason())
        assertEquals(2, innerTube.size)
        assertEquals(1, oauthRequests.count { "refresh_token" in it.body.orEmpty() })
        script = { if (it.isInnerTube) Reply.Status(400) else null }
        assertEquals(400, assertIs<AppError.Http>(youtube.homeFeed(HomeTopic.News).failure()).status)
    }

    @Test
    fun ac8ResponseAfterAnAccountSwitchIsDiscarded() = envTest {
        val a = signIn("a")
        val b = signIn("b")
        repository.switchTo(a).success()
        val youtube = youtube()
        val gate = CompletableDeferred<Unit>()
        val body = fixture("home-2025", 0).body
        script = { if (it.isInnerTube) Reply.Gated(gate, Reply.Json(200, body)) else null }
        val asA = scope.async { youtube.homeFeed() }
        scope.runCurrent()
        assertEquals(1, innerTube.size)
        repository.switchTo(b).success()
        gate.complete(Unit)
        assertEquals(AuthRequiredReason.NotSignedIn, asA.await().failure().authReason())
    }
}
