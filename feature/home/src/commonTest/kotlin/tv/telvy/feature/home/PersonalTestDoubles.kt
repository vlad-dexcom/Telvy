package tv.telvy.feature.home

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.model.Account
import tv.telvy.core.model.Channel
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.Playlist
import tv.telvy.core.model.PlaylistId
import tv.telvy.data.auth.AccountStatus
import tv.telvy.data.auth.AuthAccount
import tv.telvy.data.auth.AuthLoadState
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.auth.DeviceFlowState
import tv.telvy.data.youtube.api.AuthenticatedYouTube
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.FeedChip
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.FeedSection
import tv.telvy.data.youtube.api.HomeFeed
import tv.telvy.data.youtube.api.HomeTopic
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.WatchProgress
import tv.telvy.data.youtube.testing.FakeAuthenticatedYouTube

// Fixture data: every value below is checked to never reach a log or toString() (AC-26).
internal const val EmailA = "jane.private@example.com"
internal const val EmailB = "john.private@example.com"
internal val accountA = Account("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "Jane Fixture", EmailA, emptyList())
internal val accountB = Account("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", "John Fixture", EmailB, emptyList())
internal const val SecretToken = "continuation-secret-XYZ"

internal fun entry(n: Int, prefix: String, progress: Float? = null) =
    FeedEntry(ContentItem.VideoItem(video(n, prefix)), progress?.let { WatchProgress(it) })

internal fun shelf(title: String?, range: IntRange, prefix: String, next: String? = null) =
    FeedSection(title, range.map { entry(it, prefix) }, next?.let(::PageToken))

internal fun feed(
    vararg sections: FeedSection,
    chips: List<FeedChip> = emptyList(),
    next: String? = null,
): AppResult<HomeFeed> = AppResult.Success(HomeFeed(chips, sections.toList(), next?.let(::PageToken)))

internal fun failure(error: AppError): AppResult<HomeFeed> = AppResult.Failure(error)

internal fun chip(title: String, token: String = "$SecretToken-$title") = FeedChip(title, PageToken(token))

internal val fixtureChannel = Channel(ChannelId("UCfixturechannelfixture1"), "Fixture Channel Name", emptyList(), 10)
internal val fixturePlaylist = Playlist(
    PlaylistId("PLfixtureplaylist"),
    "Fixture Playlist Title",
    null,
    3,
    emptyList(),
)

/** Titles, IDs and tokens of the fixtures used in a test; none may appear in a log entry or toString() (AC-26). */
internal fun HomeFeed.fixtureStrings(): List<String> = chips.flatMap { listOf(it.title, it.page.value) } +
    sections.flatMap { section ->
        listOfNotNull(section.title, section.next?.value) + section.items.flatMap { it.item.fixtureStrings() }
    } + listOfNotNull(next?.value)

private fun ContentItem.fixtureStrings(): List<String> = when (this) {
    is ContentItem.VideoItem -> listOf(video.title, video.id.value, video.channel.id?.value.orEmpty())
    is ContentItem.ChannelItem -> listOf(channel.name, channel.id.value)
    is ContentItem.PlaylistItem -> listOf(playlist.title, playlist.id.value)
}

/** An AuthRepository whose load state and accounts are set by the test (holdable at Loading). */
internal class TestAuthRepository(
    loadState: AuthLoadState = AuthLoadState.Loaded,
    accounts: List<Account> = emptyList(),
    active: Account? = null,
) : AuthRepository {
    override val accounts = MutableStateFlow(accounts.map { AuthAccount(it, AccountStatus.SignedIn) })
    override val activeAccount = MutableStateFlow(active)
    override val loadState = MutableStateFlow(loadState)

    /** Publishes like DefaultAuthRepository: accounts and active account first, then the load state. */
    fun finishLoading(
        state: AuthLoadState = AuthLoadState.Loaded,
        accounts: List<Account> = emptyList(),
        active: Account? = null,
    ) {
        this.accounts.value = accounts.map { AuthAccount(it, AccountStatus.SignedIn) }
        activeAccount.value = active
        loadState.value = state
    }

    override suspend fun isSecureStorageAvailable(): Boolean = loadState.value != AuthLoadState.StorageUnavailable

    override fun signIn(): Flow<DeviceFlowState> = emptyFlow()

    override suspend fun switchTo(accountId: String): AppResult<Unit> {
        val account = accounts.value.firstOrNull { it.account.id == accountId }?.account
            ?: return AppResult.Failure(AppError.Storage("Unknown account"))
        activeAccount.value = account
        return AppResult.Success(Unit)
    }

    override suspend fun switchToGuest() {
        activeAccount.value = null
    }

    override suspend fun signOut(accountId: String): AppResult<Unit> {
        accounts.value = accounts.value.filter { it.account.id != accountId }
        if (activeAccount.value?.id == accountId) activeAccount.value = null
        return AppResult.Success(Unit)
    }

    override fun toString(): String = "TestAuthRepository"
}

/**
 * Answers `homeFeed(ForYou)` per account that was active when the call started, and can hold each account's call on
 * its own gate, so a test can release A's call after switching to B (AC-17). Other calls go to [fake].
 */
internal class AccountBoundYouTube(
    private val auth: AuthRepository,
    private val fake: FakeAuthenticatedYouTube = FakeAuthenticatedYouTube(),
) : AuthenticatedYouTube by fake {
    val results = mutableMapOf<String, AppResult<HomeFeed>>()
    val gates = mutableMapOf<String, CompletableDeferred<Unit>>()
    val calls = mutableListOf<String>()

    override suspend fun homeFeed(topic: HomeTopic): AppResult<HomeFeed> {
        val account = auth.activeAccount.value?.id ?: "guest"
        calls += "homeFeed($topic) as ${account.take(1)}"
        gates[account]?.await()
        return results.getValue(account)
    }
}
