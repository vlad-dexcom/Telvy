package tv.telvy.data.youtube.newpipe

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.mozilla.javascript.EvaluatorException
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.AccountTerminatedException
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.ContentNotSupportedException
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException
import org.schabi.newpipe.extractor.exceptions.HttpResponseException
import org.schabi.newpipe.extractor.exceptions.PaidContentException
import org.schabi.newpipe.extractor.exceptions.ParsingException
import org.schabi.newpipe.extractor.exceptions.PrivateContentException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
import org.schabi.newpipe.extractor.exceptions.UnsupportedContentInCountryException
import org.schabi.newpipe.extractor.exceptions.UnsupportedTabException
import org.schabi.newpipe.extractor.exceptions.YoutubeMusicPremiumContentException
import tv.telvy.core.common.AppError
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.core.network.CleartextRequestException
import tv.telvy.core.testing.FakeClock
import tv.telvy.core.testing.TestDispatcherProvider
import tv.telvy.data.youtube.api.ChannelTab
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.TrendingCategory
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** AC-20: every row of the §3.4 error table, thrown by the extractor, becomes the expected AppError. */
class ErrorMappingTest : LogCheckingTest() {
    private val leakyUrl = "https://rr1---sn.googlevideo.com/videoplayback?sig=SECRET&pot=POT&ip=1.2.3.4"

    private fun unavailable(reason: UnavailableReason) = { e: AppError ->
        assertEquals(reason, (e as AppError.Unavailable).reason, "$e")
    }

    private val rows: List<Pair<Throwable, (AppError) -> Unit>> = listOf(
        AgeRestrictedContentException("age") to unavailable(UnavailableReason.AgeRestricted),
        GeographicRestrictionException("geo") to unavailable(UnavailableReason.GeoRestricted),
        UnsupportedContentInCountryException("country") to unavailable(UnavailableReason.GeoRestricted),
        PrivateContentException("private") to unavailable(UnavailableReason.Private),
        PaidContentException("paid") to unavailable(UnavailableReason.Paid),
        YoutubeMusicPremiumContentException() to unavailable(UnavailableReason.Paid),
        AccountTerminatedException("terminated") to unavailable(UnavailableReason.AccountTerminated),
        SignInConfirmNotBotException("bot") to unavailable(UnavailableReason.BotCheck),
        ReCaptchaException("captcha", leakyUrl) to unavailable(UnavailableReason.BotCheck),
        ContentNotSupportedException("unsupported") to unavailable(UnavailableReason.Unsupported),
        UnsupportedTabException("albums") to unavailable(UnavailableReason.Unsupported),
        NoPlayableStreamsException() to unavailable(UnavailableReason.Unsupported),
        ContentNotAvailableException("gone $leakyUrl") to unavailable(UnavailableReason.NotFound),
        HttpResponseException(Response(403, "Forbidden", emptyMap(), "", leakyUrl)) to
            { e -> assertEquals(403, (e as AppError.Http).status) },
        CleartextRequestException("http://www.youtube.com/") to { e -> assertTrue(e is AppError.Security) },
        HostNotAllowedException("evil.example") to { e -> assertTrue(e is AppError.Security) },
        ParsingException("wrapped", ScriptTimeoutError(5.seconds)) to { e -> assertTrue(e is AppError.Security) },
        ParsingException("wrapped", EvaluatorException("Access to Java class \"java.lang.System\" is prohibited.")) to
            { e -> assertTrue(e is AppError.Security, "$e") },
        ParsingException("parse") to { e -> assertTrue(e is AppError.Parsing) },
        ExtractionException("extract") to { e -> assertTrue(e is AppError.Parsing) },
        IOException("reset $leakyUrl") to { e -> assertTrue(e is AppError.Network) },
        IllegalStateException("boom") to { e -> assertTrue(e is AppError.Unknown) },
    )

    @Test
    fun ac20EveryErrorTableRowMapsToItsAppError() = runTest {
        rows.forEach { (throwable, check) ->
            val gateway = FakeGateway().apply { onStreamInfo = { throw throwable } }
            val source = sourceWith(
                gateway,
                dispatchers = TestDispatcherProvider(StandardTestDispatcher(testScheduler)),
                clock = FakeClock()
            )
            val error = source.videoDetails(VideoId(NewPipeData.VIDEO_ID)).failure()
            check(error)
            listOf("SECRET", "POT", "1.2.3.4", "?sig").forEach { assertFalse(it in error.message, error.message) }
        }
    }

    @Test
    fun ac20NoPublicMethodThrows() = runTest {
        val gateway = FakeGateway().apply { onAny = { throw IllegalStateException("boom") } }
        val source = sourceWith(
            gateway,
            dispatchers = TestDispatcherProvider(StandardTestDispatcher(testScheduler)),
            clock = FakeClock()
        )
        val id = VideoId(NewPipeData.VIDEO_ID)
        val channel = ChannelId(NewPipeData.CHANNEL_ID)
        val playlist = PlaylistId("PLabcdef")
        listOf(
            source.search("q"),
            source.searchSuggestions("q"),
            source.videoDetails(id),
            source.streams(id),
            source.streams(id, refresh = true),
            source.related(id),
            source.channel(channel),
            source.channelTab(channel, ChannelTab.Videos),
            source.playlist(playlist),
            source.playlistItems(playlist, PageToken("x")),
            source.trending(TrendingCategory.Live),
        ).forEach { it.failure() }
    }
}
