package tv.telvy.feature.search.external

import tv.telvy.core.model.VideoId
import tv.telvy.feature.search.normalizeQuery

/**
 * Platform-neutral view of an incoming intent (voice-search §3.5), built by `ExternalSearchActivity` from only
 * `intent.action`, `getStringExtra(SearchManager.QUERY)` and `intent.dataString`.
 */
public data class ExternalSearchInput(val action: String?, val query: String?, val dataUri: String?) {
    // The query and the URI are external input (possibly typed by the user): never in logs through toString().
    override fun toString(): String =
        "ExternalSearchInput(action=$action, query=${query?.length}, dataUri=${dataUri != null})"
}

/** A validated external request: a search or a video details screen, nothing else (voice-search §1). */
public sealed interface ExternalRequest {
    /** Normalised with the Search rules, 1..200 chars. */
    public data class Search(val query: String) : ExternalRequest {
        override fun toString(): String = "Search(length=${query.length})"
    }

    /** Opens the details screen ([tv.telvy.core.navigation.VideoRoute]), never the player. */
    public data class OpenVideo(val videoId: VideoId) : ExternalRequest {
        override fun toString(): String = "OpenVideo"
    }
}

/** Strict validation of the two inputs `ExternalSearchActivity` accepts (voice-search §3.5, AC-15, AC-16). */
public object ExternalSearchParser {
    public const val VIDEO_URI_PREFIX: String = "telvy://video/"

    private const val ACTION_SEARCH = "android.intent.action.SEARCH"
    private const val ACTION_VIEW = "android.intent.action.VIEW"

    /** null = ignore the intent (MainActivity is still brought to front on its start destination / current state). */
    public fun parse(input: ExternalSearchInput): ExternalRequest? = when (input.action) {
        ACTION_SEARCH -> input.query?.let(::normalizeQuery)?.takeIf { it.isNotEmpty() }?.let(ExternalRequest::Search)
        ACTION_VIEW -> input.dataUri?.let(::videoIdOf)?.let(ExternalRequest::OpenVideo)
        else -> null
    }

    /**
     * Exactly `telvy://video/<id>`: lower-case scheme and host, one path segment that is a valid [VideoId], and
     * nothing else. Any `/`, `?`, `#`, `@` or `:` after the prefix fails the [VideoId] pattern; user info or a port
     * before the path fails the prefix.
     */
    private fun videoIdOf(uri: String): VideoId? =
        if (uri.startsWith(VIDEO_URI_PREFIX)) VideoId.parseOrNull(uri.substring(VIDEO_URI_PREFIX.length)) else null
}
