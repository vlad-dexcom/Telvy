# Spec: library

Task `library` from [`telvy-plan.md`](../../telvy-plan.md) §7. Depends on `features-public`
([spec](features-public.md)) and `innertube` ([spec](innertube.md)), and through them on `auth` ([spec](auth.md)),
`core-modules` ([spec](core-modules.md)), `designsystem` ([spec](designsystem.md)) and `app-shells`
([spec](app-shells.md)). Status: **accepted**. The user accepted all proposals; they are recorded in §7 as resolved decisions.

The task ships as **two implementation PRs** (§4.0). Every implementation PR must reference its `AC-n` IDs in test
names or KDoc and in its description.

## 1. Goal

Replace the app-shells Library placeholder (`LibraryRoute`) with the user's library. It must work the same on
Android TV, Android phones/tablets and Desktop:

| Section | Signed in | Signed out (guest) |
|---|---|---|
| **Subscriptions** | A row of subscribed channels (`subscribedChannels`), then the subscriptions feed (`subscriptionsFeed`), both paged | Sign-in prompt |
| **History** | Account watch history (`history`) with watched-progress bars | Local history from `watch_history` (this device, guest only), with **Clear history** |
| **Watch later** | `playlistEntries(PlaylistId("WL"))`, paged | Sign-in prompt |
| **Liked videos** | `playlistEntries(PlaylistId("LL"))`, paged | Sign-in prompt |

Resume: the player starts a video where the user stopped it. Every playback writes a local `watch_history` entry and,
when signed in, reports to the account's YouTube history through `WatchSession`. Both writes are gated by one
privacy setting (`RecordWatchHistory`).

This task also implements features-public §7 decision 8 ("`library` owns history and decides between local
`watch_history` and account history"). The decision, in short:

- **Shown history.** A signed-in user sees the **account** history, which is the same on every device. A guest sees
  the **local** history of guest playback on this device.
- **Resume position.** The local entry is used first, because it has exact seconds. Otherwise the account's
  watched fraction × duration is used (innertube §7 decision 10). A local entry before `MinResume` (a playback
  stopped right at its start) does not count, so it never hides the account's progress.
- **Local rows** are owned by an identity (guest, or a hash of the account ID). One identity never sees or resumes
  another identity's rows. Rows of an account are deleted when that account is signed out (§3.3), and so is the
  account's in-memory feed-tile progress in InnerTube (innertube §8 note 6).

Cross-cutting requirements are the same as features-public §1, and they are normative here:

- **Strings**: every user-visible text and `contentDescription` comes from `:core:resources` (en + ru).
  `HardcodedUiText` is active.
- **Focus**: D-pad focus only through the designsystem FocusSystem.
- **Adaptive layouts**: each layout reads `LocalAdaptiveInfo`. TV, phone and desktop layouts are defined in §3.6.
- **Dependency rule**: `:feature:library` main code depends only on `:core:*`, `:data:*-api` and `:player:api`
  (here: `:data:youtube-api`, `:data:auth-api`, and no player module). The rule is enforced by
  `verifyFeatureDependencies` and `verifyYouTubeApiIsolation`. Implementations (`:data:youtube-innertube`,
  `:data:auth`) are wired only in `:app:shared`.

## 2. Out of scope

- **Account actions on other screens**: like/dislike, subscribe/unsubscribe, "Save to…" and "Add to Watch later" on
  the video, channel and player screens. Neither features-public (§2) nor this task covers them; §7 decision 1 proposes a
  separate follow-up task.
- **Changing library lists**: removing items from Watch later or Liked videos, unsubscribing from the library, and
  removing single account-history items, clearing account history or pausing it (innertube §7 decisions 5–6).
  Library lists are read-only, except **Clear history** for the guest's local history. (Single-item removal from
  history was added for Home's Continue watching row by [continue-watching](continue-watching.md); Library History
  stays read-only Library video cards get an item menu with **Go to channel** only, by
  [video-card-menu](video-card-menu.md).)
- **User playlists** (`myPlaylists`). The public `PlaylistRoute` screen reads through `YouTubeSource` and cannot open
  private playlists, `WL` or `LL`, so account playlists need their own screen (§7 decision 2).
- **Playlist context for `WL`/`LL`**: there is no "Play all". Playing an item opens it without `playlistId`, because
  the features-public `PlaylistCursor` pages public playlists only (§7 decision 3).
- **Recommendations on Home when signed in** (`recommendations`). Home stays on `trending`; the personal Home is
  task `home-personalized` ([spec](home-personalized.md)).
- **The settings UI for `RecordWatchHistory`** (`settings-feature`). This task adds the key and honours it.
- **Account switching UI and the account menu** (`settings-feature`/`auth`, and the navigation account picker of
  `account-switcher`, [spec](account-switcher.md)). Library only reacts to `AuthRepository.activeAccount`.
- **Android TV Watch Next and home-screen channels** (plan §4, P2), and the remote-control "continue on TV" feature.
- **Shorts and live tabs**, comment history and the notifications inbox.
- Roborazzi/golden screenshots (designsystem §7 decision 2).

## 3. Public interfaces

Signatures are normative for names and semantics. Minor shape changes (extra default parameters, helpers) are
allowed if this spec is updated in the same PR. All code uses `explicitApi()`. `:feature:library` uses
`telvy.kmp.library` + `telvy.compose`, package `tv.telvy.feature.library`.

### 3.1 Playback-history contract (`:data:youtube-api`, additive, package `tv.telvy.data.youtube.api`)

The contract is consumed by `:feature:player-ui` and implemented by `:feature:library`. Both may depend only on api
modules, so it lives in `:data:youtube-api`, next to `WatchSession`. It is pure Kotlin with no new dependency, so
innertube AC-1 and `verifyYouTubeApiIsolation` still hold.

```kotlin
/** What the player knows about the item it plays; used for the local history row and the account session. */
public data class PlaybackSubject(
    val video: VideoId,
    val title: String,
    val channel: ChannelRef,
    val duration: Duration?,      // null or ≤ 0 = unknown
    val isLive: Boolean,
)

/**
 * Playback history for the active identity (guest or signed-in account). Implemented by `:feature:library`
 * (DefaultPlaybackHistory) and bound by `:app:shared`. Methods never throw, except CancellationException.
 */
public interface PlaybackHistory {
    /**
     * Where to resume [video], or null to start at 0. Live items and unknown durations → null. Bounded by
     * [ResumeLookupTimeout]: a slow or failing lookup gives null, never an error.
     */
    public suspend fun resumePosition(video: VideoId, duration: Duration?): Duration?

    /**
     * Starts recording one playback for the identity active now. The returned recording is fire-and-forget: its
     * calls never suspend and are processed in call order on the implementation's own scope, so finish() also
     * completes after the caller's scope (e.g. viewModelScope) is cancelled.
     */
    public fun startRecording(subject: PlaybackSubject): PlaybackRecording

    public companion object {
        public val ResumeLookupTimeout: Duration        // 1.5 s
        /** Resumes nothing and records nothing (default for player-ui tests and previews). */
        public val None: PlaybackHistory
    }
}

public interface PlaybackRecording {
    public fun onProgress(position: Duration, isPlaying: Boolean)
    public fun onSeek(from: Duration, to: Duration)
    /** Final position; later calls of any method are ignored. Idempotent. */
    public fun finish(position: Duration)

    public companion object {
        /** Records nothing (returned for live subjects; used by PlaybackHistory.None). */
        public val None: PlaybackRecording
    }
}
```

`PlaybackRecording.None` was added by PR-L1: both `PlaybackHistory.None` and `DefaultPlaybackHistory` (live
subjects) need a no-op recording, and one shared value avoids two copies. `PlaybackSubject.toString()` prints only
the duration and `isLive` (titles and IDs are never logged, §5 row 3.8).

`:data:youtube-testing` gains `FakePlaybackHistory` with a settable `resume: Map<VideoId, Duration>` and a list of
recorded `PlaybackEvent`s (`Started(subject)`, `Progress`, `Seek`, `Finish`), used by the player-ui tests. It also
lists the videos passed to `resumePosition` (`resumeLookups`), so player-ui can assert "no lookup" (AC-28).

### 3.2 Settings key (`:core:settings` `AppSettings`, additive)

| Key | Type, default | Read by |
|---|---|---|
| `RecordWatchHistory` (`"record_watch_history"`) | Boolean, `true` | `DefaultPlaybackHistory`: when false, `startRecording` returns a no-op recording. Nothing is written locally, and no `WatchSession` is started. Resume still reads the existing rows. |

innertube §7 decision 7 assigned this key to `settings-feature`. This task adds the key, because it is the first
consumer (§7 decision 4). `settings-feature` adds only the toggle. `core-modules.md` §3.5 is updated in the same PR.

### 3.3 Local watch history (`:core:database` migration + `:feature:library`)

`watch_history` has been unused so far (features-public §2). This task changes it with the SQLDelight migration
`1.sqm` (schema version 2; `verifyMigrations` stays on). The old table is dropped, because it never held data, and
recreated:

```sql
CREATE TABLE watch_history (
    owner TEXT NOT NULL,            -- "guest" or "acct:" + first 16 hex chars of SHA-256("wh:" + accountId)
    video_id TEXT NOT NULL,
    title TEXT NOT NULL,
    channel_id TEXT NOT NULL,
    channel_name TEXT NOT NULL,
    position_ms INTEGER NOT NULL,   -- = duration_ms once watched to the end (completed)
    duration_ms INTEGER NOT NULL,   -- 0 = unknown
    updated_at_ms INTEGER NOT NULL,
    PRIMARY KEY (owner, video_id)
);
CREATE INDEX watch_history_owner_updated ON watch_history(owner, updated_at_ms);
-- queries: upsert, selectOne(owner, video_id), selectRecent(owner, limit), deleteOwner(owner),
--          deleteOwnersExcept(owners), trimOwner(owner, keep)   -- keeps the newest `keep` rows of the owner
--          deleteOne(owner, video_id)                           -- continue-watching §3.3
```

`core-modules.md` §3.6 is updated in the same PR. The raw account ID is never stored (§5 row 3.9).

```kotlin
/** Opaque identity key of local rows. */
@JvmInline
public value class HistoryOwner internal constructor(public val key: String) {
    public companion object {
        public val Guest: HistoryOwner
        public fun account(accountId: String): HistoryOwner   // "acct:" + sha256("wh:" + id).hex.take(16)
    }
}

public data class LocalWatchEntry(
    val video: VideoId, val title: String, val channel: ChannelRef,
    val position: Duration, val duration: Duration?, val updatedAt: Instant,
) { public val isCompleted: Boolean }    // duration known and position ≥ duration

public interface LocalWatchHistory {
    /** Newest first, at most [limit]; rows with an invalid stored ID are skipped. */
    public fun observe(owner: HistoryOwner, limit: Int = 200): Flow<List<LocalWatchEntry>>
    public suspend fun get(owner: HistoryOwner, video: VideoId): LocalWatchEntry?
    /** Upserts with Clock.now() and trims the owner to MAX_ENTRIES_PER_OWNER. */
    public suspend fun put(owner: HistoryOwner, entry: LocalWatchEntry)
    public suspend fun clear(owner: HistoryOwner)
    /** Deletes the row of [video] for [owner] (added by continue-watching §3.3; query deleteOne). */
    public suspend fun remove(owner: HistoryOwner, video: VideoId)
    /** Deletes the rows of every owner except Guest and [owners]. */
    public suspend fun retainAccounts(owners: Set<HistoryOwner>)
    public companion object { public const val MAX_ENTRIES_PER_OWNER: Int = 500 }
}

/** SQLDelight implementation; all I/O on DispatcherProvider.io. */
public class DatabaseLocalWatchHistory(db: TelvyDatabase, clock: Clock, dispatchers: DispatcherProvider)
    : LocalWatchHistory
```

A local entry becomes a `FeedEntry` for the guest History section:
- `VideoItem(Video(id, title, channel, duration, viewCount = null, publishedAt = null, thumbnails, isLive = false))`;
- `progress = WatchProgress(position / duration, position)` when the duration is known.

The thumbnails are derived from the validated ID: `https://i.ytimg.com/vi/<id>/mqdefault.jpg` (320×180) and
`…/hqdefault.jpg` (480×360). These URLs pass `YouTubeImagePolicy`, and no other URL is stored.

### 3.4 `DefaultPlaybackHistory` (`:feature:library`)

```kotlin
public class DefaultPlaybackHistory(
    youtube: AuthenticatedYouTube,
    auth: AuthRepository,
    local: LocalWatchHistory,
    settings: Settings,
    clock: Clock,
    scope: CoroutineScope,            // the app scope (AppScope), not a ViewModel scope
) : PlaybackHistory {
    public companion object {
        public val LocalWriteInterval: Duration       // 10 s of playing time
        public val MinResume: Duration                 // 10 s
        public val CompletedMargin: Duration           // 20 s
        public const val COMPLETED_FRACTION: Float = 0.95f
    }
}
```

Normative behaviour:

1. **Identity.** Before `auth.loadState` leaves `Loading` (§3.9), `accounts` is empty and `activeAccount` is
   `null` even when an account is signed in. So the identity is never read while loading. Every identity snapshot
   first awaits `auth.loadState.first { it != Loading }`. Then
   `owner = activeAccount?.let { HistoryOwner.account(it.id) } ?: HistoryOwner.Guest`. With `StorageUnavailable`
   the identity is Guest, because no account can be active.
2. **Account purge.** On creation, the implementation collects `combine(auth.loadState, auth.accounts)` as a trigger
   only. On each emission it reads `auth.loadState.value` and then `auth.accounts.value` (under the lock it shares
   with local writes), and calls `local.retainAccounts(accounts.map { HistoryOwner.account(it.account.id) })` **only**
   when that load state is `Loaded`. *PR-L1 review fix:* the values carried by `combine` are not used, because on a
   multi-threaded scope `combine` can pair `Loaded` with a stale empty account list; `AuthSession` publishes the
   accounts before `Loaded`, so reading the load state first is safe.
   - It never purges while the state is `Loading`, where the initial `emptyList()` means "unknown", not "no
     accounts".
   - It never purges with `StorageUnavailable`: the keyring may be locked or missing only for this start, and the
     accounts still exist in it.
   - Signing an account out therefore deletes its local rows. `ReauthRequired` accounts are kept, because they are
     still listed.
   - A corrupted account index, which `DefaultAuthRepository` resets to no accounts and loads as `Loaded`, purges
     every account's rows. That is correct, because those accounts' credentials were deleted, so they are signed
     out.
3. **`resumePosition`**, the whole lookup inside `withTimeoutOrNull(ResumeLookupTimeout)`, including the wait for
   the loaded identity (step 1). If loading has not finished within the timeout, the result is null:
   - The result is null for a live item or an unknown duration.
   - If a local row exists for (owner, video) and it is completed or at `MinResume` or later, it decides alone. The
     result is its position if `MinResume ≤ position ≤ duration − CompletedMargin` and the row is not completed,
     else null. A row before `MinResume` is ignored: otherwise a playback that started at 0 (for example before
     the account's progress was available) and was stopped at once would hide the account's progress for good.
   - If there is no deciding local row and the user is signed in, the result comes from
     `youtube.videoState(video).progress`. Its position is `progress.position ?: fraction × duration`, and the same
     window applies. A fraction of at least `COMPLETED_FRACTION` gives null. The TV `next` response has no
     progress for the requested video itself, so `videoState` returns the progress that video's feed tile showed
     the same account (innertube §8).
   - Any `Failure` gives null. The error type is logged at `Debug`.
4. **`startRecording`.** If the subject is live, the call returns a no-op recording. Otherwise it returns a
   recording whose first queued step reads `RecordWatchHistory` and, when it is true, snapshots the identity
   (step 1) on `scope`. When it is false (or cannot be read), the queued calls are dropped: nothing is written
   locally and no `WatchSession` is started. Calls are queued in order (one unbounded `Channel` per recording,
   consumed on `scope`), so calls made while auth is still loading are buffered and attributed to the loaded
   identity, not to Guest. The live check runs synchronously. *PR-L1 change:* the setting is read as a queued step,
   not synchronously, because `Settings` (DataStore) is suspend-only; the observable result is the same (AC-10).
   - **Local writes.** An immediate `put` at start, so the video appears in History at once (position 0 or the
     first reported position; when the first queued call is a seek or `finish`, that call's own `put` is the first
     row). Then a `put` after at most every `LocalWriteInterval` of playing time, on a
     playing → paused transition, on `onSeek` (with the target) and on `finish`. A position within
     `CompletedMargin` of the end, or at least `COMPLETED_FRACTION` of it, is stored as completed
     (`position = duration`).
   - **Account writes.** If the user is signed in at start, the recording calls `youtube.startWatchSession(video)`
     once and forwards `onProgress`/`onSeek`/`finish` to the `WatchSession`, which throttles itself (innertube
     §3.3). A failure of `startWatchSession` disables only the account part. Each failure is logged at `Warn`
     with the error type only (plus the `UnavailableReason` for `Unavailable`, so a server that stops returning
     `playbackTracking` shows as `Unavailable (Unsupported)` rather than a silent miss).
   - **Identity change.** If, after the snapshot, `activeAccount` differs from it, the recording stops: nothing more is written
     locally or to the account, and `finish` sends nothing. Progress is never attributed to an identity that did not
     start the playback.
   - `finish` is idempotent. After `finish`, the recording's queue is closed.

### 3.5 Library screen (`:feature:library`)

```kotlin
public enum class LibrarySection { Subscriptions, History, WatchLater, Liked }

public enum class SignInPrompt {
    /** Guest, or AuthRequired(NotSignedIn): "Sign in to see …" + Sign in. */
    SignIn,
    /** AuthRequired(ReauthRequired) or the active account's status is ReauthRequired: "Sign in again" + Sign in. */
    SignInAgain,
    /** AuthRequired(SecureStorageUnavailable): explanation, no button (the sign-in screen would refuse too). */
    StorageUnavailable,
}

public data class LibraryUiState(
    /** True until AuthRepository.loadState leaves Loading; nothing else is shown or requested meanwhile. */
    val accountLoading: Boolean,
    val account: Account?,                                    // null = guest
    val selected: LibrarySection,                             // initial: Subscriptions signed in, History as guest
    /** Loaded lazily on first selection; kept while the account stays the same. */
    val feeds: Map<LibrarySection, PagedList<FeedEntry>>,
    val channels: PagedList<Channel>,                         // Subscriptions header row
    /** Non-null for an account section that cannot load (guest or AuthRequired); shown instead of its content. */
    val prompt: SignInPrompt?,
    val historySource: HistorySource,                         // Account when signed in, Local as guest
    val confirmingClear: Boolean,
)
public enum class HistorySource { Account, Local }

public class LibraryViewModel(
    youtube: AuthenticatedYouTube,
    auth: AuthRepository,
    localHistory: LocalWatchHistory,
) : ViewModel() {
    public val state: StateFlow<LibraryUiState>
    public fun select(section: LibrarySection)
    public fun loadMore()              // selected section
    public fun loadMoreChannels()
    public fun retry()                 // selected section (and channels if they failed)
    public fun refresh()               // reloads every loaded section of the current identity
    public fun requestClearHistory(); public fun confirmClearHistory(); public fun cancelClearHistory()  // Local only
}

@Composable public fun LibraryScreen(
    viewModel: LibraryViewModel,
    onOpenVideo: (VideoId) -> Unit,
    onOpenChannel: (ChannelId) -> Unit,
    onOpenPlaylist: (PlaylistId) -> Unit,
    onSignIn: () -> Unit,
    modifier: Modifier = Modifier,
)
```

Rules:

- **Paging.** Each account section uses the `:core:ui` `Pager` over `PageToken`, de-duplicated by item ID:
  `subscriptionsFeed`, `history`, `playlistEntries(WL)`, `playlistEntries(LL)`, and `subscribedChannels` for the
  header row. A section loads when it is first selected. Subscriptions also loads the channel row. A failing
  section has `error` and Retry, and the other sections are not affected.
- **Auth loading.** Until `auth.loadState` leaves `Loading`, the screen shows `TelvyLoading` in the content
  area. The VM makes no `AuthenticatedYouTube` or local-history call and shows no prompt, so a signed-in user never
  briefly sees guest history or a sign-in prompt at app start. The initial section is chosen once loading is done.
  `StorageUnavailable` behaves as guest, and its account sections show the `StorageUnavailable` prompt.
- **Account changes.** The VM collects `auth.activeAccount`. When the account ID changes (sign-in, switch or
  sign-out), it cancels every pager and drops every loaded section, so no item of the previous identity stays on
  screen. Then it reloads the selected section for the new identity. If `selected` is an account section and the
  new identity is a guest, `selected` stays and the prompt is shown.
- **AuthRequired.** A page that fails with `AuthRequired(reason)` is not shown as an error. It sets `prompt` from
  the reason (`NotSignedIn` → `SignIn`, `ReauthRequired` → `SignInAgain`, `SecureStorageUnavailable` →
  `StorageUnavailable`). Other errors use `ErrorState`.
- **Guest.** History shows `localHistory.observe(Guest)` as an already-ended `PagedList`. The other three sections
  show the `SignIn` prompt and make no `AuthenticatedYouTube` call. The header shows a **Sign in** button. All Sign
  in buttons call `onSignIn`.
- **Clear history** (Local only) is a two-step action: **Clear history**, then **Clear** / **Cancel** in a
  `TelvyDialog` ("Clear watch history?", default focus on **Cancel**; screens-restyle §3.8, which replaced the
  former in-place confirmation).
  `confirmClearHistory` calls `localHistory.clear(Guest)`. Account history has no clear action (§2).
- **Items.** `VideoItem` → `VideoCard(video, progress = entry.progress?.fraction)` → `onOpenVideo`. `ChannelItem` and
  the header row → `ChannelCard` → `onOpenChannel`. `PlaylistItem` → `PlaylistCard` → `onOpenPlaylist`.
- **Empty states.** An ended section with no items shows a localized empty message per section
  (`library_empty_*`).
- **Logging.** Errors are logged by type only. Titles, IDs, continuation tokens and account data are never logged.
  `LibraryUiState.toString()` prints counts and the selected section only (no titles, no account name or e-mail).

`:core:ui` additive change: `VideoCard(video, onClick, modifier, progress: Float? = null)` draws a progress bar
along the bottom of the thumbnail (clamped to 0..1; not drawn when null or 0). The content description gains
`library_watched_percent` when progress is drawn.

### 3.6 Layouts and focus (normative)

| Part | TV | Phone compact (< 600 dp) | Phone medium/expanded, Desktop |
|---|---|---|---|
| Header | Title "Library", then the account name or the **Sign in** button | same, smaller type | as TV |
| Sections | `TelvyTabs` (a focus group restoring the selected-or-last tab; screens-restyle §3.8, formerly `TelvyChip`s), ended by a **Refresh** `TelvyIconButton` (`action_refresh` → `refresh()`) | Same tabs, scrolling horizontally when they overflow, same Refresh button | as TV |
| Content | `ContentGrid` (`gridColumns`). Subscriptions: a `ContentRow` of `ChannelCard`s directly above the grid. Prompt/empty/error centred in the content area | same grid; channel row with smaller cards | as TV |

- TV overscan comes from the app's content padding (as on Home). The screen adds none.
- *PR-L1 change:* the channel row is placed above the grid instead of in `ContentGrid`'s `header`. The default
  D-pad focus search does not enter a `LazyRow` nested in a `LazyVerticalGrid` item, so Down from the chips skipped
  the channel row (AC-21). The row and the grid keep their own `rememberSaveable` state.
- A chip selects its section on Enter or click, not on focus, so moving across chips loads nothing. The selected
  chip has `initialFocus` on TV and Desktop when the screen opens.
- Down from the chips enters the content: the channel row first on Subscriptions, else the grid. Up from the top of
  the content returns to the selected chip. Both moves use the default `dpadNavigation`, with no custom key mapping.
- Each section keeps its own grid state. Switching sections and coming back, or returning from a detail or player
  route, restores scroll and the focused item (the `ContentGrid`/`ContentRow` `rememberSaveable` rules,
  features-public AC-10).
- The prompt's **Sign in** button and the **Clear history** button are reachable with D-pad from the chips.

### 3.7 Resume integration in `:feature:player-ui` (additive to features-public §3.7, PR-L2)

`PlayerViewModel` gains `history: PlaybackHistory = PlaybackHistory.None` as its last constructor parameter, and
`PlayerUiState` gains `resumedFrom: Duration?`. `PlayerViewModel` gains `fun startOver()`. The features-public §3.7.3
flow changes as follows. `features-public.md` is updated in the same PR.

1. **Resolve (step 1)**: after `videoDetails` and `streams` succeed, and only if `args.startPosition == 0` and the
   item is not live, the VM calls `history.resumePosition(id, details.video.duration)` (already time-bounded). The
   load uses `startPosition = resume ?: 0`, and `resumedFrom = resume`. A non-zero `startPosition` from the route
   (chapter, "play from here") is used as is, with no lookup.
2. **Recording**: right after the first `load`, the VM calls `history.startRecording(PlaybackSubject(id,
   details.video.title, details.video.channel, duration, isLive))`, once per `PlayerViewModel`.
   - The VM forwards `onProgress(position, isPlaying)` at most once per second of `PlaybackProgress`.
     *PR-L2 detail:* "per second" is measured in position, starting with the first playing report; a
     playing → paused change is forwarded at once, so `DefaultPlaybackHistory` can write it (§3.4). The VM also bounds
     `resumePosition` with `withTimeoutOrNull(ResumeLookupTimeout)`, so an implementation that ignores its contract
     still cannot block playback (AC-29).
   - Each `onSeek` is forwarded before the seek command, with the target clamped to `[0, duration]`.
   - `seekTo`, `seekBy`, `skipSegment` and `startOver` each forward `onSeek(from, to)`. A held seek key forwards one
     `onSeek` on release, not one per step ([progressive-seek](progressive-seek.md) §3.6).
   - On `ItemEnded` it calls `finish(duration)`. In `onCleared` it calls `finish(lastPosition)`; that is a no-op if
     the item already ended. Autoplay replacement clears the VM, so it also calls `finish`.
   - A `SourceExpired` reload keeps the same recording.
3. **Start over**: while `resumedFrom != null`, the overlay shows a **Start over** icon button after play/pause
   (`TelvyIcon.SkipPrevious`, content description `player_start_over`, player-overlay-restyle §3.3.1 and decision 12). `startOver()` seeks to 0, forwards `onSeek` and clears `resumedFrom`. A transient localized
   message "Resumed at m:ss" (`player_resumed_at`) is shown once when playback starts from a resume position.

### 3.8 Koin wiring (`:app:shared`)

A new `libraryModule`, included by `appModules()` after `authModule`, binds:

- `single<AuthenticatedYouTube>`: `InnerTubeFactory.create(null, get<NetworkConfig>(),
  InnerTubeConfig(languageTag, country), authRepository, authRepository, …, scope = appScope)` with the single `DefaultAuthRepository`
  (innertube §6). Locale and country use the same rule as `youtubeModule`. The instance owns its client, which is
  never bound or shared.
- `single<LocalWatchHistory> { DatabaseLocalWatchHistory(get(), get(), get()) }`
- `single<PlaybackHistory>(createdAtStart = false) { DefaultPlaybackHistory(…, scope = get(AppScope)) }`. The
  Library destination resolves it in a `LaunchedEffect` on `dispatchers.io` (first Library composition).
- `viewModel { LibraryViewModel(get(), get(), get()) }`
- PR-L2: the `PlayerViewModel` binding passes `get<PlaybackHistoryLoader>().start().value ?: PlaybackHistory.None`
  (never `get<PlaybackHistory>()`: Koin does not cache a failed creation, so that would retry it on the main thread).
- *PR-L2 helper:* an internal `PlaybackHistoryLoader` (`single`, in `libraryModule`) resolves `PlaybackHistory` once
  on `dispatchers.io`. The Library destination starts it; the `PlayerRoute` destination shows its loading state until
  both the engine and the history are resolved, so the `PlayerViewModel` binding never creates the history (and opens
  the database) on the main thread. Later compositions get the resolved value at once. If creation fails (e.g. the
  database cannot be opened), the loader logs the error type and falls back to `PlaybackHistory.None`, so the player
  plays without resume or recording instead of loading forever.

`TelvyApp` registers `composable<LibraryRoute> { LibraryScreen(…) }` in place of the placeholder:

- `onOpenVideo` → `openVideoCard(id, directToPlayer = deviceType == Tv)`;
- `onOpenChannel` / `onOpenPlaylist` → the existing `openChannel`/`openPlaylist` helpers;
- `onSignIn` → `navigate(SignInRoute) { launchSingleTop = true }`.

Signing in pops back to Library, and the VM reloads for the new account. The account purge (§3.4 step 2) starts
when `PlaybackHistory` is first resolved. To keep app start free of I/O (app-shells/features-public AC-11/AC-23),
it is resolved lazily on the first Library or player composition, and the purge runs on `dispatchers.io`.

### 3.9 Auth load state (`:data:auth-api`, additive; auth.md §3.1)

```kotlin
public enum class AuthLoadState {
    /** Accounts are being read from SecureStorage; accounts/activeAccount are not meaningful yet. */
    Loading,
    /** accounts/activeAccount reflect the stored state (possibly none). */
    Loaded,
    /** SecureStorage is unavailable or loading failed: no accounts this process; stored accounts are unknown. */
    StorageUnavailable,
}

public interface AuthRepository {
    // … existing members …
    /** Starts at Loading; moves once to Loaded or StorageUnavailable, published together with accounts/activeAccount. */
    public val loadState: StateFlow<AuthLoadState>
}
```

`DefaultAuthRepository` publishes it from `AuthSession`. `Loaded` is published in the same `publish` call as the
loaded state, so a collector that sees `Loaded` also sees the real `accounts`/`activeAccount`. The `load()` paths
that return `AuthState.Unavailable` publish `StorageUnavailable`. The member is abstract, so the test fakes are
updated in PR-L1 (the `:feature:auth` `FakeAuthRepository`, and the one in library tests, which can be held at
`Loading`). `auth.md` §3.1 already describes it (updated by this spec PR).

## 4. Acceptance criteria

### 4.0 Implementation PRs

| PR | Title | Content | Can start when |
|---|---|---|---|
| **PR-L1** | `library: screen, local history, wiring` | §3.1–§3.6, §3.8 (without the player binding), `watch_history` migration, `RecordWatchHistory`, `VideoCard` progress, strings | this spec is merged (everything it needs is on main) |
| **PR-L2** | `library: resume and history in the player` | §3.7, `FakePlaybackHistory` use in player-ui tests, the player binding in §3.8 | PR-L1 and features-public PR-C merged |

Each PR runs `./gradlew prePr`. Tests: unit tests in `commonTest`; the SQLDelight tests run in `desktopTest` with
in-memory JDBC SQLite (as features-public AC-20). UI tests use `runComposeUiTest` in `desktopTest`, with
`FakeAuthenticatedYouTube`, a test-local `FakeAuthRepository` (as in `:feature:auth`), the English locale, and the
features-public TV/Phone/Desktop window sizes. Code that triggers `Log.w`/`Log.e` installs a `RecordingLogSink`.

### 4.1 PR-L1 — library

**Boundaries and build**
- AC-1 `:feature:library` passes `verifyFeatureDependencies` and `verifyYouTubeApiIsolation`. Its main code depends
  only on `:data:youtube-api`, `:data:auth-api` and `:core:*`. `:data:youtube-api` gains only the §3.1 types, with
  no new dependency.
- AC-2 Every new string/plural key exists in `values` and `values-ru` (the parity test passes). `HardcodedUiText`
  reports nothing in `:feature:library`.
- AC-3 `AppSettings.RecordWatchHistory` is named `record_watch_history`, defaults to `true` and passes the
  `SettingKey` secret-name guard.

**Local history (`DatabaseLocalWatchHistory`, schema)**
- AC-4 Migration: `verifyMigrations` passes for 1 → 2. A version-1 database with a `watch_history` row is migrated
  to the §3.3 table (the old row is gone), and `search_history`, `queue_item` and `sponsorblock_category` rows survive.
- AC-5 `put` upserts by (owner, video) with the clock time. `observe` returns newest first, honours the limit and
  never returns another owner's rows. The owner is trimmed to 500 rows. `clear(owner)` removes only that owner.
  `retainAccounts` removes the rows of unlisted accounts and keeps Guest. All I/O runs on `dispatchers.io`.
- AC-6 `HistoryOwner.account(id)` is `acct:` + 16 lowercase hex characters. It is stable across restarts (no
  random salt or per-install key): for a fixed ID it equals a constant precomputed in the test from
  SHA-256(`"wh:" + id`), and a row written by one `DatabaseLocalWatchHistory`/`DefaultPlaybackHistory` instance is
  found by a new instance on the same database. It is the same for the same ID and different
  for different IDs. No column of the table contains the raw account ID or the e-mail (test with a fixture account).
- AC-7 A stored row with an invalid video or channel ID is skipped by `observe`/`get` and does not fail the call. A
  guest-history `FeedEntry` has exactly the two derived `i.ytimg.com` thumbnails, and both pass
  `YouTubeImagePolicy`.

**`DefaultPlaybackHistory`**
- AC-8 Resume from local: with a row at 125 s of 600 s → 125 s. At 590 s → null. A completed row → null, and
  `videoState` is not called for these rows. A row at 5 s does not decide: signed in with account progress
  `position = 270 s` → 270 s; as a guest → null. A live subject or unknown duration → null.
- AC-9 Resume from the account (no local row, signed in): `progress.position = 200 s` → 200 s;
  `fraction = 0.5`, duration 600 s, no position → 300 s; `fraction = 0.97` → null; `Failure` → null. A
  `videoState` that never answers gives null after exactly `ResumeLookupTimeout` of virtual time. As a guest,
  `videoState` is never called.
- AC-10 Local recording (virtual time): a playing session reported every second for 35 s writes the start row, then
  at most one row per 10 s, plus one row on pause, one on seek (with the target) and one on `finish`. A finish
  within 20 s of the end, or at 95 % or more, stores the row as completed. `RecordWatchHistory = false` → no row is
  written and no `startWatchSession` is called. A live subject → nothing is written.
- AC-11 Account recording: signed in → exactly one `startWatchSession(video)`, and `onProgress`/`onSeek`/`finish`
  are forwarded in order (`FakeAuthenticatedYouTube.watchReports`). As a guest, nothing is sent to the account.
  A failing `startWatchSession` keeps local recording working.
- AC-12 Identity change: after `switchTo(B)` or `signOut(A)` during a recording started as A, no further local row
  for A or B is written and no further `WatchReport` is recorded. `finish` after the change does nothing.
- AC-13 Purge: signing account A out removes A's local rows and keeps the guest's rows and account B's rows.
- AC-13a Purge safety. A, B and guest rows exist in the database.
  - While the fake repository stays at `loadState = Loading` with `accounts = []`, no row is deleted, including
    after any amount of virtual time.
  - With `loadState = StorageUnavailable` and `accounts = []`, no row is deleted.
  - After `Loading → Loaded` with accounts [A], only B's rows are removed.
  - A real `DefaultAuthRepository` on `InMemorySecureStorage` with A and B stored, created next to a database that
    holds their rows, deletes none of them on start. (This case lives in `:app:shared` tests: feature tests may not
    depend on `:data:auth`.)
- AC-13b Loading identity.
  - A `resumePosition` call while the repository is `Loading` waits. Then it resolves from account A's rows when
    loading finishes as A within `ResumeLookupTimeout`, and returns null if loading takes longer.
  - A recording started while `Loading` and then loaded as A writes its rows as A, sends its `WatchReport`s for A,
    is not stopped by the identity-change rule, and writes nothing as Guest.
- AC-14 `finish` called after the caller's scope was cancelled is still written (the recording runs on the injected
  scope). Calls after `finish` are ignored.

**`LibraryViewModel`**
- AC-15 Signed in: the initial section is Subscriptions. It loads `subscribedChannels` and `subscriptionsFeed`,
  and no other section is requested until it is selected. History, Watch later and Liked call `history()`,
  `playlistEntries(WL)` and `playlistEntries(LL)` on first selection. `loadMore` uses `next` until `null`. One
  failing section has its error and Retry, and the others are unaffected. `refresh` reloads every loaded section.
- AC-16 Guest: the initial section is History, filled from local guest rows (live updates when a row is added).
  Subscriptions, Watch later and Liked show `prompt = SignIn`, and `FakeAuthenticatedYouTube.calls` stays empty.
- AC-16a Loading: while the repository is `Loading`, `state.accountLoading` is true. `FakeAuthenticatedYouTube.calls`
  stays empty, no local history is read and `prompt` is null. After `Loaded` as A, the initial section is
  Subscriptions and no guest history was ever in `state`. `StorageUnavailable` gives the guest state with
  `prompt = StorageUnavailable` on account sections.
- AC-17 `AuthRequired` mapping: `NotSignedIn` → `SignIn`, `ReauthRequired` → `SignInAgain`,
  `SecureStorageUnavailable` → `StorageUnavailable`. None of them is shown as an `ErrorState`.
- AC-18 Account change: after `switchTo(B)`, no item loaded as A remains in `state` (checked right after the
  emission), and the selected section reloads as B. After sign-out, account sections show the prompt and History
  switches to the local guest list.
- AC-19 Clear history: `requestClearHistory` → `confirmingClear`; `cancelClearHistory` clears nothing;
  `confirmClearHistory` empties the guest rows and leaves account rows. It is not offered for
  `HistorySource.Account`.
- AC-20 With `RecordingLogSink` at `Verbose` over the library tests, no entry contains a fixture title, channel name,
  video ID, continuation string, account name or e-mail. `LibraryUiState.toString()` contains none of them either.

**UI**
- AC-21 (UI, TV) Focus starts on the selected chip. Right/Left move across the chips without loading anything.
  Enter selects. Down enters the channel row (Subscriptions) or the grid. Up returns to the chips. Enter on a video
  card calls `onOpenVideo` with its ID, and on a channel card `onOpenChannel`.
- AC-22 (UI, TV) Focus card 5 of the History grid, switch to Liked and back: card 5 is focused and the scroll is
  restored. The same holds after navigating to a detail route and back.
- AC-23 (UI) Guest: the header **Sign in** button and the prompt's **Sign in** button call `onSignIn`, and both are
  reachable with the D-pad on TV. `StorageUnavailable` shows its message and no button. `SignInAgain` shows
  "Sign in again".
- AC-24 (UI) `VideoCard` with `progress = 0.4` draws the bar, and its content description includes the watched
  percentage. With `null` or `0f` there is no bar. Existing `VideoCard` tests still pass.
- AC-25 (UI) Layouts per §3.6 for TV, Phone compact and Desktop: the chip row scrolls horizontally on Phone, the grid
  uses `gridColumns`, and the empty state, the error with Retry and the inline loading are shown per section.
- AC-26 (UI, `TelvyApp` with fakes) Library replaces the placeholder (which is deleted). Sign in from Library opens
  `SignInRoute`. A successful fake sign-in pops back to Library, which then shows the account sections. Card
  callbacks use `openVideoCard`/`openChannel`/`openPlaylist`.
- AC-27 Koin `verify()` passes for the Desktop and Android graphs including `libraryModule`. `AuthenticatedYouTube`
  is the innertube instance created with the single `DefaultAuthRepository`, and no `HttpClient` binding is added.
  Koin start and composing Home create no `AuthenticatedYouTube`, `PlaybackHistory` or database (the AC-11 test of
  app-shells still passes).

### 4.2 PR-L2 — player integration

- AC-28 Resume: with `FakePlaybackHistory.resume[id] = 125 s` and `PlayerArgs.startPosition = 0`, `load` is called
  once with `startPosition = 125 s`, and `resumedFrom = 125 s`. With `startPosition = 30 s` from the route, no
  lookup happens and `load` uses 30 s. A live item has no lookup.
- AC-29 A `resumePosition` that suspends forever does not block playback: `load` happens with 0 after
  `ResumeLookupTimeout` of virtual time. (`PlaybackHistory.None` → immediate 0.)
- AC-30 Recording: one `Started(subject)` with the title, the channel and the duration from the details. Progress is
  forwarded at most once per second. `seekBy`, `seekTo`, `skipSegment` and `startOver` each produce one `Seek`.
  `ItemEnded` produces `Finish(duration)`. Clearing the VM after the end produces no second `Finish`, and clearing it
  mid-playback produces `Finish(lastPosition)`. A `SourceExpired` reload produces no second `Started`.
- AC-31 (UI, TV, Desktop and Phone) **Start over** is shown in the overlay only while `resumedFrom != null`, as a
  round icon button with the localized `player_start_over` description and no text, focusable with D-pad on TV
  (focus ring). Activating it seeks to 0 (asserted on `FakePlayerController.commands`) and hides the button. The "Resumed at 2:05" message is
  shown once.
- AC-32 End to end (`TelvyApp` with fakes, Desktop): play a video to 2:05, go back, and open it again from the
  Library History card (guest). The second `load` uses 125 s, and History lists the video first with progress.

### 4.3 Cross-cutting

- AC-33 `./gradlew prePr` passes for each PR, including Android release R8 builds and the SQLDelight migration
  verification. No new third-party artifact is added.

### 4.4 Manual checks (PR-L2 description)

On a TV device and on macOS:

- sign in from Library;
- the four sections with a real account;
- resume after reopening a video;
- the progress shown in the account history on youtube.com after watching (innertube's `WatchSession`);
- `RecordWatchHistory = false` (set in a debug build) writes nothing;
- sign-out clears the account's local rows;
- Russian locale.

## 5. §3 security checklist

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | Yes (indirect) | No new HTTP code. Account data goes through `AuthenticatedYouTube` (innertube: two fixed https hosts, validated server URLs). Thumbnails go through the features-public Coil loader and its allow-list. The derived `i.ytimg.com` URLs are built only from validated IDs (AC-7). |
| 3.2 Tokens | No (negative) | The feature never sees tokens. It uses only `AuthRepository.activeAccount`/`accounts` (ID, name). `SecureStorage` is not touched. |
| 3.3 Auth-header isolation | Yes | Feature code has no `HttpClient`. The single `AuthenticatedYouTube` instance owns its `GoogleAuth` client, which is never bound in Koin (AC-27). The dependency checks keep `:data:youtube-innertube`/`:data:auth` out of the feature (AC-1). |
| 3.4 Backups | Yes | `watch_history` is non-secret data in `TelvyDatabase`, which is already excluded from backup (app-shells). No tokens or raw account IDs are stored (AC-6). |
| 3.5 Android components | No | No components, intent filters or permissions. Sign-in is the existing in-app `SignInRoute`. |
| 3.6 Updates | No | — |
| 3.7 Remote JS / content | Yes | Titles and channel names are rendered as plain text. There is no WebView and no clickable links. |
| 3.8 Logs | Yes | Only error types are logged. Titles, IDs, continuations and account data are never logged, and `toString()` hides them (AC-20). innertube already excludes ping URLs from HTTP logs. |
| 3.9 Privacy | Yes | `RecordWatchHistory` turns off both local and account history writes (AC-10). Local rows are separated per identity by a hashed owner (AC-5, AC-6) and are deleted on sign-out (AC-13), but never while the account state is loading or storage is unavailable (AC-13a). Progress is never written for an identity that did not start the playback (AC-12). The guest can clear local history (AC-19). No third-party services are used. |
| 3.10 Supply chain | Yes | No new artifacts (AC-33). |
| 3.11 R8 / debuggable | Yes | Verified by the release builds in `prePr` (AC-33). No reflection-based code. |
| 3.12 DIAL / cast | No | — |

## 6. Dependencies

### 6.1 Upstream

| Needed by | Contract | State |
|---|---|---|
| PR-L1 | `:data:youtube-api` (`AuthenticatedYouTube`, `FeedEntry`, `WatchProgress`, `WatchSession`), `:data:youtube-testing` (`FakeAuthenticatedYouTube`), `:data:youtube-innertube` (`InnerTubeFactory`, app wiring only) | merged (#26) |
| PR-L1 | `:data:auth-api` (`AuthRepository`), `:data:auth` (`DefaultAuthRepository`, app wiring), `:feature:auth` + `SignInRoute` | merged (#13) |
| PR-L1 | `:core:ui` (`ContentGrid`, `ContentRow`, `Pager`, `PagedList`, `VideoCard`, `ChannelCard`, `PlaylistCard`, `ErrorState`), `openVideoCard`/`openChannel`/`openPlaylist` in `:app:shared` | merged (#23, #27) |
| PR-L1 | `:core:database`, `:core:settings`, `:core:security` (`Crypto.sha256`), `:core:designsystem`, `:core:resources` | merged |
| PR-L2 | features-public PR-C: `:feature:player-ui` (`PlayerViewModel`, `PlayerUiState`, overlay, `PlayerScreen`), `VideoRoute`/`PlayerRoute` destinations. This spec references the interfaces in features-public §3.7. | merged (#31, #35) |

Until PR-C registers `VideoRoute`/`PlayerRoute`, video cards in Library are no-ops, as on Home (features-public
AC-23). PR-L1 does not wait for PR-C.

### 6.2 Changes to other modules (additive)

- `settings.gradle.kts`: include `:feature:library`.
- `:data:youtube-api`: `PlaybackSubject`, `PlaybackHistory`, `PlaybackRecording` (§3.1). `:data:youtube-testing`:
  `FakePlaybackHistory`.
- `:core:database`: migration `1.sqm`, the new `WatchHistory.sq` and the schema file `2.db`; `core-modules.md` §3.6.
- `:core:settings`: `RecordWatchHistory`; `core-modules.md` §3.5.
- `:data:auth-api` / `:data:auth`: `AuthLoadState` and `AuthRepository.loadState` (§3.9), published by
  `AuthSession`. A test in `:data:auth` covers `Loading` → `Loaded` (also with no stored accounts), and covers
  `StorageUnavailable` for an unavailable store and for a load failure. `auth.md` §3.1 is updated in this spec PR.
  Fakes implementing `AuthRepository` gain the member.
- `:core:ui`: `VideoCard(progress)`; `features-public.md` §3.2.2.
- `:core:resources`: `library_*` strings (title, section names, `library_sign_in`, `library_sign_in_prompt_*`,
  `library_sign_in_again`, `library_storage_unavailable`, `library_empty_*`, `library_clear_history`,
  `library_clear_confirm`, `library_clear_question` (the text shown next to Clear / Cancel), `library_watched_percent`,
  `library_channels`) and, in PR-L2, `player_start_over` and
  `player_resumed_at`. Retry/Cancel reuse `action_*`.
- `:feature:player-ui` (PR-L2): §3.7; `features-public.md` §3.7.
- `:app:shared`: `libraryModule`, the Library destination, the deleted placeholder use for Library, and app-shells
  tests that used the Library placeholder (e.g. app-shells AC-8 `Esc` tests, features-public §6.2 note) adjusted to
  the real screen.
- `docs/specs/innertube.md` §6 "Consumers": note that `library` binds `AuthenticatedYouTube` and owns the player's
  `WatchSession` through `PlaybackHistory`.

Module graph (main code):

```
feature:library → data:youtube-api, data:auth-api, core:ui, core:database, core:settings, core:security,
                  core:designsystem, core:resources, core:common, core:model
feature:player-ui (PR-L2) → + PlaybackHistory from data:youtube-api (no new module dependency)
app:shared → feature:library, data:youtube-innertube (InnerTubeFactory), data:auth
```

## 7. Resolved decisions

The user accepted every proposal below as written. Decisions 1 and 2 became the follow-up tasks
`account-actions` and `library-playlists` in plan §7.

1. **Who adds account actions (like/dislike, subscribe, "Save to…", Watch later) to the video, channel and player
   screens?** features-public §2 excludes them, and innertube §6 lists them as consumers. *Decision:* a separate
   follow-up task, `account-actions` (plan §7), after PR-C/PR-D. It is out of scope here, so that `library` stays a set of
   read-only lists and one PR-sized screen. Removing items from Watch later or Liked can join that task, because it
   uses the same mutation UI.
2. **Show the user's own playlists in Library?** `myPlaylists` exists, but the public playlist screen cannot open
   private playlists or `WL`/`LL`. *Decision:* not in this task. The follow-up task `library-playlists` (plan §7) adds a "Playlists" section with an
   account-aware playlist screen (`playlistEntries`). That also enables "Play all" for Watch later and Liked (decision 3).
3. **Playlist context when playing from Watch later or Liked.** *Decision:* no context in MVP. A video opens on its
   own, and autoplay uses related videos. Adding context needs `PlaylistCursor` to page through
   `AuthenticatedYouTube.playlistEntries` for `WL`/`LL`/private playlists, which is part of the decision 2 follow-up.
4. **Who adds `record_watch_history`?** innertube §7 decision 7 assigned it to `settings-feature`. *Decision:* this
   task adds the key (default on, as decided there), because it is the first reader. `settings-feature` adds only
   the toggle. The key gates both local and account writes. A separate "local only" switch is not worth a second
   setting.
5. **Local history for signed-in users and privacy on shared TVs.** *Decision:* local rows are written for every
   identity, because they give exact resume seconds. They are keyed by a hashed owner, so the guest never sees or
   resumes account viewing, and they are deleted on sign-out. The table is migrated by dropping it, because it has
   never held data. The alternative is local rows for guests only, with resume for accounts based only on
   `fraction × duration`: it is simpler, but resume is coarse (TV responses report percent only).
6. **Which history is shown when signed in: account, local, or merged?** *Decision:* account only. It is the same
   on all devices and matches YouTube. Merging would need de-duplication across sources with different timestamps
   and progress, and would show items that never reached the account (e.g. with recording off on the server).
7. **Resume thresholds.** *Decision:* resume only between 10 s and (duration − 20 s), and treat ≥ 95 % as completed
   (start at 0). A **Start over** button in the overlay covers the remaining cases. The constants live in
   `DefaultPlaybackHistory.Companion` and can become settings later.
8. **Where does the playback-history contract live?** `:feature:player-ui` cannot depend on `:feature:library`.
   *Decision:* `:data:youtube-api` (§3.1). It sits next to `WatchSession`, both features already depend on that
   module, and it adds no dependency. Alternatives: a hook interface in player-ui with an adapter in `:app:shared`
   (duplicated types, like `SegmentSkipSource` but with logic split across two places), or a new
   `:data:history-api` module (one more module for three small types).
9. **Section selection on TV: on focus or on Enter?** *Decision:* on Enter/click. Moving across chips then never
   starts network requests, and focus restore stays predictable. YouTube TV selects on focus; this can be revisited
   after device testing.
10. **Refreshing stale account data.** *Decision:* account sections reload on account change and through the
    **Refresh** action (`action_refresh`, at the end of the chip row). There is no automatic timed refresh in MVP.
    Local guest history is a live `Flow`, so it is always current.
11. **Should the account purge also remove rows of `ReauthRequired` accounts?** *Decision:* no. They are still
    listed by `AuthRepository`, and their history comes back after a re-sign-in. Rows are deleted only when the
    account is signed out (removed from `accounts`).
