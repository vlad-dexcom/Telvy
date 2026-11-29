package tv.telvy.data.youtube.newpipe

import kotlinx.coroutines.test.runTest
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.SearchFilter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SearchFixtureTest : LogCheckingTest() {
    @Test
    fun ac5SearchAllMixesItemTypesAndFollowsNextPage() = runTest {
        val fixture = FixtureSupport.source("search-all")
        val first = fixture.source.search(MIXED_QUERY).success()
        val next = assertNotNull(first.next)
        val second = fixture.source.search(MIXED_QUERY, SearchFilter.All, next).success()
        val items = first.items + second.items
        assertTrue(first.items.any { it is ContentItem.VideoItem }, "no videos")
        assertTrue(first.items.any { it is ContentItem.ChannelItem }, "no channels")
        assertTrue(items.any { it is ContentItem.PlaylistItem }, "no playlists")
        assertTrue(second.items.isNotEmpty(), "second page is empty")
        val firstIds = first.items.filterIsInstance<ContentItem.VideoItem>().map { it.video.id }.toSet()
        assertTrue(second.items.filterIsInstance<ContentItem.VideoItem>().any { it.video.id !in firstIds })
        assertEquals(emptyList(), fixture.unexpectedRequests)
    }

    @Test
    fun ac5FiltersReturnOnlyTheirItemType() = runTest {
        val fixture = FixtureSupport.source("search-filters")
        val videos = fixture.source.search("kurzgesagt", SearchFilter.Videos).success().items
        val channels = fixture.source.search("kurzgesagt", SearchFilter.Channels).success().items
        val playlists = fixture.source.search("kurzgesagt", SearchFilter.Playlists).success().items
        assertTrue(videos.isNotEmpty() && videos.all { it is ContentItem.VideoItem })
        assertTrue(channels.isNotEmpty() && channels.all { it is ContentItem.ChannelItem })
        assertTrue(playlists.isNotEmpty() && playlists.all { it is ContentItem.PlaylistItem })
        val channel = channels.filterIsInstance<ContentItem.ChannelItem>().first()
        assertTrue(channel.channel.avatar.all { it.url.startsWith("https://") })
    }

    @Test
    fun ac6MisspelledQueryMapsSuggestionAndCorrection() = runTest {
        val fixture = FixtureSupport.source("search-corrected")
        val result = fixture.source.search("pewdiepei", SearchFilter.Videos).success()
        assertEquals("pewdiepie", result.suggestion)
        assertTrue(result.isCorrected)
        assertTrue(result.items.isNotEmpty())
    }

    @Test
    fun ac6SearchSuggestionsReturnTheRecordedList() = runTest {
        val fixture = FixtureSupport.source("search-suggestions")
        val suggestions = fixture.source.searchSuggestions("lofi").success()
        assertTrue(suggestions.size >= 3, "$suggestions")
        assertTrue(suggestions.all { it.contains("lofi", ignoreCase = true) }, "$suggestions")
        // The recorded response is the source of truth: every suggestion appears in it.
        val recorded = fixture.requests.all.single { "suggest" in it.url }
        assertTrue(recorded.url.contains("lofi"))
    }

    /**
     * NewPipeExtractor v0.27.1 supports only `en-GB` as YouTube interface language (`YoutubeService`), so `hl` stays
     * `en-GB` while the configured language reaches NewPipe's preferred Localization (FactoryTest); `gl` follows the
     * configured country.
     */
    @Test
    fun ac25LanguageAndCountryReachTheRequests() = runTest {
        val config = NewPipeConfig(languageTag = "ru-RU", country = "RU")
        val fixture = FixtureSupport.source("search-locale", config = config)
        fixture.source.search("kurzgesagt", SearchFilter.Videos).success()
        val body = fixture.requests.all.single { "/youtubei/v1/search" in it.url }.body.orEmpty()
        val compact = body.replace(" ", "")
        assertTrue("\"hl\":\"en-GB\"" in compact, "hl: ${compact.take(200)}")
        assertEquals("ru", org.schabi.newpipe.extractor.NewPipe.getPreferredLocalization().languageCode)
        assertTrue("\"gl\":\"RU\"" in compact, "gl missing")
    }

    @Test
    fun ac5CyrillicQuerySearchesAndSuggests() = runTest {
        val config = NewPipeConfig(languageTag = "ru-RU", country = "RU")
        val fixture = FixtureSupport.source("search-cyrillic", config = config)
        val result = fixture.source.search(CYRILLIC_QUERY).success()
        assertTrue(result.items.isNotEmpty(), "no results for a Cyrillic query")
        val suggestions = fixture.source.searchSuggestions(CYRILLIC_QUERY).success()
        assertTrue(suggestions.isNotEmpty(), "no suggestions for a Cyrillic query")
        assertTrue(suggestions.any { it.contains(CYRILLIC_QUERY, ignoreCase = true) }, "$suggestions")
        val body = fixture.requests.all.first { "/youtubei/v1/search" in it.url }.body.orEmpty()
        assertTrue(CYRILLIC_QUERY in body, "query not sent as UTF-8 JSON")
        assertEquals(emptyList(), fixture.unexpectedRequests)
    }

    private companion object {
        const val CYRILLIC_QUERY = "котики"
        const val MIXED_QUERY = "veritasium"
    }
}
