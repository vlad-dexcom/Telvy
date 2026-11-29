@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.feature.video

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import tv.telvy.core.common.AppResult
import tv.telvy.core.model.VideoId
import tv.telvy.core.testing.Fixtures
import tv.telvy.data.thirdparty.api.DislikeSource
import tv.telvy.data.thirdparty.api.VideoVotes
import tv.telvy.data.thirdparty.testing.FakeDislikeSource
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/** third-party AC-26 (ViewModel part): RYD votes are optional and never delay or replace the details. */
class VideoDislikesTest {
    private val source = FakeYouTubeSource()
    private val id = Fixtures.video.id
    private val votes = VideoVotes(id, likes = 20, dislikes = 1_234)

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        source.videoDetailsResult = AppResult.Success(sampleDetails)
        source.relatedResult = AppResult.Success(listOf(ContentItem.VideoItem(Fixtures.video)))
    }

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun ac26VotesAreAddedToTheContent() = runTest {
        val dislikes = FakeDislikeSource(mapOf(id to votes))
        val viewModel = VideoViewModel(id, source, dislikes)
        assertEquals(votes, assertIs<VideoUiState.Content>(viewModel.state.value).votes)
        assertEquals(listOf(id), dislikes.calls)
        viewModel.retry()
        assertEquals(votes, assertIs<VideoUiState.Content>(viewModel.state.value).votes)
    }

    @Test
    fun ac26NoVotesByDefaultOrWhenTheSourceHasNone() = runTest {
        assertNull(assertIs<VideoUiState.Content>(VideoViewModel(id, source).state.value).votes)
        assertNull(assertIs<VideoUiState.Content>(VideoViewModel(id, source, FakeDislikeSource()).state.value).votes)
    }

    @Test
    fun ac26SlowVotesDoNotDelayTheDetails() = runTest {
        val gate = CompletableDeferred<Unit>()
        val slow = object : DislikeSource {
            override suspend fun votes(videoId: VideoId): VideoVotes {
                gate.await()
                return votes
            }
        }
        val viewModel = VideoViewModel(id, source, slow)
        val content = assertIs<VideoUiState.Content>(viewModel.state.value)
        assertEquals(sampleDetails, content.details)
        assertNull(content.votes)
        gate.complete(Unit)
        assertEquals(votes, assertIs<VideoUiState.Content>(viewModel.state.value).votes)
    }

    @Test
    fun ac26FailingVotesDoNotReplaceTheDetails() = runTest {
        val failing = object : DislikeSource {
            override suspend fun votes(videoId: VideoId): VideoVotes = error("broken source")
        }
        val content = assertIs<VideoUiState.Content>(VideoViewModel(id, source, failing).state.value)
        assertEquals(sampleDetails, content.details)
        assertNull(content.votes)
    }

    @Test
    fun ac26VotesArrivingBeforeTheDetailsAreKept() = runTest {
        val gate = CompletableDeferred<Unit>()
        val gated = object : tv.telvy.data.youtube.api.YouTubeSource by source {
            override suspend fun videoDetails(id: VideoId) = gate.await().let { source.videoDetails(id) }
        }
        val viewModel = VideoViewModel(id, gated, FakeDislikeSource(mapOf(id to votes)))
        assertIs<VideoUiState.Loading>(viewModel.state.value)
        gate.complete(Unit)
        assertEquals(votes, assertIs<VideoUiState.Content>(viewModel.state.value).votes)
    }
}
