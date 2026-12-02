package tv.telvy.data.youtube.innertube

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import tv.telvy.core.common.Log
import tv.telvy.core.model.Channel
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Playlist
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.Thumbnail
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.PlaylistMembership
import tv.telvy.data.youtube.api.Rating
import tv.telvy.data.youtube.api.WatchProgress
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** One page of a response before its continuation is wrapped into an account-bound page token. */
internal data class RawPage<T>(val items: List<T>, val continuation: String?)

/** A `history()` item with its raw remove-from-history token (continue-watching §3.2); never logged. */
internal class RawHistoryEntry(val entry: FeedEntry, val removalToken: String?) {
    override fun toString(): String = "RawHistoryEntry(removal=${removalToken != null})"
}

internal data class RawSection(val title: String?, val items: List<FeedEntry>, val continuation: String?)

internal data class RawChip(val title: String, val continuation: String)

/** One page of a home/topic feed before its continuations are wrapped into page tokens. */
internal data class RawHome(val chips: List<RawChip>, val sections: List<RawSection>, val continuation: String?)

internal data class RawVideoState(
    val rating: Rating,
    val channel: ChannelId?,
    val isSubscribed: Boolean?,
    val isInWatchLater: Boolean?,
    val progress: WatchProgress?,
)

internal data class PlaybackTracking(val playbackUrl: String, val watchtimeUrl: String, val length: Duration?)

/**
 * Maps TV (TVHTML5) renderers to the account models (§3.3 "Parsing"). Lenient: unknown renderers are skipped, items
 * with missing or invalid IDs are dropped with a debug log naming only the renderer type. A response without the
 * expected root throws [MalformedResponseException] (→ `Parsing`).
 */
@Suppress("TooManyFunctions")
internal object TvParser {
    private const val TILE = "tileRenderer"
    private val flatContainers = setOf(
        "sectionListRenderer",
        "gridRenderer",
        "playlistVideoListRenderer",
        "sectionListContinuation",
        "gridContinuation",
        "playlistVideoListContinuation",
        "appendContinuationItemsAction",
    )
    private val shelfContainers = setOf(
        "horizontalListRenderer",
        "gridRenderer",
        "horizontalListContinuation",
        "gridContinuation",
        "appendContinuationItemsAction",
    )
    private val sectionLists = setOf("sectionListRenderer", "sectionListContinuation")
    private val flatHomeKeys = listOf("horizontalListContinuation", "gridContinuation")
    private const val SHORTS_SHELF = "TVHTML5_SHELF_RENDERER_TYPE_SHORTS"
    private const val SHORTS_TILE = "TILE_CONTENT_TYPE_SHORTS"
    private val explicitAdKeys =
        setOf("adSlotRenderer", "promoShelfRenderer", "adsControlFlowOpportunityReceivedCommand")
    private val AdKey = Regex("^ad[A-Z]")

    /** Ad subtrees are never searched for tiles (§3.2 rule 4). */
    private fun isAdKey(key: String): Boolean = key in explicitAdKeys || AdKey.containsMatchIn(key)

    // ---- Browse responses

    /** Root of an initial browse (`contents.tvBrowseRenderer`) or of a continuation response. */
    fun browseBody(root: JsonObject, isContinuation: Boolean): JsonElement {
        val body = if (isContinuation) {
            root["continuationContents"] ?: root["onResponseReceivedActions"]
        } else {
            root.obj("contents")?.obj("tvBrowseRenderer")
        }
        return body ?: throw MalformedResponseException()
    }

    /** `true` for a browse answered with an error alert instead of content (missing playlist). */
    fun isErrorAlert(root: JsonObject): Boolean = root.obj("contents") == null &&
        findAll(root["alerts"], "alertRenderer").any { it.str("type") == "ERROR" }

    /** Flat feeds (subscriptions, history, playlist contents): every tile, page continuation of the outer list. */
    fun entries(body: JsonElement): RawPage<FeedEntry> =
        RawPage(tiles(body).mapNotNull(::entry), continuation(body, flatContainers))

    /** History pages (`FEhistory`, initial and continuation): [entries] plus each video's removal token. */
    fun historyEntries(body: JsonElement): RawPage<RawHistoryEntry> = RawPage(
        tiles(body).mapNotNull { tile ->
            entry(tile)?.let { RawHistoryEntry(it, if (it.item is ContentItem.VideoItem) removalToken(tile) else null) }
        },
        continuation(body, flatContainers),
    )

    /** Continuation of one recommendation shelf. */
    fun sectionEntries(body: JsonElement): RawPage<FeedEntry> =
        RawPage(tiles(body).mapNotNull(::entry), continuation(body, shelfContainers))

    fun channels(body: JsonElement): RawPage<Channel> = RawPage(
        tiles(body).mapNotNull { (entry(it)?.item as? ContentItem.ChannelItem)?.channel },
        continuation(body, flatContainers),
    )

    fun playlists(body: JsonElement): RawPage<Playlist> = RawPage(
        tiles(body).mapNotNull { (entry(it)?.item as? ContentItem.PlaylistItem)?.playlist },
        continuation(body, flatContainers),
    )

    /**
     * One page of the TV home or a topic feed (home-personalized §3.2): the shelves of the page's section list in
     * server order, the chips of the page's shelves and the vertical continuation. A chip reload answered with a flat
     * list becomes one untitled section. An initial page without a section list, or whose non-Shorts tiles are all
     * dropped, throws [MalformedResponseException].
     */
    fun home(body: JsonElement, isContinuation: Boolean): RawHome {
        if (isContinuation) return homeContinuation(body)
        val list = body.obj("content")?.obj("tvSurfaceContentRenderer")?.obj("content")?.obj("sectionListRenderer")
            ?: firstTab(body)?.let { findShallow(it, setOf("sectionListRenderer")).firstOrNull()?.second }
            ?: findShallow(body, setOf("sectionListRenderer")).firstOrNull()?.second
            ?: throw MalformedResponseException()
        val home = homeList(list)
        // Tiles that are all dropped mean an unknown tile shape, not an empty feed (never shown as PersonalEmpty).
        if (home.sections.all { it.items.isEmpty() } && tiles(list).any { !isShorts(it) }) {
            throw MalformedResponseException()
        }
        return home
    }

    private fun homeContinuation(body: JsonElement): RawHome {
        val flat = flatHomeKeys.firstNotNullOfOrNull { body.obj(it) }
        if (body.obj("sectionListContinuation") == null && flat != null) {
            val section = RawSection(null, shelfEntries(flat).orEmpty(), containerContinuation(flat))
            val sections = listOf(section).filter { it.items.isNotEmpty() || it.continuation != null }
            return RawHome(emptyList(), sections, null)
        }
        val list = body.obj("sectionListContinuation") ?: findShallow(body, sectionLists).firstOrNull()?.second
        return list?.let(::homeList) ?: RawHome(emptyList(), emptyList(), null)
    }

    /** First `tabRenderer` of `tvSecondaryNavRenderer.sections[0].tvSecondaryNavSectionRenderer.tabs[]`. */
    private fun firstTab(browse: JsonElement): JsonObject? =
        browse.obj("content")?.obj("tvSecondaryNavRenderer")?.arr("sections")?.firstOrNull()
            .obj("tvSecondaryNavSectionRenderer")?.arr("tabs").orEmpty()
            .firstNotNullOfOrNull { it.obj("tabRenderer") }

    private fun homeList(list: JsonObject): RawHome {
        val chips = mutableListOf<RawChip>()
        val sections = children(list).mapNotNull { it.obj("shelfRenderer") }.mapNotNull { shelf ->
            val header = shelf.obj("headerRenderer")
            val shelfChips = chips(header)
            chips += shelfChips
            if (shelf.str("tvhtml5ShelfRendererType") == SHORTS_SHELF) return@mapNotNull null
            val content = shelf["content"]
            val items = shelfEntries(content) ?: return@mapNotNull null
            val title = listOf(
                header.obj("shelfHeaderRenderer").obj("avatarLockup").obj("avatarLockupRenderer").obj("title"),
                header.obj("shelfHeaderRenderer").obj("title"),
                shelf.obj("title"),
            ).firstNotNullOfOrNull { it.text()?.takeIf(String::isNotBlank) }
            RawSection(title, items, continuation(content, shelfContainers)).takeIf {
                it.items.isNotEmpty() || (it.continuation != null && shelfChips.isEmpty())
            }
        }
        return RawHome(chips, sections, containerContinuation(list))
    }

    /** Entries of a shelf; `null` when the shelf has tiles and all of them are Shorts (the shelf is dropped). */
    private fun shelfEntries(content: JsonElement?): List<FeedEntry>? {
        val all = tiles(content)
        if (all.isNotEmpty() && all.all(::isShorts)) return null
        return all.mapNotNull(::entry)
    }

    private fun chips(header: JsonObject?): List<RawChip> =
        header.obj("chipCloudRenderer").arr("chips").orEmpty().mapNotNull { it.obj("chipCloudChipRenderer") }
            .mapNotNull { chip ->
                val title = chip.obj("text").text()?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                val content = chip["content"]
                val token = findAll(content, "reloadContinuationData").firstNotNullOfOrNull { it.str("continuation") }
                    ?: findAll(content, "nextContinuationData").firstNotNullOfOrNull { it.str("continuation") }
                    ?: return@mapNotNull null
                RawChip(title, token)
            }

    // ---- Other endpoints

    fun saveTargets(root: JsonObject): List<PlaylistMembership> {
        val renderer = findFirst(root, "addToPlaylistRenderer") ?: throw MalformedResponseException()
        return renderer.arr("playlists").orEmpty().mapNotNull { it.obj("playlistAddToOptionRenderer") }.mapNotNull {
            val id = it.str("playlistId")?.let(PlaylistId::parseOrNull)
                ?: return@mapNotNull dropped("playlistAddToOptionRenderer")
            val playlist = Playlist(id, it.obj("title").text().orEmpty(), owner = null, videoCount = null)
            PlaylistMembership(playlist, it.str("containsSelectedVideos") == "ALL")
        }
    }

    /** `null` when the response has content but no metadata for the video (deleted/missing video). */
    fun videoState(root: JsonObject): RawVideoState? {
        if (root["contents"] == null) throw MalformedResponseException()
        val skip = setOf(TILE)
        val metadata = findFirst(root, "videoMetadataRenderer", skip) ?: return null
        val owner = findFirst(metadata, "videoOwnerRenderer")
        val channel = owner.obj("navigationEndpoint")?.obj("browseEndpoint")?.str("browseId")
            ?.let(ChannelId::parseOrNull)
        val subscribed = findFirst(metadata, "subscribeButtonRenderer").bool("subscribed")
        val rating = when (findFirst(root, "likeButtonRenderer", skip).str("likeStatus")) {
            "LIKE" -> Rating.Like
            "DISLIKE" -> Rating.Dislike
            else -> Rating.None
        }
        val watchLater = findAll(root, "toggleButtonRenderer", skip).firstOrNull { toggle ->
            findAll(toggle, "playlistEditEndpoint").any { it.str("playlistId") == WATCH_LATER }
        }?.bool("isToggled")
        val progress = findFirst(root, "thumbnailOverlayResumePlaybackRenderer", skip)?.let { progress(it, null) }
        return RawVideoState(rating, channel, subscribed?.takeIf { channel != null }, watchLater, progress)
    }

    /** `null` when the response has no tracking URLs. */
    @Suppress("ReturnCount")
    fun playbackTracking(root: JsonObject): PlaybackTracking? {
        val tracking = root.obj("playbackTracking") ?: return null
        val playback = tracking.obj("videostatsPlaybackUrl").str("baseUrl") ?: return null
        val watchtime = tracking.obj("videostatsWatchtimeUrl").str("baseUrl") ?: return null
        val length = root.obj("videoDetails").str("lengthSeconds")?.toLongOrNull()?.takeIf { it > 0 }?.seconds
        return PlaybackTracking(playback, watchtime, length)
    }

    /** `playabilityStatus` asks the account to prove it is not a bot (PoToken required, §7 decision 8). */
    fun isBotCheck(root: JsonObject): Boolean {
        val status = root.obj("playabilityStatus") ?: return false
        val reason = status.str("reason").orEmpty() + " " + status.obj("errorScreen").toString()
        return status.str("status") == "LOGIN_REQUIRED" && BotCheckReason.containsMatchIn(reason)
    }

    // ---- Tiles

    private fun tiles(root: JsonElement?): List<JsonObject> = findAll(root, TILE, ::isAdKey)

    private fun isShorts(tile: JsonObject): Boolean =
        tile.str("contentType") == SHORTS_TILE || tile.obj("onSelectCommand").obj("reelWatchEndpoint") != null

    private fun entry(tile: JsonObject): FeedEntry? {
        val select = tile.obj("onSelectCommand")
        val browseId = select.obj("browseEndpoint").str("browseId")
        return when {
            isShorts(tile) -> null
            tile.str("contentType") == "TILE_CONTENT_TYPE_VIDEO" || select.obj("watchEndpoint") != null -> video(tile)
            tile.str("contentType") == "TILE_CONTENT_TYPE_PLAYLIST" || browseId?.startsWith("VL") == true ->
                playlist(tile)?.let { FeedEntry(ContentItem.PlaylistItem(it)) }
            tile.str("contentType") == "TILE_CONTENT_TYPE_CHANNEL" || browseId?.startsWith("UC") == true ->
                channel(tile)?.let { FeedEntry(ContentItem.ChannelItem(it, description = null, videoCount = null)) }
            else -> dropped(TILE)
        }
    }

    @Suppress("ReturnCount")
    private fun video(tile: JsonObject): FeedEntry? {
        val watch = tile.obj("onSelectCommand").obj("watchEndpoint")
        val id = (tile.str("contentId") ?: watch.str("videoId"))?.let(VideoId::parseOrNull) ?: return dropped(TILE)
        val channel = channelRef(tile)
        val header = tile.obj("header").obj("tileHeaderRenderer")
        val overlays = header.arr("thumbnailOverlays").orEmpty()
        val time = overlays.firstNotNullOfOrNull { it.obj("thumbnailOverlayTimeStatusRenderer") }
        val isLive = time.str("style") == "LIVE"
        val video = Video(
            id = id,
            title = title(tile).orEmpty(),
            channel = channel,
            duration = if (isLive) null else time.obj("text").text()?.let(::parseDuration),
            viewCount = lineTexts(tile).firstNotNullOfOrNull(::parseViews),
            publishedAt = null,
            thumbnails = thumbnails(header.obj("thumbnail")),
            isLive = isLive,
            publishedText = publishedText(tile),
        )
        val resume = overlays.firstNotNullOfOrNull { it.obj("thumbnailOverlayResumePlaybackRenderer") }
        val position = watch.number("startTimeSeconds")?.takeIf { it > 0 }?.seconds
        return FeedEntry(ContentItem.VideoItem(video), resume?.let { progress(it, position) })
    }

    private fun playlist(tile: JsonObject): Playlist? {
        val raw = tile.str("contentId")
            ?: tile.obj("onSelectCommand").obj("browseEndpoint").str("browseId")?.removePrefix("VL")
        val id = raw?.let(PlaylistId::parseOrNull) ?: return dropped(TILE)
        val header = tile.obj("header").obj("tileHeaderRenderer")
        val count = findAll(header, "thumbnailOverlayBottomPanelRenderer").firstNotNullOfOrNull {
            it.obj("text").text()?.let(::firstInteger)
        }
        return Playlist(id, title(tile).orEmpty(), linkedChannel(tile), count, thumbnails(header.obj("thumbnail")))
    }

    private fun channel(tile: JsonObject): Channel? {
        val id = (tile.str("contentId") ?: tile.obj("onSelectCommand").obj("browseEndpoint").str("browseId"))
            ?.let(ChannelId::parseOrNull) ?: return dropped(TILE)
        val header = tile.obj("header").obj("tileHeaderRenderer")
        return Channel(id, title(tile).orEmpty(), thumbnails(header.obj("thumbnail")), subscriberCount = null)
    }

    private fun title(tile: JsonObject): String? = tile.obj("metadata").obj("tileMetadataRenderer").obj("title").text()

    private fun lineItems(tile: JsonObject): List<JsonObject> =
        tile.obj("metadata").obj("tileMetadataRenderer").arr("lines").orEmpty()
            .flatMap { it.obj("lineRenderer").arr("items").orEmpty() }
            .mapNotNull { it.obj("lineItemRenderer") }

    private fun lineTexts(tile: JsonObject): List<String> = lineItems(tile).mapNotNull { it.obj("text").text() }

    /**
     * The tile's publish date as the server localized it for `hl` ("3 дня назад", "3 days ago"; cards-and-rows-restyle
     * §3.2). The lines after the channel line read `[badge]*, views, "•", date`: the date is the text after the last
     * `•` (a separate item, or inside one text). Without a `•` the parts cannot be told apart reliably (a lone item is
     * the views), so there is no date. Not parsed: shown as is.
     */
    private fun publishedText(tile: JsonObject): String? {
        val texts = tile.obj("metadata").obj("tileMetadataRenderer").arr("lines").orEmpty().drop(1)
            .flatMap { it.obj("lineRenderer").arr("items").orEmpty() }
            .mapNotNull { it.obj("lineItemRenderer").obj("text").text()?.trim() }
            .filter { it.isNotEmpty() }
        val bullet = texts.indexOfLast { it == SEPARATOR }
        val date = if (bullet >= 0) {
            texts.drop(bullet + 1).joinToString(" ")
        } else {
            texts.lastOrNull { SEPARATOR in it }?.substringAfterLast(SEPARATOR).orEmpty()
        }
        return date.trim().ifEmpty { null }
    }

    /**
     * Channel of a video/playlist tile: a metadata run linking to a channel, else the "Go to channel" entry of the
     * `menu`, else of the long-press menu (`onLongPressCommand`, the 2025 TV home). The name is the first line text.
     * Without any of them (the 2026 TV home: the long-press opens an engagement panel) the channel has no ID.
     */
    private fun channelRef(tile: JsonObject): ChannelRef =
        linkedChannel(tile) ?: ChannelRef(null, lineTexts(tile).firstOrNull().orEmpty())

    @Suppress("ReturnCount")
    private fun linkedChannel(tile: JsonObject): ChannelRef? {
        val runs = lineItems(tile).flatMap { it.obj("text").arr("runs").orEmpty() }
        runs.firstNotNullOfOrNull { run ->
            run.obj("navigationEndpoint").obj("browseEndpoint").str("browseId")?.let(ChannelId::parseOrNull)
                ?.let { ChannelRef(it, run.str("text").orEmpty()) }
        }?.let { return it }
        val fromMenu = findAll(tile["menu"], "browseEndpoint").firstNotNullOfOrNull {
            it.str("browseId")?.let(ChannelId::parseOrNull)
        } ?: findAll(tile["onLongPressCommand"], "menuNavigationItemRenderer").firstNotNullOfOrNull {
            it.obj("navigationEndpoint").obj("browseEndpoint").str("browseId")
                ?.takeIf { id -> id.startsWith("UC") }?.let(ChannelId::parseOrNull)
        } ?: return null
        return ChannelRef(fromMenu, lineTexts(tile).firstOrNull().orEmpty())
    }

    /**
     * The tile's remove-from-history token (continue-watching §3.2): the feedback tokens of the menu items identified
     * as the remove action, in `menu`, then in `onLongPressCommand`. Exactly one distinct valid token, else null (fails
     * closed: a wrong token must never be sent). Logs name the renderer type only.
     */
    @Suppress("ReturnCount")
    private fun removalToken(tile: JsonObject): String? {
        val items = tile.obj("menu").obj("menuRenderer").arr("items").orEmpty() +
            tile.obj("onLongPressCommand").obj("showMenuCommand").obj("menu").obj("menuRenderer").arr("items").orEmpty()
        val tokens = items.mapNotNull { it.obj("menuServiceItemRenderer") }.mapNotNull { item ->
            val feedback = item.obj("serviceEndpoint").obj("feedbackEndpoint") ?: return@mapNotNull null
            val icon = item.obj("icon").str("iconType")
            val identified = if (icon != null) {
                icon in HistoryRemovalIcons
            } else {
                feedback.obj("uiActions").bool("hideEnclosingContainer") == true
            }
            if (identified) feedback.str("feedbackToken") else null
        }.distinct()
        if (tokens.size != 1) {
            if (tokens.size > 1) Log.d(TAG) { "No history removal for $TILE: ${tokens.size} candidates" }
            return null
        }
        return tokens.single().takeIf(HistoryRemovals::isValidToken).also {
            if (it == null) Log.d(TAG) { "No history removal for $TILE: invalid token" }
        }
    }

    private fun progress(overlay: JsonObject, position: Duration?): WatchProgress? {
        val percent = overlay.number("percentDurationWatched") ?: return null
        return WatchProgress((percent / PERCENT).toFloat().coerceIn(0f, 1f), position)
    }

    /** `//` URLs get `https:`; any other non-https URL is dropped. */
    private fun thumbnails(container: JsonObject?): List<Thumbnail> =
        container.arr("thumbnails").orEmpty().mapNotNull { thumb ->
            val raw = thumb.str("url") ?: return@mapNotNull null
            val url = if (raw.startsWith("//")) "https:$raw" else raw
            if (!url.startsWith("https://")) return@mapNotNull null
            Thumbnail(url, thumb.number("width")?.toInt() ?: 0, thumb.number("height")?.toInt() ?: 0)
        }

    // ---- Continuations

    /** First continuation, in breadth-first order, of a container whose key is in [containers]. */
    private fun continuation(root: JsonElement?, containers: Set<String>): String? =
        findShallow(root, containers).firstNotNullOfOrNull { (_, container) -> containerContinuation(container) }

    private fun containerContinuation(container: JsonObject): String? =
        container.arr("continuations").orEmpty().firstNotNullOfOrNull {
            it.obj("nextContinuationData").str("continuation")
        } ?: children(container).lastOrNull()?.obj("continuationItemRenderer")
            ?.obj("continuationEndpoint")?.obj("continuationCommand")?.str("token")

    private fun children(container: JsonObject): List<JsonElement> =
        (container.arr("items") ?: container.arr("contents") ?: container.arr("continuationItems")).orEmpty()

    // ---- Values

    /** "1:02:03" / "4:05"; anything else → null. */
    private fun parseDuration(text: String): Duration? {
        val parts = text.trim().split(':').map { it.toIntOrNull() ?: return null }
        return when (parts.size) {
            MINUTES_SECONDS -> parts[0].minutes + parts[1].seconds
            HOURS_MINUTES_SECONDS -> parts[0].hours + parts[1].minutes + parts[2].seconds
            else -> null
        }
    }

    /** Only an exact count ("1,234 views"); abbreviated or localized counts become null. */
    private fun parseViews(text: String): Long? =
        ExactViews.matchEntire(text.trim())?.groupValues?.get(1)?.filter(Char::isDigit)?.toLongOrNull()

    private fun firstInteger(text: String): Int? =
        FirstInteger.find(text)?.value?.filter(Char::isDigit)?.toIntOrNull()

    private fun <T> dropped(renderer: String): T? {
        Log.d(TAG) { "Dropped $renderer without a valid ID" }
        return null
    }

    const val WATCH_LATER = "WL"

    /**
     * Icons of the remove-from-history menu entry (continue-watching §3.2, §7 decision 10); updated only from recorded
     * responses. The real TV `FEhistory` entry has no icon: then the entry counts only when its feedback endpoint
     * hides the item (`uiActions.hideEnclosingContainer`).
     */
    val HistoryRemovalIcons: Set<String> = setOf("DELETE", "REMOVE")
    private const val PERCENT = 100.0
    private const val SEPARATOR = "•"
    private const val MINUTES_SECONDS = 2
    private const val HOURS_MINUTES_SECONDS = 3
    private val ExactViews = Regex("""([\d,]+) views?""", RegexOption.IGNORE_CASE)
    private val FirstInteger = Regex("""\d[\d,]*""")
    private val BotCheckReason = Regex("not a bot", RegexOption.IGNORE_CASE)
}
