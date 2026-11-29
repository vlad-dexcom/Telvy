package tv.telvy.data.youtube.newpipe

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.schabi.newpipe.extractor.Page
import tv.telvy.core.common.AppError
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.testing.FakeClock
import tv.telvy.core.testing.TestDispatcherProvider
import tv.telvy.data.youtube.api.PageToken
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull

class PageTokenCodecTest {
    @Test
    fun ac2PageTokenRoundTripsEveryPageField() {
        val page = Page(
            "https://www.youtube.com/youtubei/v1/browse?prettyPrint=false",
            "visitor-id",
            listOf("Channel name", "https://www.youtube.com/channel/UCxyz", "VERIFIED"),
            mapOf("SOCS" to "CAE="),
            """{"continuation":"4qmFsgKrCBIYVUN","context":{}}""".encodeToByteArray(),
        )
        val decoded = PageTokenCodec.decode(PageTokenCodec.encode(page)!!)
        assertEquals(page.url, decoded.url)
        assertEquals(page.id, decoded.id)
        assertEquals(page.ids, decoded.ids)
        assertEquals(page.cookies, decoded.cookies)
        assertContentEquals(page.body, decoded.body)
        val minimal = PageTokenCodec.decode(PageTokenCodec.encode(Page("https://www.youtube.com/x"))!!)
        assertEquals("https://www.youtube.com/x", minimal.url)
        assertNull(minimal.body)
        assertNull(PageTokenCodec.encode(null))
        assertFalse("continuation" in PageTokenCodec.encode(page).toString())
    }

    @Test
    fun ac2MalformedTokensFailWithParsingAndSendNoRequest() = runTest {
        val gateway = FakeGateway()
        val source =
            sourceWith(
                gateway,
                dispatchers = TestDispatcherProvider(StandardTestDispatcher(testScheduler)),
                clock = FakeClock()
            )
        val valid = PageTokenCodec.encode(Page("https://www.youtube.com/youtubei/v1/browse"))!!.value
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val malformed = listOf(
            "",
            "garbage",
            valid.dropLast(5),
            valid.replaceFirst("p1.", "p2."),
            "p1.!!!notbase64",
            "p1." + encoder.encodeToString("not json".encodeToByteArray()),
            "p1." + encoder.encodeToString("""{"id":"x"}""".encodeToByteArray()),
            "p1." + encoder.encodeToString("""{"url":5}""".encodeToByteArray()),
            "p1." + "A".repeat(300_000),
        )
        malformed.forEach { token ->
            val error = source.playlistItems(PlaylistId("PLabc"), PageToken(token)).failure()
            assertIs<AppError.Parsing>(error, "${token.take(20)}: $error")
        }
        assertEquals(0, gateway.calls.size)
    }
}
