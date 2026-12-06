package tv.telvy.data.youtube.testing

import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.Playlist
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.testing.Fixtures
import tv.telvy.data.youtube.api.YouTubeSource
import kotlin.test.Test
import kotlin.test.assertEquals

/** AC-19: a configured FakeYouTubeSource passes the YouTubeSourceContract. */
class FakeYouTubeSourceContractTest : YouTubeSourceContract() {
    override val scenario: ContractScenario = ContractFakes.scenario

    override fun createSource(): YouTubeSource = ContractFakes.source()

    @Test
    fun fakeRecordsCallsAndDefaultsToNotFound() = kotlinx.coroutines.test.runTest {
        val unconfigured = FakeYouTubeSource()
        assertEquals(notFound, unconfigured.channel(ChannelId("UCuAXFkgsw1L7xaCfnd5JJOw")))
        unconfigured.playlist(PlaylistId("PLabc"))
        assertEquals(listOf("channel(UCuAXFkgsw1L7xaCfnd5JJOw)", "playlist(PLabc)"), unconfigured.calls)
        val playlist: Playlist = Fixtures.playlist
        assertEquals(emptyList(), playlist.thumbnails)
    }

    private companion object {
        val notFound = AppResult.Failure(AppError.Unavailable(UnavailableReason.NotFound, "Not configured"))
    }
}
