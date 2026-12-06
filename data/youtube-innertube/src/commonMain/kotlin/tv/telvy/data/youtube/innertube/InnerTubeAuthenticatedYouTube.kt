package tv.telvy.data.youtube.innertube

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.common.DispatcherProvider
import tv.telvy.core.common.UnavailableReason
import tv.telvy.core.common.flatMap
import tv.telvy.core.model.Channel
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.Playlist
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.StreamInfo
import tv.telvy.core.model.VideoId
import tv.telvy.data.youtube.api.AgeGatedPlayback
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.DeobfuscatingPlayer
import tv.telvy.data.youtube.api.FeedChip
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.FeedSection
import tv.telvy.data.youtube.api.HistoryRemoval
import tv.telvy.data.youtube.api.HomeFeed
import tv.telvy.data.youtube.api.HomeTopic
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.PlaylistMembership
import tv.telvy.data.youtube.api.Rating
import tv.telvy.data.youtube.api.StreamDeobfuscator
import tv.telvy.data.youtube.api.VideoAccountState
import tv.telvy.data.youtube.api.WatchSession
import kotlin.concurrent.Volatile
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * [AuthenticatedYouTube] over authenticated InnerTube requests as the YouTube TV client (innertube spec §3.3).
 * Created by [InnerTubeFactory]; holds results in memory only.
 */
@Suppress("TooManyFunctions")
public class InnerTubeAuthenticatedYouTube internal constructor(
    private val http: InnerTubeHttp,
    private val accounts: AccountCalls,
    private val dispatchers: DispatcherProvider,
    private val clock: Clock,
    initialConfig: InnerTubeConfig,
    scope: CoroutineScope?,
) : AuthenticatedYouTube {
    private class Locale(val language: String, val country: String)

    @Volatile
    private var locale = Locale(initialConfig.languageTag, initialConfig.country)
    private val watchtimeInterval: Duration = initialConfig.watchtimeInterval
    private val locks = KeyedMutex()
    private val progressMemo = ProgressMemo(isListed = accounts::isListed)

    init {
        // Forget the progress of signed-out or removed accounts at once (innertube §8 note 6, library §3.3).
        scope?.launch { accounts.listedAccountIds().collect { progressMemo.retainAccounts(it) } }
    }

    /** Changes hl/gl for subsequent requests. */
    public fun updateLocale(languageTag: String, country: String) {
        locale = Locale(languageTag, country)
    }

    // ---- Feeds

    override suspend fun subscriptionsFeed(page: PageToken?): AppResult<Page<FeedEntry>> =
        browse(BROWSE_SUBSCRIPTIONS, TokenKind.Subscriptions, page, parse = TvParser::entries)

    override suspend fun recommendations(page: PageToken?): AppResult<Page<FeedSection>> = call(Endpoint.Browse.path) {
        home(page, HomeTopic.ForYou, setOf(TokenKind.Recommendations)).flatMap { (raw, _) ->
            val next = PageTokens.encode(accountId, TokenKind.Recommendations, raw.continuation)
            AppResult.Success(Page(sections(raw), next))
        }
    }

    override suspend fun homeFeed(topic: HomeTopic): AppResult<HomeFeed> = call(Endpoint.Browse.path) {
        home(page = null, topic).flatMap { (raw, _) -> AppResult.Success(homeFeed(raw, topic, withChips = true)) }
    }

    override suspend fun homeFeedPage(page: PageToken): AppResult<HomeFeed> = call(Endpoint.Browse.path) {
        home(page, HomeTopic.ForYou).flatMap { (raw, topic) ->
            AppResult.Success(homeFeed(raw, topic, withChips = false))
        }
    }

    override suspend fun sectionItems(page: PageToken): AppResult<Page<FeedEntry>> =
        browse(browseId = null, TokenKind.Section, page, parse = TvParser::sectionEntries)

    /** Only here are removal tokens accepted and wrapped (continue-watching §3.2). */
    override suspend fun history(page: PageToken?): AppResult<Page<FeedEntry>> = call(Endpoint.Browse.path) {
        browseRaw(BROWSE_HISTORY, TokenKind.History, page, parse = TvParser::historyEntries).flatMap { raw ->
            val items = raw.items.map { withRemoval(it) }
            progressMemo.remember(accountId, items)
            AppResult.Success(Page(items, PageTokens.encode(accountId, TokenKind.History, raw.continuation)))
        }
    }

    private fun AccountScope.withRemoval(raw: RawHistoryEntry): FeedEntry {
        val item = raw.entry.item as? ContentItem.VideoItem
        val token = raw.removalToken
        return if (item == null || token == null) {
            raw.entry
        } else {
            raw.entry.copy(removal = HistoryRemovals.encode(accountId, item.video.id, token))
        }
    }

    override suspend fun subscribedChannels(page: PageToken?): AppResult<Page<Channel>> =
        browse(BROWSE_CHANNELS, TokenKind.Channels, page, parse = TvParser::channels)

    // ---- Playlists

    override suspend fun myPlaylists(page: PageToken?): AppResult<Page<Playlist>> =
        browse(BROWSE_PLAYLISTS, TokenKind.Playlists, page, parse = TvParser::playlists)

    override suspend fun playlistEntries(id: PlaylistId, page: PageToken?): AppResult<Page<FeedEntry>> =
        browse(
            "VL${id.value}",
            TokenKind.PlaylistEntries,
            page,
            forbiddenMeansPrivate = true,
            parse = TvParser::entries
        )

    override suspend fun saveTargets(video: VideoId): AppResult<List<PlaylistMembership>> =
        call(Endpoint.AddToPlaylistTargets.path) {
            post(Endpoint.AddToPlaylistTargets, body { putJsonArray("videoIds") { add(JsonPrimitive(video.value)) } })
                .flatMap { AppResult.Success(TvParser.saveTargets(it)) }
        }

    override suspend fun addToPlaylist(playlist: PlaylistId, video: VideoId): AppResult<Unit> =
        if (playlist.value == LIKED) {
            setRating(video, Rating.Like)
        } else {
            editPlaylist(playlist, video, add = true)
        }

    override suspend fun removeFromPlaylist(playlist: PlaylistId, video: VideoId): AppResult<Unit> =
        if (playlist.value == LIKED) {
            // "Liked videos" only changes through ratings: removing a video from it is an unlike.
            setRating(video, Rating.None)
        } else {
            editPlaylist(playlist, video, add = false)
        }

    // ---- Per-video state and actions

    override suspend fun videoState(video: VideoId): AppResult<VideoAccountState> = call(Endpoint.Next.path) {
        post(Endpoint.Next, body { put("videoId", video.value) }, forbiddenMeansPrivate = true).flatMap { root ->
            val state = TvParser.videoState(root)
                ?: return@flatMap AppResult.Failure(AppError.Unavailable(UnavailableReason.NotFound, "next: not found"))
            // The TV `next` has no resume overlay for the requested video itself: use the one its feed tile showed.
            val progress = state.progress ?: progressMemo.get(accountId, video)
            AppResult.Success(
                VideoAccountState(
                    video,
                    state.rating,
                    state.channel,
                    state.isSubscribed,
                    state.isInWatchLater,
                    progress,
                ),
            )
        }
    }

    override suspend fun setRating(video: VideoId, rating: Rating): AppResult<Unit> {
        val endpoint = when (rating) {
            Rating.Like -> Endpoint.Like
            Rating.Dislike -> Endpoint.Dislike
            Rating.None -> Endpoint.RemoveLike
        }
        return mutation(endpoint, lockKey = { listOf("rating", it, video.value) }) {
            putJsonObject("target") { put("videoId", video.value) }
        }
    }

    override suspend fun subscribe(channel: ChannelId): AppResult<Unit> = subscription(Endpoint.Subscribe, channel)

    override suspend fun unsubscribe(channel: ChannelId): AppResult<Unit> = subscription(Endpoint.Unsubscribe, channel)

    // ---- Watch history

    override suspend fun startWatchSession(video: VideoId): AppResult<WatchSession> = call(Endpoint.Player.path) {
        val payload = body(player = true) {
            put("videoId", video.value)
            putJsonObject("playbackContext") {
                putJsonObject("contentPlaybackContext") {
                    put("signatureTimestamp", TvClient.Player.signatureTimestamp(clock.now()))
                }
            }
        }
        post(Endpoint.Player, payload).flatMap { root ->
            if (TvParser.isBotCheck(root)) {
                return@flatMap AppResult.Failure(AppError.Unavailable(UnavailableReason.BotCheck, "player: bot check"))
            }
            val tracking = TvParser.playbackTracking(root) ?: return@flatMap AppResult.Failure(
                AppError.Unavailable(UnavailableReason.Unsupported, "player: no playback tracking"),
            )
            val pinnedAccount = accountId
            val session = TrackingWatchSession(
                video = video,
                playbackUrl = ServerUrls.validate(tracking.playbackUrl),
                watchtimeUrl = ServerUrls.validate(tracking.watchtimeUrl),
                length = tracking.length,
                interval = watchtimeInterval,
                clock = clock,
                accountActive = { accounts.activeAccountId() == pinnedAccount },
                pinned = { name, block -> call(name, pinnedAccount, block) },
            )
            AppResult.Success(session)
        }
    }

    // ---- Age-gated playback (signed-in-streams §3.2)

    override suspend fun ageGatedPlayback(
        video: VideoId,
        deobfuscator: StreamDeobfuscator,
    ): AppResult<AgeGatedPlayback> {
        val accountId = accounts.activeAccountId() ?: return notSignedIn()
        return locks.withLock(listOf("ageGated", accountId, video.value)) {
            call(Endpoint.Player.path, pinnedAccount = accountId) {
                when (val prepared = deobfuscator.player()) {
                    is AppResult.Failure -> prepared
                    is AppResult.Success -> ageGatedPlayer(video, deobfuscator, prepared.value)
                }
            }
        }
    }

    private suspend fun AccountScope.ageGatedPlayer(
        video: VideoId,
        deobfuscator: StreamDeobfuscator,
        player: DeobfuscatingPlayer,
    ): AppResult<AgeGatedPlayback> {
        val payload = body(player = true) {
            put("videoId", video.value)
            put("contentCheckOk", true)
            put("racyCheckOk", true)
            putJsonObject("playbackContext") {
                putJsonObject("contentPlaybackContext") { put("signatureTimestamp", player.signatureTimestamp) }
            }
        }
        return post(Endpoint.Player, payload).flatMap { root ->
            AgeGatedParser.playabilityError(root)?.let { return@flatMap AppResult.Failure(it) }
            val metadata = if (AgeGatedParser.needsMetadata(root)) {
                when (val next = post(Endpoint.Next, body { put("videoId", video.value) })) {
                    is AppResult.Failure -> return@flatMap next
                    is AppResult.Success -> AgeGatedParser.metadata(next.value)
                }
            } else {
                null
            }
            val details = AgeGatedParser.details(root, video, metadata)
                ?: return@flatMap AppResult.Failure(AppError.Parsing("player: unexpected video details"))
            val streams = AgeGatedParser.streams(checkNotNull(root.obj("streamingData")))
            ageGatedStreams(video, root, streams, player, deobfuscator).flatMap { info ->
                AppResult.Success(AgeGatedPlayback(details, info, accountId))
            }
        }
    }

    /** §3.2 step 5: deobfuscate every kept URL in one batch, then check one audio and one video URL. */
    @Suppress("ReturnCount")
    private suspend fun ageGatedStreams(
        video: VideoId,
        root: JsonObject,
        parsed: AgeGatedParser.Streams,
        player: DeobfuscatingPlayer,
        deobfuscator: StreamDeobfuscator,
    ): AppResult<StreamInfo> {
        if (parsed.formats.isEmpty()) {
            return AppResult.Failure(AppError.Unavailable(UnavailableReason.Unsupported, "player: no direct formats"))
        }
        val urls = when (val result = player.deobfuscate(parsed.formats.map { it.url })) {
            is AppResult.Failure -> return result
            is AppResult.Success -> result.value
        }
        if (urls.size != parsed.formats.size || !urls.all(AgeGatedParser::isStreamHost)) {
            return AppResult.Failure(AppError.Parsing("player: deobfuscation changed the stream host"))
        }
        val videoStreams = parsed.formats.zip(urls).mapNotNull { (format, url) -> format.video?.copy(url = url) }
        val audioStreams = parsed.formats.zip(urls).mapNotNull { (format, url) -> format.audio?.copy(url = url) }
        val checked = listOfNotNull(
            audioStreams.firstOrNull()?.url,
            videoStreams.filter { it.height <= MAX_CHECKED_HEIGHT }.maxByOrNull { it.height }?.url,
        )
        checked.forEach { url ->
            val verified = deobfuscator.verify(url)
            if (verified is AppResult.Failure) return verified
        }
        val now = clock.now()
        val live = AgeGatedParser.isLive(root)
        return AppResult.Success(
            StreamInfo(
                videoId = video,
                video = videoStreams,
                audio = audioStreams,
                subtitles = emptyList(),
                hlsUrl = parsed.hlsUrl,
                dashUrl = parsed.dashUrl,
                expiresAt = parsed.expiresIn?.let { now + it.seconds },
                requestHeaders = mapOf("User-Agent" to TvClient.Player.USER_AGENT),
                isLive = live,
                duration = if (live) null else AgeGatedParser.lengthSeconds(root)?.seconds,
                storyboard = null,
            ),
        )
    }

    @Suppress("ReturnCount")
    override suspend fun removeFromHistory(video: VideoId, removal: HistoryRemoval): AppResult<Unit> {
        // The removal is validated against the account snapshotted here, and the request is pinned to it.
        val accountId = accounts.activeAccountId() ?: return notSignedIn()
        val token = when (val checked = removalToken(removal, accountId, video)) {
            is AppResult.Success -> checked.value
            is AppResult.Failure -> return checked
        }
        return mutation(
            Endpoint.Feedback,
            lockKey = { listOf("history", it, video.value) },
            pinnedAccount = accountId,
            check = ::isProcessed,
            notApplied = { AppError.Unknown("$it: not processed") },
        ) {
            putJsonArray("feedbackTokens") { add(JsonPrimitive(token)) }
            put("isFeedbackTokenUnencrypted", false)
            put("shouldMerge", false)
        }.also { if (it is AppResult.Success) progressMemo.forget(accountId, video) }
    }

    /** §3.2: every refusal is decided before any request. */
    private fun removalToken(removal: HistoryRemoval, accountId: String, video: VideoId): AppResult<String> =
        when (val decoded = HistoryRemovals.decode(removal, accountId, video)) {
            is HistoryRemovals.Decoded.Ok -> AppResult.Success(decoded.token)
            HistoryRemovals.Decoded.Malformed, HistoryRemovals.Decoded.OtherVideo ->
                AppResult.Failure(AppError.Parsing("feedback: invalid removal"))
            HistoryRemovals.Decoded.OtherAccount -> notSignedIn()
            HistoryRemovals.Decoded.InvalidToken -> AppResult.Failure(AppError.Security("feedback: invalid removal"))
        }

    private fun isProcessed(root: JsonObject): Boolean = (root["feedbackResponses"] as? JsonArray).orEmpty()
        .any { it.bool("isProcessed") == true }

    // ---- Internals

    /**
     * Lifecycle (§3.3): snapshot the active account (or require [pinnedAccount] to still be active), run [block]
     * on `dispatchers.io`, and discard a successful result if the active account changed meanwhile.
     */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun <T> call(
        name: String,
        pinnedAccount: String? = null,
        block: suspend AccountScope.() -> AppResult<T>,
    ): AppResult<T> = withContext(dispatchers.io) {
        val active = accounts.activeAccountId()
        val accountId = (if (pinnedAccount == null) active else pinnedAccount.takeIf { it == active })
            ?: return@withContext notSignedIn()
        val result = try {
            AccountScope(accountId, accounts, http).block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: PreflightFailure) {
            return@withContext AppResult.Failure(e.error)
        } catch (e: Exception) {
            AppResult.Failure(mapThrowable(name, e))
        }
        if (result is AppResult.Success && accounts.activeAccountId() != accountId) notSignedIn() else result
    }

    private suspend fun <T> browse(
        browseId: String?,
        kind: TokenKind,
        page: PageToken?,
        forbiddenMeansPrivate: Boolean = false,
        parse: (JsonElement) -> RawPage<T>,
    ): AppResult<Page<T>> = call(Endpoint.Browse.path) {
        browseRaw(browseId, kind, page, forbiddenMeansPrivate, parse).flatMap { raw ->
            progressMemo.remember(accountId, raw.items)
            AppResult.Success(Page(raw.items, PageTokens.encode(accountId, kind, raw.continuation)))
        }
    }

    /** Initial page ([page] == null, [browseId] required) or a continuation; token errors send no request. */
    private suspend fun <T> AccountScope.browseRaw(
        browseId: String?,
        kind: TokenKind,
        page: PageToken?,
        forbiddenMeansPrivate: Boolean = false,
        parse: (JsonElement) -> RawPage<T>,
    ): AppResult<RawPage<T>> = browseRequest(browseId, setOf(kind), page, forbiddenMeansPrivate).flatMap { browsed ->
        AppResult.Success(parse(browsed.body))
    }

    /** The response body of a browse; [token] is the decoded page token of a continuation, null for a first page. */
    private class Browsed(val body: JsonElement, val token: PageTokens.Decoded.Ok?)

    @Suppress("ReturnCount")
    private suspend fun AccountScope.browseRequest(
        browseId: String?,
        accepted: Set<TokenKind>,
        page: PageToken?,
        forbiddenMeansPrivate: Boolean = false,
    ): AppResult<Browsed> {
        val token = page?.let {
            when (val decoded = PageTokens.decode(it, accountId, accepted)) {
                is PageTokens.Decoded.Ok -> decoded
                PageTokens.Decoded.Malformed -> return AppResult.Failure(AppError.Parsing("browse: invalid page token"))
                PageTokens.Decoded.OtherAccount -> return notSignedIn()
            }
        }
        val continuation = token?.continuation
        val payload = body {
            if (continuation != null) put("continuation", continuation) else put("browseId", checkNotNull(browseId))
        }
        return post(Endpoint.Browse, payload, forbiddenMeansPrivate).flatMap { root ->
            if (continuation == null && TvParser.isErrorAlert(root)) {
                AppResult.Failure(AppError.Unavailable(UnavailableReason.NotFound, "browse: not found"))
            } else {
                AppResult.Success(Browsed(TvParser.browseBody(root, isContinuation = continuation != null), token))
            }
        }
    }

    /**
     * The first page of [topic] ([page] == null) or a continuation of one of the [accepted] token kinds, parsed with
     * the home rules (home-personalized §3.2), with the topic the page belongs to.
     */
    private suspend fun AccountScope.home(
        page: PageToken?,
        topic: HomeTopic,
        accepted: Set<TokenKind> = HomeKinds,
    ): AppResult<Pair<RawHome, HomeTopic>> =
        browseRequest(browseIds.getValue(topic), accepted, page).flatMap { browsed ->
            val pageTopic = browsed.token?.topic?.let { name -> HomeTopic.entries.firstOrNull { it.name == name } }
                ?: topic
            val raw = TvParser.home(browsed.body, browsed.token != null)
            progressMemo.remember(accountId, raw.sections.flatMap { it.items })
            AppResult.Success(raw to pageTopic)
        }

    private fun AccountScope.sections(raw: RawHome): List<FeedSection> = raw.sections.map { section ->
        FeedSection(section.title, section.items, PageTokens.encode(accountId, TokenKind.Section, section.continuation))
    }

    /** Chips only on the first page of [HomeTopic.ForYou]. */
    private fun AccountScope.homeFeed(raw: RawHome, topic: HomeTopic, withChips: Boolean): HomeFeed {
        val chips = if (withChips && topic == HomeTopic.ForYou) {
            raw.chips.mapNotNull { chip ->
                PageTokens.encode(accountId, TokenKind.HomeChip, chip.continuation)?.let { FeedChip(chip.title, it) }
            }
        } else {
            emptyList()
        }
        val next = PageTokens.encode(accountId, TokenKind.HomeFeed, raw.continuation, topic.name)
        return HomeFeed(chips, sections(raw), next)
    }

    private suspend fun editPlaylist(playlist: PlaylistId, video: VideoId, add: Boolean): AppResult<Unit> =
        mutation(
            Endpoint.EditPlaylist,
            lockKey = { listOf("playlist", it, playlist.value, video.value) },
            check = { it["status"].let { status -> (status as? JsonPrimitive)?.content == STATUS_SUCCEEDED } },
        ) {
            put("playlistId", playlist.value)
            putJsonArray("actions") {
                add(
                    buildJsonObject {
                        if (add) {
                            put("action", "ACTION_ADD_VIDEO")
                            put("addedVideoId", video.value)
                        } else {
                            put("action", "ACTION_REMOVE_VIDEO_BY_VIDEO_ID")
                            put("removedVideoId", video.value)
                        }
                    },
                )
            }
        }

    private suspend fun subscription(endpoint: Endpoint, channel: ChannelId): AppResult<Unit> =
        mutation(endpoint, lockKey = { listOf("subscription", it, channel.value) }) {
            putJsonArray("channelIds") { add(JsonPrimitive(channel.value)) }
        }

    /**
     * A mutation, serialised per [lockKey] (computed from the account) and never retried automatically. Success
     * needs a 2xx body without an `error` object that also passes [check].
     */
    @Suppress("LongParameterList")
    private suspend fun mutation(
        endpoint: Endpoint,
        lockKey: (accountId: String) -> Any,
        pinnedAccount: String? = null,
        check: (JsonObject) -> Boolean = { true },
        notApplied: (name: String) -> AppError = { AppError.Parsing("$it: not applied") },
        payload: JsonObjectBuilder.() -> Unit,
    ): AppResult<Unit> {
        // The account snapshot and the queue position are taken in the caller's context, before switching to
        // dispatchers.io: on a multi-threaded io pool, two calls launched in order could otherwise reach the lock in
        // either order.
        val accountId = pinnedAccount ?: accounts.activeAccountId() ?: return notSignedIn()
        return locks.withLock(lockKey(accountId)) {
            call(endpoint.path, pinnedAccount = accountId) {
                post(endpoint, body(extra = payload)).flatMap { root ->
                    if (check(root)) {
                        AppResult.Success(Unit)
                    } else {
                        AppResult.Failure(notApplied(endpoint.path))
                    }
                }
            }
        }
    }

    /** The request body; [player] uses the [TvClient.Player] identity (§3.3 "Requests"). */
    private fun body(player: Boolean = false, extra: JsonObjectBuilder.() -> Unit): String {
        val current = locale
        return buildJsonObject {
            putJsonObject("context") {
                putJsonObject("client") {
                    put("clientName", TvClient.NAME)
                    if (player) {
                        put("clientVersion", TvClient.Player.VERSION)
                        put("deviceMake", TvClient.Player.DEVICE_MAKE)
                        put("deviceModel", TvClient.Player.DEVICE_MODEL)
                        put("osName", TvClient.Player.OS_NAME)
                        put("osVersion", TvClient.Player.OS_VERSION)
                        put("userAgent", TvClient.Player.USER_AGENT)
                    } else {
                        put("clientVersion", TvClient.VERSION)
                    }
                    put("hl", youTubeHl(current.language))
                    put("gl", current.country)
                }
            }
            extra()
        }.toString()
    }

    override fun toString(): String = "InnerTubeAuthenticatedYouTube"

    private companion object {
        const val BROWSE_SUBSCRIPTIONS = "FEsubscriptions"
        const val BROWSE_HOME = "default"
        val browseIds = mapOf(
            HomeTopic.ForYou to BROWSE_HOME,
            HomeTopic.Music to "FEtopics_music",
            HomeTopic.Gaming to "FEtopics_gaming",
            HomeTopic.News to "FEtopics_news",
            HomeTopic.Sports to "FEtopics_sports",
        )
        val HomeKinds = setOf(TokenKind.HomeFeed, TokenKind.HomeChip, TokenKind.Recommendations)
        const val BROWSE_HISTORY = "FEhistory"
        const val BROWSE_CHANNELS = "FEchannels"
        const val BROWSE_PLAYLISTS = "FEplaylist_aggregation"
        const val LIKED = "LL"
        const val STATUS_SUCCEEDED = "STATUS_SUCCEEDED"
        const val MAX_CHECKED_HEIGHT = 1080
    }
}
