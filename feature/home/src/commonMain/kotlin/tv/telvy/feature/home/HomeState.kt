package tv.telvy.feature.home

import androidx.compose.runtime.Immutable
import tv.telvy.core.common.AppError
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.Video
import tv.telvy.core.ui.PagedList
import tv.telvy.core.ui.component.ChannelTarget
import tv.telvy.data.youtube.api.ContinueWatchingItem
import tv.telvy.data.youtube.api.FeedChip
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.HomeTopic
import tv.telvy.data.youtube.api.TrendingCategory

/** Unchanged public trending section (features-public §3.4). */
@Immutable
public data class HomeSection(val category: TrendingCategory, val items: PagedList<Video>)

/** A category chip of the personal Home (home-personalized §3.4). */
public sealed interface HomeChipUi {
    public data object ForYou : HomeChipUi

    public data class Server(val chip: FeedChip) : HomeChipUi {
        /** The chip title is account data (AC-26). */
        override fun toString(): String = "Server"
    }

    /** Music, Gaming, News, Sports. */
    public data class Topic(val topic: HomeTopic) : HomeChipUi
}

/** A personal row. [key] is unique within one feed generation (`"g<generation>:<index>"`). */
@Immutable
public data class PersonalRow(val key: String, val title: String?, val items: PagedList<FeedEntry>) {
    /** No title or item data (AC-26). */
    override fun toString(): String =
        "PersonalRow(key=$key, titled=${title != null}, items=${items.items.size}, loading=${items.isLoading}, " +
            "error=${items.error?.let { it::class.simpleName }}, endReached=${items.endReached})"
}

public data class PersonalHome(
    /** ForYou first, then server chips, then visible topics. */
    val chips: List<HomeChipUi>,
    val selected: HomeChipUi,
    val rows: List<PersonalRow>,
    /** First page or next vertical page in flight. */
    val rowsLoading: Boolean,
    /** Vertical paging error, or the selected chip's first-page error (Retry); never AuthRequired. */
    val rowsError: AppError?,
    val endReached: Boolean,
) {
    /** Counts and the selected chip kind only (AC-26). */
    override fun toString(): String =
        "PersonalHome(chips=${chips.size}, selected=$selected, rows=${rows.size}, " +
            "items=${rows.sumOf { it.items.items.size }}, rowsLoading=$rowsLoading, " +
            "rowsError=${rowsError?.let { it::class.simpleName }}, endReached=$endReached)"
}

public enum class HomeNotice {
    /** AuthRequired(ReauthRequired) / 401: "Sign in again to see your recommendations" + Sign in. */
    SignInAgain,

    /** Any other failure of the For-you first page (400, Parsing, Network, BotCheck, …): + Retry. */
    PersonalUnavailable,

    /** For-you first page has no usable section (e.g. history paused on YouTube): + Retry. */
    PersonalEmpty,
}

/** The Continue watching row (continue-watching §3.5). Never empty: without items the row is null (hidden). */
@Immutable
public data class ContinueWatchingRow(
    /** Stable for one identity: `"cw:i<identityGeneration>"` (focus restore never crosses identities). */
    val key: String,
    val items: List<ContinueWatchingItem>,
) {
    /** The key and the count only (AC-27). */
    override fun toString(): String = "ContinueWatchingRow(key=$key, items=${items.size})"
}

/** The confirm dialog of a removal (continue-watching §3.5). */
public data class RemovalPrompt(
    val item: ContinueWatchingItem,
    val signedIn: Boolean,
    val inProgress: Boolean = false,
    /** Set after a failed attempt; the dialog shows it and offers Try again. */
    val error: AppError? = null,
) {
    /** `inProgress`, the error type or `open`; never the item (AC-27). */
    override fun toString(): String = "RemovalPrompt(${state()})"

    internal fun state(): String = when {
        inProgress -> "inProgress"
        error != null -> error::class.simpleName ?: "error"
        else -> "open"
    }
}

public data class HomeUiState(
    /** True while waiting for auth (bounded); the screen shows TelvyLoading and nothing is requested. */
    val accountLoading: Boolean,
    /** Non-null while showing the account's feed. */
    val personal: PersonalHome?,
    /**
     * Public trending sections in [HomeViewModel.DefaultCategories] order; hidden categories (empty or broken) are
     * left out. Shown when [personal] is null (features-public §3.4).
     */
    val sections: List<HomeSection>,
    /** Shown above the public sections when a signed-in user's feed fell back to public Home. */
    val notice: HomeNotice?,
    /** Null while loading, on failure, or when there is nothing to continue: the row is not shown. */
    val continueWatching: ContinueWatchingRow? = null,
    val removalPrompt: RemovalPrompt? = null,
    /**
     * True once the Continue watching source has settled (`Ready` or `Failed`) for the current identity; initial focus
     * waits for it at most `RowSettleWait` (continue-watching §3.5 "Focus").
     */
    val continueWatchingSettled: Boolean = false,
    /** "Go to channel" of the open card menu (video-card-menu §3.3); its toString() is the state name only. */
    val channelTarget: ChannelTarget? = null,
    /** One-shot: open this channel now; consumed with [HomeViewModel.channelOpened]. */
    val channelToOpen: ChannelId? = null,
) {
    /** Counts, the selected chip kind, the notice and the removal state only (AC-26, continue-watching AC-27). */
    override fun toString(): String =
        "HomeUiState(accountLoading=$accountLoading, personal=$personal, " +
            "sections=${sections.map { "${it.category}:${it.items.items.size}" }}, notice=$notice, " +
            "continueWatching=${continueWatching?.items?.size ?: 0}, removalPrompt=${removalPrompt?.state()}, " +
            "channelTarget=$channelTarget, channelToOpen=${channelToOpen != null})"
}
