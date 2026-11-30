package tv.telvy.feature.player

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import tv.telvy.core.common.AppResult
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.Segment
import tv.telvy.core.model.SegmentCategory
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.core.settings.SettingKey
import tv.telvy.core.settings.Settings
import tv.telvy.core.testing.FakeClock
import tv.telvy.core.testing.Fixtures
import tv.telvy.data.remote.api.RemotePlaybackHub
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.PlaybackHistory
import tv.telvy.data.youtube.api.PlaylistPage
import tv.telvy.data.youtube.api.VideoDetails
import tv.telvy.data.youtube.api.YouTubeSource
import tv.telvy.data.youtube.testing.FakeYouTubeSource
import tv.telvy.player.api.FrameRateController
import tv.telvy.player.api.NoOpFrameRateController
import tv.telvy.player.api.PlayerController
import tv.telvy.player.api.SegmentAction
import tv.telvy.player.api.SegmentProvider
import tv.telvy.player.api.ui.ScaleMode
import tv.telvy.player.api.ui.VideoSurfaceRenderer
import tv.telvy.player.testing.FakePlayerController
import tv.telvy.player.testing.PlayerFixtures
import kotlin.time.Duration

/** In-memory [Settings]; counts writes so tests can assert that menus never persist (§7 decision 7). */
@Suppress("UNCHECKED_CAST")
class MapSettings(initial: Map<SettingKey<*>, Any> = emptyMap()) : Settings {
    private val values = MutableStateFlow(initial.mapKeys { it.key.name })
    var writes: Int = 0
        private set

    override fun <T> observe(key: SettingKey<T>): Flow<T> =
        values.map { (it[key.name] as T?) ?: key.default }.distinctUntilChanged()

    override suspend fun <T> get(key: SettingKey<T>): T = (values.value[key.name] as T?) ?: key.default

    override suspend fun <T> set(key: SettingKey<T>, value: T) {
        writes++
        values.update { it + (key.name to value as Any) }
    }

    override suspend fun reset(key: SettingKey<*>) {
        writes++
        values.update { it - key.name }
    }
}

class FakeEngine(
    val controller: PlayerController = FakePlayerController(),
    override val frameRateController: FrameRateController = NoOpFrameRateController,
    override val defaults: PlaybackDefaults = PlaybackDefaults(allowSoftwareDecoding = true, preferHdr = false),
    override val pictureInPicture: PictureInPictureControl? = null,
    override val fullscreen: FullscreenControl? = null,
) : PlayerEngine {
    var created: Int = 0
        private set

    override fun createController(): PlayerController = controller.also { created++ }

    override val surfaceRenderer: VideoSurfaceRenderer = object : VideoSurfaceRenderer {
        @Composable
        override fun VideoSurface(controller: PlayerController, modifier: Modifier, scaleMode: ScaleMode) {
            Box(modifier)
        }
    }
}

class FakeSegmentSource(
    override val provider: SegmentProvider,
    actions: Map<SegmentCategory, SegmentAction>,
) : SegmentSkipSource {
    override val actions: StateFlow<Map<SegmentCategory, SegmentAction>> = MutableStateFlow(actions)

    /** third-party AC-24: every onSkipped call, in order. */
    val skipped = mutableListOf<Pair<VideoId, Segment>>()

    override fun onSkipped(videoId: VideoId, segment: Segment) {
        skipped += videoId to segment
    }
}

object PlayerTestData {
    val videoId: VideoId = PlayerFixtures.videoId
    val artwork: Thumbnail = Thumbnail("https://i.ytimg.com/vi/dQw4w9WgXcQ/maxresdefault.jpg", 1280, 720)
    val video: Video = Fixtures.video.copy(
        id = videoId,
        title = "Fixture video",
        thumbnails = listOf(Thumbnail("https://evil.example.com/x.jpg", 1920, 1080), artwork),
    )
    val next: Video = Fixtures.video.copy(id = VideoId("bbbbbbbbbbb"), title = "Next video")
    val details: VideoDetails = VideoDetails(
        video = video,
        description = "",
        likeCount = null,
        channel = Fixtures.channel,
        tags = emptyList(),
        category = null,
        chapters = emptyList(),
        isUpcoming = false,
    )

    fun source(): FakeYouTubeSource = FakeYouTubeSource().apply {
        videoDetailsResult = AppResult.Success(details)
        streamsResult = AppResult.Success(PlayerFixtures.streamInfo())
        relatedResult = AppResult.Success(
            listOf(ContentItem.ChannelItem(Fixtures.channel, null, null), ContentItem.VideoItem(next)),
        )
    }
}

/** Owns the ViewModel through a ViewModelStore, so tests can clear it like the navigation back stack does. */
@Suppress("LongParameterList") // Test defaults for every PlayerViewModel dependency.
class PlayerHarness(
    val source: FakeYouTubeSource = PlayerTestData.source(),
    val engine: PlayerEngine = FakeEngine(),
    val settings: MapSettings = MapSettings(),
    val segments: SegmentSkipSource = SegmentSkipSource.None,
    val clock: FakeClock = FakeClock(kotlin.time.Instant.fromEpochSeconds(1_800_000_000)),
    startPosition: Duration = Duration.ZERO,
    playlistId: PlaylistId? = null,
    youtube: YouTubeSource = source,
    val history: PlaybackHistory = PlaybackHistory.None,
    val remote: RemotePlaybackHub? = null,
    remoteQueue: Boolean = false,
    videoId: VideoId = PlayerTestData.videoId,
) {
    private val store = ViewModelStore()
    val args: PlayerArgs = PlayerArgs(videoId, playlistId, startPosition, remoteQueue)
    val viewModel: PlayerViewModel = ViewModelProvider.create(
        store,
        viewModelFactory {
            initializer { PlayerViewModel(args, youtube, engine, settings, segments, clock, history, remote) }
        },
    )[PlayerViewModel::class]

    val controller: FakePlayerController get() = (engine as FakeEngine).controller as FakePlayerController

    fun clear() = store.clear()
}

fun FakeYouTubeSource.refreshCount(): Int = calls.count { it.startsWith("streams(") && it.endsWith("true)") }

fun FakeYouTubeSource.count(prefix: String): Int = calls.count { it.startsWith("$prefix(") }

/**
 * [FakeYouTubeSource] whose playlist is split into [pages] (page i+1 is requested with token "p<i+1>"); records
 * `playlistItems` tokens, since the fake itself ignores page tokens.
 */
class PagedPlaylistSource(
    private val delegate: FakeYouTubeSource,
    private val playlist: tv.telvy.core.model.Playlist,
    private val pages: List<List<Video>>,
) : YouTubeSource by delegate {
    val requestedTokens: MutableList<String> = mutableListOf()

    override suspend fun playlist(id: PlaylistId): AppResult<PlaylistPage> {
        delegate.playlist(id)
        return AppResult.Success(PlaylistPage(playlist, null, page(0)))
    }

    override suspend fun playlistItems(id: PlaylistId, page: PageToken): AppResult<Page<Video>> {
        delegate.playlistItems(id, page)
        requestedTokens += page.value
        return AppResult.Success(page(page.value.removePrefix("p").toInt()))
    }

    private fun page(index: Int): Page<Video> =
        Page(pages[index], next = if (index + 1 < pages.size) PageToken("p${index + 1}") else null)
}

fun playlistVideo(n: Int): Video =
    Fixtures.video.copy(id = VideoId("pl" + n.toString().padStart(9, '0')), title = "Item $n")
