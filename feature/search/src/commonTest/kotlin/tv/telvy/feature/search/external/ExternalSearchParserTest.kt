package tv.telvy.feature.search.external

import tv.telvy.core.model.VideoId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ExternalSearchParserTest {
    private fun search(query: String?, dataUri: String? = null) =
        ExternalSearchParser.parse(ExternalSearchInput(SEARCH, query, dataUri))

    private fun view(dataUri: String?) = ExternalSearchParser.parse(ExternalSearchInput(VIEW, null, dataUri))

    /** AC-15: a search query is normalised; a strict `telvy://video/<id>` opens the video. */
    @Test
    fun ac15AcceptsSearchAndVideoReference() {
        assertEquals(ExternalRequest.Search("cats and dogs"), search("  cats   and dogs "))
        assertNull(search(null))
        assertNull(search(""))
        assertNull(search("   \n\t "))
        val long = search("a".repeat(500)) as ExternalRequest.Search
        assertEquals("a".repeat(200), long.query)
        assertEquals(ExternalRequest.OpenVideo(VideoId(ID)), view("telvy://video/$ID"))
    }

    /** AC-16: every other action and every other URI shape is ignored. */
    @Test
    fun ac16RejectsEverythingElse() {
        for (action in listOf("android.intent.action.MAIN", "android.intent.action.SEND", GMS_SEARCH, null)) {
            assertNull(ExternalSearchParser.parse(ExternalSearchInput(action, "cats", "telvy://video/$ID")), action)
        }
        val uris = listOf(
            "https://www.youtube.com/watch?v=$ID",
            "TELVY://video/$ID",
            "telvy://Video/$ID",
            "telvy://video/abc",
            "telvy://video/${ID}x",
            "telvy://video/",
            "telvy://video/$ID/extra",
            "telvy://video/$ID?autoplay=1",
            "telvy://video/$ID#t=10",
            "telvy://user@video/$ID",
            "telvy://video:8080/$ID",
            "telvy://channel/UC" + "c".repeat(22),
            "telvy:///video/$ID",
            "telvy:video/$ID",
            " telvy://video/$ID",
            null,
        )
        for (uri in uris) assertNull(view(uri), uri)
        // ACTION_SEARCH with only a data URI (no query) is not a video request.
        assertNull(search(null, dataUri = "telvy://video/$ID"))
    }

    /** AC-20: the parsed input and the requests never print the query or the video ID. */
    @Test
    fun ac20ToStringHidesQueryAndId() {
        val text = listOf(
            ExternalSearchInput(SEARCH, "secret cats", "telvy://video/$ID").toString(),
            ExternalRequest.Search("secret cats").toString(),
            ExternalRequest.OpenVideo(VideoId(ID)).toString(),
        ).joinToString()
        assertEquals(false, "secret" in text || ID in text, text)
    }

    private companion object {
        const val ID = "dQw4w9WgXcQ"
        const val SEARCH = "android.intent.action.SEARCH"
        const val VIEW = "android.intent.action.VIEW"
        const val GMS_SEARCH = "com.google.android.gms.actions.SEARCH_ACTION"
    }
}
