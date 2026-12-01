package tv.telvy.feature.library

import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import tv.telvy.core.common.AppError
import tv.telvy.core.common.AppResult
import tv.telvy.core.model.Account
import tv.telvy.core.model.Channel
import tv.telvy.core.model.ChannelId
import tv.telvy.core.model.ChannelRef
import tv.telvy.core.model.Video
import tv.telvy.core.model.VideoId
import tv.telvy.core.settings.SettingKey
import tv.telvy.core.settings.Settings
import tv.telvy.data.auth.AccountStatus
import tv.telvy.data.auth.AuthAccount
import tv.telvy.data.auth.AuthLoadState
import tv.telvy.data.auth.AuthRepository
import tv.telvy.data.auth.DeviceFlowState
import tv.telvy.data.youtube.api.ContentItem
import tv.telvy.data.youtube.api.FeedEntry
import tv.telvy.data.youtube.api.Page
import tv.telvy.data.youtube.api.PageToken
import tv.telvy.data.youtube.api.WatchProgress
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

// Fixture data: every value below is checked to never reach a log (AC-20).
const val EmailA = "jane.private@example.com"
const val EmailB = "john.private@example.com"
val accountA = Account("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", "Jane Fixture", EmailA, emptyList())
val accountB = Account("bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", "John Fixture", EmailB, emptyList())
const val Continuation = "continuation-secret-XYZ"

val fixtureChannel = ChannelRef(ChannelId("UCfixturefixturefixture1"), "Fixture Channel Name")

fun videoId(n: Int, prefix: String = "v"): VideoId = VideoId(prefix + n.toString().padStart(11 - prefix.length, '0'))

fun video(n: Int, prefix: String = "v", duration: Duration? = 600.seconds) = Video(
    id = videoId(n, prefix),
    title = "Fixture title $prefix$n",
    channel = fixtureChannel,
    duration = duration,
    viewCount = 1,
    publishedAt = null,
    thumbnails = emptyList(),
    isLive = false,
)

fun entry(n: Int, prefix: String = "v", progress: Float? = null) =
    FeedEntry(ContentItem.VideoItem(video(n, prefix)), progress?.let { WatchProgress(it) })

fun feedPage(range: IntRange, prefix: String, next: String? = null): AppResult<Page<FeedEntry>> =
    AppResult.Success(Page(range.map { entry(it, prefix) }, next?.let(::PageToken)))

fun channel(n: Int) = Channel(ChannelId("UCchannel${n.toString().padStart(15, '0')}"), "Channel $n", emptyList(), 10)

fun channelPage(range: IntRange, next: String? = null): AppResult<Page<Channel>> =
    AppResult.Success(Page(range.map(::channel), next?.let(::PageToken)))

/** An AuthRepository whose load state and accounts are set by the test; switch/sign-out behave like the real one. */
class TestAuthRepository(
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
        active: Account? = null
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

class FakeSettings : Settings {
    private val values = MutableStateFlow<Map<String, Any?>>(emptyMap())

    @Suppress("UNCHECKED_CAST")
    override fun <T> observe(key: SettingKey<T>): Flow<T> =
        values.map { if (key.name in it) it[key.name] as T else key.default }

    @Suppress("UNCHECKED_CAST")
    override suspend fun <T> get(key: SettingKey<T>): T =
        values.value.let { if (key.name in it) it[key.name] as T else key.default }

    override suspend fun <T> set(key: SettingKey<T>, value: T) {
        values.value += key.name to value
    }

    override suspend fun reset(key: SettingKey<*>) {
        values.value -= key.name
    }
}

/** In-memory [LocalWatchHistory]; [reads] counts every observe/get call. */
class FakeLocalWatchHistory(private val now: () -> Instant = { Instant.fromEpochMilliseconds(0) }) : LocalWatchHistory {
    val rows = MutableStateFlow<Map<Pair<HistoryOwner, VideoId>, LocalWatchEntry>>(emptyMap())
    var reads = 0
    val writes = mutableListOf<Pair<HistoryOwner, LocalWatchEntry>>()
    var clears = 0

    fun of(owner: HistoryOwner): List<LocalWatchEntry> =
        rows.value.filterKeys { it.first == owner }.values.sortedByDescending { it.updatedAt }

    override fun observe(owner: HistoryOwner, limit: Int): Flow<List<LocalWatchEntry>> {
        reads++
        return rows.map { _ -> of(owner).take(limit) }
    }

    override suspend fun get(owner: HistoryOwner, video: VideoId): LocalWatchEntry? {
        reads++
        return rows.value[owner to video]
    }

    override suspend fun put(owner: HistoryOwner, entry: LocalWatchEntry) {
        writes += owner to entry
        rows.value += (owner to entry.video) to entry.copy(updatedAt = now())
    }

    override suspend fun clear(owner: HistoryOwner) {
        clears++
        rows.value = rows.value.filterKeys { it.first != owner }
    }

    override suspend fun remove(owner: HistoryOwner, video: VideoId) {
        rows.value -= owner to video
    }

    override suspend fun retainAccounts(owners: Set<HistoryOwner>) {
        rows.value = rows.value.filterKeys { it.first == HistoryOwner.Guest || it.first in owners }
    }
}

fun localEntry(n: Int, position: Duration, duration: Duration? = 600.seconds, prefix: String = "v") = LocalWatchEntry(
    video = videoId(n, prefix),
    title = "Fixture title $prefix$n",
    channel = fixtureChannel,
    position = position,
    duration = duration,
    updatedAt = Instant.fromEpochMilliseconds(n.toLong()),
)

/**
 * A StateFlow whose [value] is current but whose collectors see each value [lag] later: deterministic stand-in for a
 * combine() upstream collector that runs behind on another thread.
 */
@OptIn(ExperimentalForInheritanceCoroutinesApi::class)
class LaggingStateFlow<T>(private val source: StateFlow<T>, private val lag: Duration = 1.seconds) : StateFlow<T> {
    override val value: T get() = source.value
    override val replayCache: List<T> get() = source.replayCache

    override suspend fun collect(collector: FlowCollector<T>): Nothing = source.collect {
        delay(lag)
        collector.emit(it)
    }
}

/** [base] with lagging [accounts] and [activeAccount] collectors; its load state is delivered at once. */
fun laggingAccounts(base: TestAuthRepository): AuthRepository = object : AuthRepository by base {
    override val accounts: StateFlow<List<AuthAccount>> = LaggingStateFlow(base.accounts)
    override val activeAccount: StateFlow<Account?> = LaggingStateFlow(base.activeAccount)
}
