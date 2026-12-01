package tv.telvy.data.youtube.innertube

import tv.telvy.core.common.AppError
import tv.telvy.core.common.AuthRequiredReason
import tv.telvy.core.common.LogLevel
import tv.telvy.core.model.ChannelRef
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.Rating
import tv.telvy.data.youtube.api.WatchProgress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@Suppress("TooManyFunctions") // one test per feed AC or case
class FeedsTest {
    private val FeedEntry.video get() = assertIs<ContentItem.VideoItem>(item).video

    @Test
    fun ac10SubscriptionsFeedPagesUntilNextIsNull() = envTest {
        signIn("a")
        load("subscriptions")
        val youtube = youtube()
        val first = youtube.subscriptionsFeed().success()
        assertEquals(listOf(1, 2, 3, 9, 10).map(Synthetic::video), first.items.map { it.video.id })
        val v1 = first.items[0].video
        assertEquals("Synthetic video one", v1.title)
        assertEquals(ChannelRef(Synthetic.channel1, "Synthetic Channel One"), v1.channel)
        assertEquals(3.minutes + 33.seconds, v1.duration)
        assertEquals(1234L, v1.viewCount)
        assertEquals(1.hours + 2.minutes + 3.seconds, first.items[1].video.duration)
        first.items.flatMap { it.video.thumbnails }.forEach { assertTrue(it.url.startsWith("https://")) }
        val live = first.items[4].video
        assertTrue(live.isLive)
        assertNull(live.duration)
        val second = youtube.subscriptionsFeed(assertNotNull(first.next)).success()
        assertEquals(listOf(Synthetic.video(4)), second.items.map { it.video.id })
        val last = youtube.subscriptionsFeed(assertNotNull(second.next)).success()
        assertEquals(listOf(Synthetic.video(5)), last.items.map { it.video.id })
        assertNull(last.next)
        assertEquals(
            listOf("FEsubscriptions", "4qmFsgSyntheticSubsPage2", "4qmFsgSyntheticSubsPage3"),
            innerTube.map { it.key }
        )
    }

    @Test
    fun ac11RecommendationsHaveShelvesWithContinuations() = envTest {
        signIn("a")
        load("recommendations")
        val youtube = youtube()
        val page = youtube.recommendations().success()
        assertNotNull(page.next)
        assertEquals(listOf(null, "Synthetic playlists", "Synthetic channels"), page.items.map { it.title })
        val top = page.items[0]
        assertEquals(listOf(1, 2).map(Synthetic::video), top.items.map { it.video.id })
        val playlist = assertIs<ContentItem.PlaylistItem>(page.items[1].items.single().item).playlist
        assertEquals(Synthetic.publicPlaylist, playlist.id)
        assertEquals(12, playlist.videoCount)
        val channel = assertIs<ContentItem.ChannelItem>(page.items[2].items.single().item).channel
        assertEquals(Synthetic.channel2, channel.id)
        assertTrue(channel.avatar.single().url.startsWith("https://yt3.ggpht.com/"))
        assertNull(page.items[1].next)

        val more = youtube.sectionItems(assertNotNull(top.next)).success()
        assertEquals(listOf(6, 7).map(Synthetic::video), more.items.map { it.video.id })
        assertNull(more.next)
    }

    @Test
    fun ac12HistoryProgressIsThePercentageClamped() = envTest {
        signIn("a")
        load("history")
        val items = youtube().history().success().items
        assertEquals(listOf(1, 2, 3, 4, 11, 12, 13, 14, 15, 16, 17).map(Synthetic::video), items.map { it.video.id })
        assertEquals(WatchProgress(0.45f, 96.seconds), items[0].progress)
        assertEquals(WatchProgress(1f), items[1].progress)
        assertNull(items[2].progress)
        assertEquals(WatchProgress(0f), items[3].progress)
    }

    @Test
    fun ac13SubscribedChannelsHaveIdNameAndAvatar() = envTest {
        signIn("a")
        load("channels")
        val channels = youtube().subscribedChannels().success().items
        assertEquals(listOf(Synthetic.channel1, Synthetic.channel2), channels.map { it.id })
        assertEquals(listOf("Synthetic Channel One", "Synthetic Channel Two"), channels.map { it.name })
        assertEquals("https://yt3.ggpht.com/synthetic-avatar=s176", channels[1].avatar.single().url)
    }

    @Test
    fun ac14PlaylistsIncludingPrivateWatchLaterAndLiked() = envTest {
        signIn("a")
        load("playlists", "playlist-private", "playlist-wl", "playlist-ll")
        val youtube = youtube()
        val playlists = youtube.myPlaylists().success().items
        assertEquals(listOf("WL", "LL", "PLsyntheticPrivate01", "PLsyntheticPublic001"), playlists.map { it.id.value })
        assertEquals(4, playlists[2].videoCount)

        val first = youtube.playlistEntries(Synthetic.privatePlaylist).success()
        assertEquals(listOf(1, 2).map(Synthetic::video), first.items.map { it.video.id })
        val second = youtube.playlistEntries(Synthetic.privatePlaylist, assertNotNull(first.next)).success()
        assertEquals(listOf(3, 4).map(Synthetic::video), second.items.map { it.video.id })
        assertNull(second.next)

        val watchLater = youtube.playlistEntries(Synthetic.watchLater).success()
        assertEquals(listOf(1, 5).map(Synthetic::video), watchLater.items.map { it.video.id })
        assertEquals(0.3f, watchLater.items[0].progress?.fraction)
        assertNull(watchLater.next)
        val liked = youtube.playlistEntries(Synthetic.liked).success()
        assertEquals(listOf(Synthetic.video(2)), liked.items.map { it.video.id })
        assertEquals(
            listOf("VLPLsyntheticPrivate01", "4qmFsgSyntheticPrivPage2", "VLWL", "VLLL"),
            innerTube.drop(1).map { it.key }
        )
    }

    @Test
    fun ac15SaveTargetsMarkPlaylistsThatContainTheVideo() = envTest {
        signIn("a")
        load("save-targets")
        val targets = youtube().saveTargets(Synthetic.video(1)).success()
        assertEquals(
            listOf("WL" to true, "PLsyntheticPrivate01" to true, "PLsyntheticPublic001" to false),
            targets.map { it.playlist.id.value to it.containsVideo },
        )
        assertEquals("Synthetic public playlist", targets[2].playlist.title)
    }

    @Test
    fun ac16VideoStateMapsRatingSubscriptionWatchLaterAndProgress() = envTest {
        signIn("a")
        load("video-state")
        val youtube = youtube()
        val liked = youtube.videoState(Synthetic.video(1)).success()
        assertEquals(Synthetic.video(1), liked.video)
        assertEquals(Rating.Like, liked.rating)
        assertEquals(Synthetic.channel1, liked.channel)
        assertEquals(true, liked.isSubscribed)
        assertEquals(true, liked.isInWatchLater)
        // The related tile's own resume overlay (99 %) is not the video's progress.
        assertEquals(WatchProgress(0.3f), liked.progress)

        val disliked = youtube.videoState(Synthetic.video(2)).success()
        assertEquals(Rating.Dislike, disliked.rating)
        assertEquals(false, disliked.isSubscribed)
        assertNull(disliked.isInWatchLater)
        assertNull(disliked.progress)

        val unrated = youtube.videoState(Synthetic.video(3)).success()
        assertEquals(Rating.None, unrated.rating)
        assertNull(unrated.channel)
        assertNull(unrated.isSubscribed)
    }

    /**
     * The TV `next` has no resume overlay for the requested video itself; the progress its feed tile showed to the
     * same account is used instead (the History card shows a progress bar, so playback must resume there too).
     */
    @Test
    fun videoStateFallsBackToTheProgressOfTheAccountsFeedTile() = envTest {
        signIn("a")
        load("history")
        load("video-state", 2)
        val youtube = youtube()
        youtube.history().success()
        // The response's own progress still wins over the tile's (30 % here, 45 % on the History tile).
        assertEquals(WatchProgress(0.3f), youtube.videoState(Synthetic.video(1)).success().progress)
        assertEquals(WatchProgress(1f), youtube.videoState(Synthetic.video(2)).success().progress)

        signIn("b")
        load("video-state", 2)
        youtube.videoState(Synthetic.video(1)).success()
        assertNull(youtube.videoState(Synthetic.video(2)).success().progress, "another account's tile")
    }

    /**
     * library §3.3 / innertube §8 note 6: the progress remembered from an account's feed tiles is dropped when that
     * account is signed out, so signing the same account in again does not resume from it; signing out another
     * account keeps it.
     */
    @Test
    fun rememberedProgressIsDroppedWhenTheAccountIsSignedOut() = envTest {
        val a = signIn("a")
        load("history")
        val youtube = youtube()
        youtube.history().success()
        val b = signIn("b")
        repository.signOut(b).success()
        repository.switchTo(a).success()
        load("video-state", 2)
        youtube.videoState(Synthetic.video(1)).success()
        assertEquals(WatchProgress(1f), youtube.videoState(Synthetic.video(2)).success().progress, "b signed out")

        repository.signOut(a).success()
        scope.testScheduler.runCurrent()
        assertEquals(a, signIn("a"), "the same account again")
        load("video-state", 2)
        youtube.videoState(Synthetic.video(1)).success()
        assertNull(youtube.videoState(Synthetic.video(2)).success().progress, "a's tile progress outlived its sign-out")
    }

    @Test
    fun ac17InvalidItemsAreDroppedAndAMissingRootIsParsing() = envTest {
        signIn("a")
        load("subscriptions", 1)
        val youtube = youtube()
        val items = youtube.subscriptionsFeed().success().items
        // bad-id tile and the unknown renderer are gone; the rest of the page is kept.
        assertEquals(5, items.size)
        val v3 = items[2].video
        assertEquals(ChannelRef(Synthetic.channel2, "Synthetic Channel Two"), v3.channel)
        assertEquals(listOf("https://i.ytimg.com/vi/synthVid003/mq.jpg"), v3.thumbnails.map { it.url })
        val drops = logs.entries.filter { it.level == LogLevel.Debug && "Dropped" in it.message }
        // A video without a channel ID is kept with the name only (2026 TV home tiles, innertube §3.3).
        assertEquals(ChannelRef(null, "Synthetic Channel One"), items[3].video.channel)
        assertEquals(1, drops.size)
        drops.forEach { assertEquals("Dropped tileRenderer without a valid ID", it.message) }

        script = { if (it.isInnerTube) Reply.Json(200, """{"responseContext":{}}""") else null }
        assertIs<AppError.Parsing>(youtube.history().failure())
        assertIs<AppError.Parsing>(youtube.recommendations().failure())
        assertIs<AppError.Parsing>(youtube.saveTargets(Synthetic.video(1)).failure())
        assertIs<AppError.Parsing>(youtube.videoState(Synthetic.video(1)).failure())
    }

    @Test
    fun ac18PageTokensAreBoundToAccountAndMethod() = envTest {
        val a = signIn("a")
        load("subscriptions", 1)
        val youtube = youtube()
        val tokenOfA = assertNotNull(youtube.subscriptionsFeed().success().next)
        val sentBefore = sent.size

        val historyToken = assertNotNull(PageTokens.encode(a, TokenKind.History, "4qmFsgSyntheticHistory"))
        assertIs<AppError.Parsing>(youtube.subscriptionsFeed(historyToken).failure())
        listOf(
            PageToken("garbage"),
            PageToken(tokenOfA.value.dropLast(6)),
            PageToken("v2." + tokenOfA.value.removePrefix("v1.")),
            PageToken("v1."),
        ).forEach { assertIs<AppError.Parsing>(youtube.subscriptionsFeed(it).failure(), it.value) }

        signIn("b")
        val error = youtube.subscriptionsFeed(tokenOfA).failure()
        assertEquals(AuthRequiredReason.NotSignedIn, assertIs<AppError.AuthRequired>(error).reason)
        assertEquals(sentBefore, sent.size, "no request for a rejected token")
    }
}
