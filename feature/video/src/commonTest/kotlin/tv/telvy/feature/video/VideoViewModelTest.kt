@file:OptIn(ExperimentalCoroutinesApi::class)

package tv.telvy.feature.video

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.model.VideoId
import tv.telvy.core.testing.Fixtures
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.VideoDetails
import tv.telvy.data.youtube.api.YouTubeSource
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class VideoViewModelTest {
    private val source = FakeYouTubeSource()

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        source.videoDetailsResult = AppResult.Success(sampleDetails)
        source.relatedResult = AppResult.Success(listOf(ContentItem.VideoItem(Fixtures.video)))
    }

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    /** AC-24: videoDetails and related run concurrently (both requested before either completes). */
    @Test
    fun ac24DetailsAndRelatedRunConcurrently() = runTest {
        val gate = GatedSource(source)
        val viewModel = VideoViewModel(Fixtures.video.id, gate)
        assertEquals(setOf("videoDetails", "related"), gate.started)
        assertEquals(VideoUiState.Loading, viewModel.state.value)
        gate.release.complete(Unit)
        val content = assertIs<VideoUiState.Content>(viewModel.state.value)
        assertEquals(sampleDetails, content.details)
        assertEquals(1, content.related.size)
    }

    /** AC-24: a related failure keeps the details with relatedError; retryRelated reloads only related. */
    @Test
    fun ac24RelatedFailureKeepsDetails() = runTest {
        val error = AppError.Network("offline")
        source.relatedResult = AppResult.Failure(error)
        val viewModel = VideoViewModel(Fixtures.video.id, source)
        val content = assertIs<VideoUiState.Content>(viewModel.state.value)
        assertEquals(error, content.relatedError)
        assertEquals(sampleDetails, content.details)

        source.relatedResult = AppResult.Success(listOf(ContentItem.VideoItem(Fixtures.video)))
        viewModel.retryRelated()
        val retried = assertIs<VideoUiState.Content>(viewModel.state.value)
        assertEquals(null, retried.relatedError)
        assertEquals(1, retried.related.size)
        assertEquals(1, source.calls.count { it.startsWith("videoDetails") })
    }

    /** AC-24: a details failure gives Error; retry requests again and succeeds. */
    @Test
    fun ac24DetailsFailureGivesErrorWithRetry() = runTest {
        val error = AppError.Http(500, "server")
        source.videoDetailsResult = AppResult.Failure(error)
        val viewModel = VideoViewModel(Fixtures.video.id, source)
        assertEquals(VideoUiState.Error(error), viewModel.state.value)

        source.videoDetailsResult = AppResult.Success(sampleDetails)
        viewModel.retry()
        assertIs<VideoUiState.Content>(viewModel.state.value)
        assertEquals(2, source.calls.count { it.startsWith("videoDetails") })
    }

    /** AC-24: toggleDescription flips the flag. */
    @Test
    fun ac24ToggleDescription() = runTest {
        val viewModel = VideoViewModel(Fixtures.video.id, source)
        assertTrue(!(viewModel.state.value as VideoUiState.Content).descriptionExpanded)
        viewModel.toggleDescription()
        assertTrue((viewModel.state.value as VideoUiState.Content).descriptionExpanded)
        viewModel.toggleDescription()
        assertTrue(!(viewModel.state.value as VideoUiState.Content).descriptionExpanded)
    }

    /** Suspends videoDetails/related until [release] completes, recording which calls started. */
    private class GatedSource(private val delegate: YouTubeSource) : YouTubeSource by delegate {
        val started = mutableSetOf<String>()
        val release = CompletableDeferred<Unit>()

        override suspend fun videoDetails(id: VideoId): AppResult<VideoDetails> {
            started += "videoDetails"
            release.await()
            return delegate.videoDetails(id)
        }

        override suspend fun related(id: VideoId): AppResult<List<ContentItem>> {
            started += "related"
            release.await()
            return delegate.related(id)
        }
    }
}

internal val sampleDetails = VideoDetails(
    video = Fixtures.video,
    description = "Visit https://example.com for more",
    likeCount = 10,
    channel = Fixtures.channel,
    tags = emptyList(),
    category = null,
    chapters = emptyList(),
    isUpcoming = false,
)
