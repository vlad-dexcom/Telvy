package tv.telvy.data.youtube.newpipe

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.ListInfo
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.StreamingService
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabs
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.kiosk.KioskInfo
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.PlaylistId
import tv.telvy.core.model.VideoId
import tv.telvy.data.youtube.api.ChannelTab
import tv.telvy.data.youtube.api.SearchFilter
import tv.telvy.data.youtube.api.VideoDetails

internal data class ItemsPage<out T>(val items: List<T>, val next: Page?)

internal data class SearchPage(
    val items: List<InfoItem>,
    val next: Page?,
    val suggestion: String?,
    val isCorrected: Boolean,
)

internal data class ChannelData(val info: ChannelInfo, val handle: String?)

/**
 * The blocking NewPipe calls the source makes, behind an interface so error mapping, caching and threading can be
 * tested with a fake. Implementations may block and throw; the source runs them in `runInterruptible(io)`.
 */
internal interface NewPipeGateway {
    fun search(query: String, filter: SearchFilter, page: Page?): SearchPage

    fun suggestions(query: String): List<String>

    /** Throws [UpcomingVideoException] for an upcoming premiere/live stream. */
    fun streamInfo(id: VideoId): StreamInfo

    fun channel(id: ChannelId): ChannelData

    fun channelTab(id: ChannelId, tab: ChannelTab, page: Page?): ItemsPage<InfoItem>

    fun playlist(id: PlaylistId): PlaylistInfo

    fun playlistItems(id: PlaylistId, page: Page): ItemsPage<StreamInfoItem>

    fun kiosk(kioskId: String, page: Page?): ItemsPage<StreamInfoItem>

    fun setLocale(languageTag: String, country: String)

    /** User-Agent required by visionOS streaming URLs, for the current localization. */
    fun visionOsUserAgent(): String
}

/** [NewPipeGateway] on NewPipe's YouTube service (process-global NewPipe state installed by the factory). */
@Suppress("TooManyFunctions") // one per NewPipeGateway method
internal class DefaultNewPipeGateway(private val downloader: TappingDownloader) : NewPipeGateway {
    private val service: StreamingService get() = ServiceList.YouTube

    override fun search(query: String, filter: SearchFilter, page: Page?): SearchPage {
        val handler = service.searchQHFactory.fromQuery(query, listOf(filter.contentFilter), "")
        if (page != null) {
            val more = SearchInfo.getMoreItems(service, handler, page)
            return SearchPage(more.items, more.nextPage, null, false)
        }
        val info = SearchInfo.getInfo(service, handler).throwIfEmptyWithErrors()
        return SearchPage(info.relatedItems, info.nextPage, info.searchSuggestion, info.isCorrectedSearch)
    }

    override fun suggestions(query: String): List<String> = service.suggestionExtractor.suggestionList(query)

    override fun streamInfo(id: VideoId): StreamInfo {
        var upcoming: VideoDetails? = null
        var firstPlayerSeen = false
        var ageGated = false
        return try {
            downloader.observing({ request, response ->
                if (request.url().contains("/youtubei/v1/player")) {
                    val body = response.responseBody()
                    if (upcoming == null) upcoming = UpcomingVideoParser.parse(body, id)
                    // The first player response is the visionOS one whose playability status NewPipe checks.
                    if (!firstPlayerSeen) ageGated = AgeGateParser.isAgeGated(body)
                    firstPlayerSeen = true
                }
            }) { StreamInfo.getInfo(service, videoUrl(id)) }
        } catch (e: ContentNotAvailableException) {
            throw upcoming?.let { UpcomingVideoException(it, e) }
                ?: e.takeIf { ageGated && it !is AgeRestrictedContentException }
                    ?.let { AgeRestrictedContentException("Age-restricted video requires sign-in", it) }
                ?: e
        }
    }

    override fun channel(id: ChannelId): ChannelData {
        var handle: String? = null
        val info = downloader.observing({ request, response ->
            if (handle == null && request.url().contains("/youtubei/v1/browse")) {
                handle = ChannelHandleParser.parse(response.responseBody())
            }
        }) { ChannelInfo.getInfo(service, channelUrl(id)) }
        return ChannelData(info, handle)
    }

    override fun channelTab(id: ChannelId, tab: ChannelTab, page: Page?): ItemsPage<InfoItem> {
        if (page != null) {
            val handler = service.channelTabLHFactory.fromQuery("channel/${id.value}", listOf(tab.newPipeName), "")
            val more = ChannelTabInfo.getMoreItems(service, handler, page)
            return ItemsPage(more.items, more.nextPage)
        }
        val handler: ListLinkHandler = ChannelInfo.getInfo(service, channelUrl(id)).tabs
            .firstOrNull { it.contentFilters.firstOrNull() == tab.newPipeName }
            ?: throw MissingChannelTabException(tab.name)
        val info = ChannelTabInfo.getInfo(service, handler).throwIfEmptyWithErrors()
        return ItemsPage(info.relatedItems, info.nextPage)
    }

    override fun playlist(id: PlaylistId): PlaylistInfo =
        PlaylistInfo.getInfo(service, playlistUrl(id)).throwIfEmptyWithErrors()

    override fun playlistItems(id: PlaylistId, page: Page): ItemsPage<StreamInfoItem> {
        val more = PlaylistInfo.getMoreItems(service, playlistUrl(id), page)
        return ItemsPage(more.items, more.nextPage)
    }

    override fun kiosk(kioskId: String, page: Page?): ItemsPage<StreamInfoItem> {
        val extractor = service.kioskList.getExtractorById(kioskId, page)
        if (page != null) {
            val more = KioskInfo.getMoreItems(service, extractor.url, page)
            return ItemsPage(more.items, more.nextPage)
        }
        extractor.fetchPage()
        val info = KioskInfo.getInfo(extractor).throwIfEmptyWithErrors()
        return ItemsPage(info.relatedItems, info.nextPage)
    }

    override fun setLocale(languageTag: String, country: String) {
        NewPipe.setupLocalization(localizationOf(languageTag), ContentCountry(country.uppercase()))
    }

    override fun visionOsUserAgent(): String =
        YoutubeParsingHelper.getVisionOsUserAgent(NewPipe.getPreferredLocalization())

    private fun <T : ListInfo<*>> T.throwIfEmptyWithErrors(): T {
        if (relatedItems.isEmpty() && errors.isNotEmpty()) throw errors.first()
        return this
    }
}

internal fun localizationOf(languageTag: String): Localization {
    val parts = languageTag.replace('_', '-').split('-')
    return Localization(parts[0].lowercase(), parts.getOrNull(1)?.uppercase())
}

internal fun videoUrl(id: VideoId): String = "https://www.youtube.com/watch?v=${id.value}"

internal fun channelUrl(id: ChannelId): String = "https://www.youtube.com/channel/${id.value}"

internal fun playlistUrl(id: PlaylistId): String = "https://www.youtube.com/playlist?list=${id.value}"

internal val SearchFilter.contentFilter: String
    get() = when (this) {
        SearchFilter.All -> YoutubeSearchQueryHandlerFactory.ALL
        SearchFilter.Videos -> YoutubeSearchQueryHandlerFactory.VIDEOS
        SearchFilter.Channels -> YoutubeSearchQueryHandlerFactory.CHANNELS
        SearchFilter.Playlists -> YoutubeSearchQueryHandlerFactory.PLAYLISTS
    }

internal val ChannelTab.newPipeName: String
    get() = when (this) {
        ChannelTab.Videos -> ChannelTabs.VIDEOS
        ChannelTab.Shorts -> ChannelTabs.SHORTS
        ChannelTab.Live -> ChannelTabs.LIVESTREAMS
        ChannelTab.Playlists -> ChannelTabs.PLAYLISTS
    }

/**
 * Whether a player response is YouTube's age gate. NewPipe v0.27.1 recognises only the old "inappropriate for some
 * users" wording and reports the current one (`LOGIN_REQUIRED` "Sign in to confirm your age") as a plain
 * ContentNotAvailableException, so the structured fields are checked instead of the localized reason.
 */
internal object AgeGateParser {
    private val AgeCheckStatuses = setOf("AGE_CHECK_REQUIRED", "AGE_VERIFICATION_REQUIRED")

    fun isAgeGated(body: String): Boolean = try {
        val status = (Json.parseToJsonElement(body) as? JsonObject)?.get("playabilityStatus") as? JsonObject
        val value = (status?.get("status") as? JsonPrimitive)?.takeIf { it.isString }?.content
        value in AgeCheckStatuses || (value == "LOGIN_REQUIRED" && status.containsKey("desktopLegacyAgeGateReason"))
    } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") e: RuntimeException) {
        false // not a JSON player response
    }
}

/** Reads the channel's `@handle` from a browse response NewPipe fetched (NewPipe does not expose it). */
internal object ChannelHandleParser {
    private val HANDLE = Regex("^@[\\p{L}\\p{N}._-]{1,100}$")

    fun parse(body: String): String? = try {
        val root = Json.parseToJsonElement(body)
        val vanity = root.path("metadata", "channelMetadataRenderer", "vanityChannelUrl")
        val fromVanity = vanity?.substringAfterLast('/')
        fromVanity?.takeIf(HANDLE::matches) ?: firstHandleText(root)
    } catch (@Suppress("TooGenericExceptionCaught", "SwallowedException") e: RuntimeException) {
        null // not a browse response with a handle
    }

    private fun JsonElement.path(vararg keys: String): String? {
        var current: JsonElement? = this
        for (key in keys) current = (current as? JsonObject)?.get(key)
        return (current as? JsonPrimitive)?.takeIf { it.isString }?.content
    }

    // pageHeaderViewModel → metadata rows: the first part of the first row is "@handle".
    private fun firstHandleText(root: JsonElement): String? {
        val queue = ArrayDeque(listOfNotNull((root as? JsonObject)?.get("header")))
        var visited = 0
        var handle: String? = null
        while (handle == null && queue.isNotEmpty() && visited < MAX_NODES) {
            visited++
            when (val node = queue.removeFirst()) {
                is JsonObject -> node.values.forEach(queue::addLast)
                is JsonArray -> node.forEach(queue::addLast)
                is JsonPrimitive -> if (node.isString && HANDLE.matches(node.content)) handle = node.content
            }
        }
        return handle
    }

    private const val MAX_NODES = 5_000
}
