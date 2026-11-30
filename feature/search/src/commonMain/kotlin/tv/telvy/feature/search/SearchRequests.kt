package tv.telvy.feature.search

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * App-scoped, in-memory hand-off of search requests from outside the Search screen (remote key, external entry;
 * voice-search §3.2). Single slot: a newer request replaces an unconsumed one. Nothing is persisted.
 */
public class SearchRequests {
    private val slot = MutableStateFlow<SearchRequest?>(null)

    public val pending: StateFlow<SearchRequest?> = slot.asStateFlow()

    public fun post(request: SearchRequest) {
        slot.value = request
    }

    /** Compare-and-clear: a newer request posted meanwhile stays pending. */
    public fun consume(request: SearchRequest) {
        slot.compareAndSet(request, null)
    }
}

public sealed interface SearchRequest {
    /** Remote search/voice key or `onSearchRequested()`: open Search and start voice input. */
    public data object StartVoice : SearchRequest

    /** From ExternalSearchActivity. Already normalised. Submitted without writing history (§7 decision 4). */
    public data class ExternalQuery(val query: String) : SearchRequest {
        override fun toString(): String = "ExternalQuery(length=${query.length})"
    }
}
