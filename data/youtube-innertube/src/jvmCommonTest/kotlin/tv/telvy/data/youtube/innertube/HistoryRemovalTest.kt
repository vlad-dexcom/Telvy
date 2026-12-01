@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.data.youtube.innertube

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.AuthRequiredReason
import tv.telvy.core.model.VideoId
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.HistoryRemoval
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.WatchProgress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** continue-watching §3.2: the remove-from-history token of `history()` and `removeFromHistory` (AC-1…AC-6). */
@Suppress("TooManyFunctions")
class HistoryRemovalTest {
    private val FeedEntry.video get() = assertIs<ContentItem.VideoItem>(item).video

    private fun Sent.json(): JsonObject = Json.parseToJsonElement(body!!).jsonObject

    private fun InnerTubeEnv.tokenOf(entry: FeedEntry, accountId: String): String? {
        val removal = entry.removal ?: return null
        val decoded = HistoryRemovals.decode(removal, accountId, entry.video.id)
        return assertIs<HistoryRemovals.Decoded.Ok>(decoded).token
    }

    private suspend fun AuthenticatedYouTube.historyEntry(n: Int): FeedEntry =
        history().success().items.first { it.video.id == Synthetic.video(n) }

    private fun failureOf(result: AppResult<*>): AppError = result.failure()

    @Test
    fun ac1HistoryTilesGetARemovalOnlyForOneIdentifiedValidToken() = envTest {
        val a = signIn("a")
        load("history", "history-continuation")
        val youtube = youtube()
        val first = youtube.history().success()
        val tokens = first.items.associate { it.video.id to tokenOf(it, a) }
        assertEquals(
            mapOf(
                1 to null, 2 to null, 3 to null, 4 to null,
                11 to "synthFeedback011Menu", // menu (and the same token in onLongPressCommand), icon DELETE
                12 to "synthFeedback012Press", // onLongPressCommand, icon REMOVE
                13 to "synthFeedback013Real", // the real TV shape: no icon, hides the item
                14 to null, // two distinct identified tokens
                15 to null, // the only feedback item is "Not interested"
                16 to null, // forbidden characters
                17 to null, // no icon and does not hide the item
            ).mapKeys { Synthetic.video(it.key) },
            tokens,
        )
        val second = youtube.history(assertNotNull(first.next)).success().items.single()
        assertEquals("synthFeedback018Real", tokenOf(second, a))

        load("history")
        val entry = youtube.historyEntry(13)
        val removal = assertNotNull(entry.removal)
        assertEquals("HistoryRemoval(***)", removal.toString())
        listOf(removal.toString(), entry.toString()).forEach { text ->
            assertFalse("synthFeedback" in text, text)
            assertFalse(removal.value in text, text)
        }
    }

    @Test
    fun ac1OtherMethodsNeverSetARemoval() = envTest {
        signIn("a")
        load("subscriptions", 1)
        load("playlist-wl")
        load("home-2025", 1)
        listOf("subscriptions", "playlist-wl", "home-2025").forEach { scenario ->
            assertTrue("synthFeedback" in fixture(scenario, 0).body, "$scenario has no history-shaped menu")
        }
        val youtube = youtube()
        val entries = youtube.subscriptionsFeed().success().items +
            youtube.playlistEntries(Synthetic.watchLater).success().items +
            youtube.homeFeed().success().sections.flatMap { it.items }
        assertTrue(entries.size > 5)
        entries.forEach { assertNull(it.removal) }
    }

    @Test
    fun ac2RemovalPostsTheTokenToFeedbackAsTheActiveAccount() = envTest {
        signIn("a")
        load("history", "history-remove")
        val youtube = youtube()
        val entry = youtube.historyEntry(13)
        youtube.removeFromHistory(entry.video.id, assertNotNull(entry.removal)).success()

        val request = innerTube.last()
        assertEquals("POST", request.method)
        assertEquals("feedback", request.endpoint)
        assertEquals("false", request.query["prettyPrint"])
        assertEquals("Bearer ${token("a")}", request.authorization)
        val body = request.json()
        val client = body.getValue("context").jsonObject.getValue("client").jsonObject
        assertEquals(TvClient.NAME, client.getValue("clientName").jsonPrimitive.content)
        assertEquals(TvClient.VERSION, client.getValue("clientVersion").jsonPrimitive.content)
        val tokens = body.getValue("feedbackTokens").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("synthFeedback013Real"), tokens)
        assertEquals("false", body.getValue("isFeedbackTokenUnencrypted").jsonPrimitive.content)
        assertEquals("false", body.getValue("shouldMerge").jsonPrimitive.content)
        assertEquals(setOf("context", "feedbackTokens", "isFeedbackTokenUnencrypted", "shouldMerge"), body.keys)
    }

    @Test
    fun ac2OnlyAProcessedResponseIsSuccess() = envTest {
        signIn("a")
        load("history")
        val youtube = youtube()
        val entry = youtube.historyEntry(13)
        val v = entry.video.id
        val removal = assertNotNull(entry.removal)

        load("history-remove-unprocessed")
        val unprocessed = assertIs<AppError.Unknown>(youtube.removeFromHistory(v, removal).failure())
        assertEquals("feedback: not processed", unprocessed.message)
        load("history-remove-error")
        assertIs<AppError.Parsing>(youtube.removeFromHistory(v, removal).failure())

        val before = innerTube.size
        script = { if (it.isInnerTube) Reply.Status(401) else null }
        val reauth = assertIs<AppError.AuthRequired>(youtube.removeFromHistory(v, removal).failure())
        assertEquals(AuthRequiredReason.ReauthRequired, reauth.reason)
        assertEquals(2, innerTube.size - before, "one refresh retry with a new token, then ReauthRequired")

        script = { if (it.isInnerTube) Reply.Io else null }
        val sentBefore = innerTube.size
        assertIs<AppError.Network>(youtube.removeFromHistory(v, removal).failure())
        assertEquals(1, innerTube.size - sentBefore, "a mutation is never retried")
    }

    @Test
    fun ac3InvalidRemovalsAreRefusedWithoutARequest() = envTest {
        val a = signIn("a")
        load("history")
        val youtube = youtube()
        val entry = youtube.historyEntry(13)
        val v = entry.video.id
        val removal = assertNotNull(entry.removal)
        val before = sent.size

        val pageToken = assertNotNull(PageTokens.encode(a, TokenKind.History, "4qmFsgSyntheticHistoryPage2"))
        listOf(
            HistoryRemoval("garbage"),
            HistoryRemoval(removal.value.dropLast(6)),
            HistoryRemoval("v2." + removal.value.removePrefix("v1.")),
            HistoryRemoval("v1."),
            HistoryRemoval(pageToken.value),
        ).forEach { assertIs<AppError.Parsing>(youtube.removeFromHistory(v, it).failure(), it.value) }
        assertIs<AppError.Parsing>(youtube.removeFromHistory(Synthetic.video(11), removal).failure(), "other video")
        val other = HistoryRemovals.encode("another-account", v, "synthFeedback013Real")
        val error = assertIs<AppError.AuthRequired>(youtube.removeFromHistory(v, other).failure())
        assertEquals(AuthRequiredReason.NotSignedIn, error.reason)
        val forbidden = HistoryRemovals.encode(a, v, "synthFeedback013/../x y")
        assertIs<AppError.Security>(youtube.removeFromHistory(v, forbidden).failure())
        // A removal is not a page token either.
        assertIs<AppError.Parsing>(youtube.history(PageToken(removal.value)).failure())

        repository.signOut(a).success()
        val signedOut = assertIs<AppError.AuthRequired>(youtube.removeFromHistory(v, removal).failure())
        assertEquals(AuthRequiredReason.NotSignedIn, signedOut.reason)
        assertEquals(before, sent.size, "no request for a refused removal")
    }

    @Test
    fun ac4AnAccountSwitchDuringTheCallIsNotSignedIn() = envTest {
        signIn("a")
        load("history")
        val youtube = youtube()
        val entry = youtube.historyEntry(13)
        val gate = CompletableDeferred<Unit>()
        val processed = fixture("history-remove", 0).body
        script = { if (it.endpoint == "feedback") Reply.Gated(gate, Reply.Json(200, processed)) else null }
        val call = scope.async { youtube.removeFromHistory(entry.video.id, assertNotNull(entry.removal)) }
        scope.runCurrent()
        assertEquals("Bearer ${token("a")}", innerTube.last().authorization)
        signIn("b")
        gate.complete(Unit)
        val error = assertIs<AppError.AuthRequired>(call.await().failure())
        assertEquals(AuthRequiredReason.NotSignedIn, error.reason)
    }

    @Test
    fun ac4RemovalsOfOneVideoAreSentInCallOrderNeverInParallel() = envTest {
        signIn("a")
        load("history")
        val youtube = youtube()
        val entry = youtube.historyEntry(13)
        val removal = assertNotNull(entry.removal)
        val gates = listOf(CompletableDeferred<Unit>(), CompletableDeferred())
        val processed = fixture("history-remove", 0).body
        var feedbacks = 0
        script = {
            if (it.endpoint == "feedback") Reply.Gated(gates[feedbacks++], Reply.Json(200, processed)) else null
        }
        val first = scope.async { youtube.removeFromHistory(entry.video.id, removal) }
        val second = scope.async { youtube.removeFromHistory(entry.video.id, removal) }
        scope.runCurrent()
        assertEquals(1, innerTube.count { it.endpoint == "feedback" }, "the second waits for the first")
        gates[0].complete(Unit)
        first.await().success()
        scope.runCurrent()
        assertEquals(2, innerTube.count { it.endpoint == "feedback" })
        gates[1].complete(Unit)
        second.await().success()
    }

    @Test
    fun ac5ASuccessfulRemovalForgetsTheRememberedTileProgressOfThatAccountOnly() = envTest {
        val a = signIn("a")
        load("history")
        val youtube = youtube()
        val ofA = youtube.historyEntry(13)
        val b = signIn("b")
        load("history")
        youtube.history().success()
        val next = fixture("video-state", 2).body
        script = { if (it.endpoint == "next") Reply.Json(200, next) else null }
        val v = Synthetic.video(13)
        assertEquals(WatchProgress(0.3f), youtube.videoState(v).success().progress, "b's tile")

        repository.switchTo(a).success()
        assertEquals(WatchProgress(0.3f), youtube.videoState(v).success().progress, "a's tile")
        load("history-remove")
        youtube.removeFromHistory(v, assertNotNull(ofA.removal)).success()
        assertNull(youtube.videoState(v).success().progress, "a's removed video still resumes")

        repository.switchTo(b).success()
        assertEquals(WatchProgress(0.3f), youtube.videoState(v).success().progress, "b's entry was touched")
    }

    @Test
    fun ac6LogsAndErrorsNeverContainTokensWrappersTitlesOrIds() = envTest {
        val a = signIn("a")
        load("history", "history-continuation", "history-remove", "history-remove-unprocessed", "history-remove-error")
        val youtube = youtube()
        val first = youtube.history().success()
        val entries = first.items + youtube.history(first.next).success().items
        val entry = entries.first { it.video.id == Synthetic.video(13) }
        val v = entry.video.id
        val removal = assertNotNull(entry.removal)
        val errors = mutableListOf<AppError>()
        youtube.removeFromHistory(v, removal).success()
        repeat(2) { errors += failureOf(youtube.removeFromHistory(v, removal)) }
        errors += failureOf(youtube.removeFromHistory(v, HistoryRemoval("garbage")))
        errors += failureOf(youtube.removeFromHistory(VideoId("synthVid011"), removal))
        errors += failureOf(youtube.removeFromHistory(v, HistoryRemovals.encode(a, v, "synthFeedbackBad token")))
        errors += failureOf(youtube.removeFromHistory(v, HistoryRemovals.encode("other", v, "synthFeedbackOther")))
        script = { if (it.isInnerTube) Reply.Status(401) else null }
        errors += failureOf(youtube.removeFromHistory(v, removal))

        assertTrue(logs.entries.any { it.tag == "HTTP" }, "header logging was not active")
        assertTrue(logs.entries.any { "No history removal" in it.message }, "parser logging was not active")
        val logged = logs.entries.joinToString("\n") { it.message + " " + it.throwable?.message.orEmpty() } +
            errors.joinToString("\n") { it.message }
        val wrappers = entries.mapNotNull { it.removal?.value }
        val forbidden = wrappers + wrappers.map { it.removePrefix("v1.").take(24) } + listOf(
            "synthFeedback", "Synthetic history", "synthVid", "UCx1Synthetic", "feedbackTokens", "Remove from",
            "4qmFsgSyntheticHistoryPage2",
        )
        forbidden.forEach { assertFalse(it in logged, "log or error contains $it") }
    }
}
