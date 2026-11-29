package tv.telvy.data.youtube.api

import kotlinx.coroutines.test.runTest
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.model.VideoId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class PoTokenTest {
    private val player = "PLAYERTOKENxxxxxxxxxxxxxxxx"
    private val streaming = "STREAMINGTOKENyyyyyyyyyyyy"
    private val visitor = "CgtWSVNJVE9SREFUQQ%3D%3D"

    @Test
    fun ac3PoTokenAndPoTokenResultToStringRevealNoSecret() {
        val result = PoTokenResult(visitor, PoToken(player), PoToken(streaming), Instant.fromEpochSeconds(1_000))
        val texts = listOf(
            PoToken(player).toString(),
            "$result",
            "token=${result.playerRequestPoToken} pot=${result.streamingDataPoToken}",
            listOf(result).toString(),
        )
        texts.forEach { text ->
            assertFalse(player in text, text)
            assertFalse(streaming in text, text)
            assertFalse(visitor in text, text)
        }
        assertEquals("[REDACTED]", PoToken(player).toString())
        assertTrue("expiresAt=" in result.toString())
        assertEquals(result, result.copy())
    }

    @Test
    fun poTokenParseOrNullAcceptsOnlyBase64Url() {
        assertNotNull(PoToken.parseOrNull("A".repeat(16)))
        assertNotNull(PoToken.parseOrNull("Ab-_".repeat(10) + "=="))
        val invalid = listOf(
            "",
            "A".repeat(15),
            "A".repeat(513),
            "AAAA AAAAAAAAAAAAAA",
            "A+AAAAAAAAAAAAAAAA",
            "A/AAAAAAAAAAAAAAAA",
            "Ä".repeat(20),
        )
        invalid.forEach { assertNull(PoToken.parseOrNull(it), it) }
    }

    @Test
    fun unavailableProviderAlwaysFails() = runTest {
        assertEquals(
            AppResult.Failure(AppError.Unknown("PoToken unavailable")),
            UnavailablePoTokenProvider.poToken(VideoId("dQw4w9WgXcQ")),
        )
        UnavailablePoTokenProvider.invalidate()
    }
}
