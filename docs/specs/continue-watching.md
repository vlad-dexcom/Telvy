# Spec: continue-watching

Task `continue-watching` (user request, 2026-12-01): "remove the Hero from TV and add a 'Continue watching' row on all
platforms with all partially watched videos, with the option to remove a video from it via a long-press menu".
It builds on `library` ([spec](library.md): local `watch_history`, `DefaultPlaybackHistory`, resume thresholds §7
decision 7), `innertube` ([spec](innertube.md): `AuthenticatedYouTube.history()`, call lifecycle, page tokens,
§8 note 6), `home-personalized` ([spec](home-personalized.md): identity rules, chips, §3.5 focus),
`features-public` ([spec](features-public.md): Home §3.4/§3.9, AC-10, AC-15, AC-51) and `screens-restyle`
(`TelvyDialog`, `TelvySheet`, `TelvyNotice`, `ModalLayer`). It **supersedes** `tv-home-hero`
([spec](tv-home-hero.md), implemented in #66): the hero is removed (§3.8).
Status: **accepted**. The user decided every open question (2026-12-01); decisions are in §7. The implementation
PRs must reference the `AC-n` IDs below in test names or
KDoc and in their descriptions.

## 1. Goal

Home opens on a **Continue watching** row on TV, phone and Desktop: the videos the current identity started and did
not finish, newest first. A long press on a card (long-press OK on a TV remote, long tap on a phone, right-click or
long press on Desktop) opens a small menu with **Remove from watch history**; after a confirmation the video is
deleted from the history it came from and leaves the row.

| Identity | Source of the row | "Remove from watch history" deletes |
|---|---|---|
| Guest | the local `watch_history` rows of the guest on this device (library §3.3) | the guest's local row |
| Signed-in account | the account's YouTube history (`history()`, first page), with this device's local progress of the same account overlaid (§3.4) | the item from the account's YouTube watch history (innertube `feedback`) **and** the account's local row |

"Unfinished" uses the library resume rule (library §3.4 step 3, §7 decision 7): `MinResume` (10 s) ≤ position ≤
duration − `CompletedMargin` (20 s), below `COMPLETED_FRACTION` (0.95), not live, duration known. So every card in
the row is a video the player would actually resume.

The TV Home hero (billboard, backdrop that follows focus, Play/Details) is removed with its code, tests and strings.
Home goes back to plain rows, with Continue watching as the first row.

| Module | Change |
|---|---|
| `:data:youtube-api` | `HistoryRemoval`, `FeedEntry.removal`, `AuthenticatedYouTube.removeFromHistory`; `ContinueWatchingSource` contract (§3.1, §3.3). |
| `:data:youtube-innertube` | Parse the history items' remove-from-history feedback token; `feedback` request (§3.2). |
| `:data:youtube-testing` | `FakeAuthenticatedYouTube.removeFromHistory`, `FakeContinueWatchingSource`, contract cases, synthetic fixtures (§3.2). |
| `:core:database` | Query `deleteOne(owner, video_id)` (no migration). |
| `:feature:library` | `LocalWatchHistory.remove`; `DefaultContinueWatching` (merge, filter, remove); recording-finished signal from `DefaultPlaybackHistory` (§3.4). |
| `:core:ui` | `Modifier.itemMenu` (long press / secondary click / menu key) and `ItemMenu` (§3.6). |
| `:feature:home` | Continue watching row, removal flow, hero removed (§3.5, §3.8). |
| `:core:resources` | New en/ru strings; `home_hero_*` removed (§3.7). |
| `:app:shared` | Wiring of `ContinueWatchingSource`; hero wiring removed (§3.9). |
| docs | `tv-home-hero` superseded; `innertube`, `library`, `home-personalized`, `features-public`, plan §7 amended (§6). |

## 2. Out of scope

- **Clearing** or **pausing** the account's watch history, and removing items from Library → History, Watch later
  or Liked (Library stays read-only apart from the guest's Clear history; §7 decision 8).
- Other card menu actions (Add to Watch later, Go to channel, Not interested, Share). `ItemMenu` is built so they
  can be added later; this task adds only Remove. *Amended by [video-card-menu](video-card-menu.md):* every Home
  video card (and those of Search, Playlist and Library), including this row's, gets the menu with **Go to channel**
  as its first entry.
- **Undo** after removal (the confirmation replaces it, §7 decision 4).
- Paging the account history to fill the row beyond the first `history()` page (§7 decision 7).
- Showing videos the account watched on other devices that are not in the first history page, or merging this
  device's guest rows into an account's row (identities stay separate, library §1).
- Android TV launcher "Watch Next" / home-screen channels (plan §4, P2).
- A Continue watching row on other screens (Library, Channel).
- De-duplicating the row's videos from the feed rows below it (a video may appear in both, as before with the hero).
- Visual redesign of cards or rows: the row is a normal `ContentRow` of `VideoCard`s with their progress bar
  (cards-and-rows-restyle).

## 3. Public interfaces

Signatures are normative for names and semantics. Minor shape changes (extra default parameters, helpers) are
allowed if this spec is updated in the same PR. All code uses `explicitApi()`.

### 3.1 `:data:youtube-api` (additive, package `tv.telvy.data.youtube.api`)

```kotlin
/**
 * Opaque permission to remove one item from the account's YouTube watch history. Produced only by
 * AuthenticatedYouTube.history(); bound to the account and the video it came with (another account → AuthRequired,
 * another video → Parsing, both before any request); kept in memory only and never persisted, so it does not outlive
 * the process. toString() never prints the value.
 */
@JvmInline public value class HistoryRemoval(public val value: String) {
    override fun toString(): String = "HistoryRemoval(***)"
}

/** [removal] is non-null only for entries of `history()` whose item carries a remove-from-history action. */
public data class FeedEntry(
    val item: ContentItem,
    val progress: WatchProgress? = null,
    val removal: HistoryRemoval? = null,
)

public interface AuthenticatedYouTube {
    // … unchanged members …
    /**
     * Removes [video] from the active account's YouTube watch history, using the [removal] that `history()`
     * returned with it. Success only when YouTube confirms it (§3.2). Never retried automatically.
     */
    public suspend fun removeFromHistory(video: VideoId, removal: HistoryRemoval): AppResult<Unit>
}
```

The Continue watching contract is consumed by `:feature:home` and implemented by `:feature:library`. Home cannot
depend on `:feature:library` and must not touch `:core:database` (home-personalized AC-27), so it lives here, next to
`PlaybackHistory` (library §7 decision 8):

```kotlin
public data class ContinueWatchingItem(
    val video: Video,
    /** Always resumable (§3.4 rule U); position is set (local seconds or fraction × duration). */
    val progress: WatchProgress,
    /** For a signed-in item: what removal needs. Null for guest items and for items not yet seen in history(). */
    val removal: HistoryRemoval?,
)

public sealed interface ContinueWatchingState {
    /** Identity not known yet, or the first result for the identity is loading. */
    public data object Loading : ContinueWatchingState
    /**
     * Unfinished videos of [accountId] (null = guest), newest first, at most the requested limit. toString() prints
     * the item count and whether it is a guest only.
     */
    public data class Ready(val accountId: String?, val items: List<ContinueWatchingItem>) : ContinueWatchingState
    /** The account's history could not be loaded (error type only is logged). The row is hidden. */
    public data class Failed(val accountId: String?, val error: AppError) : ContinueWatchingState
}

/** Unfinished videos of the active identity (guest or signed-in account). Methods never throw, except CancellationException. */
public interface ContinueWatchingSource {
    /**
     * Cold flow; each collector gets the current state and every change: identity change (Loading first), a
     * finished playback of that identity, a successful removal, refresh(). Several collectors share one load.
     */
    public fun observe(limit: Int = DEFAULT_LIMIT): Flow<ContinueWatchingState>
    /** Reloads the account history (no-op for a guest, whose rows are live). */
    public fun refresh()
    /**
     * Removes [item] from the history of [accountId] (null = guest), §3.4 "Removal". Fails with
     * AuthRequired(NotSignedIn) and changes nothing if [accountId] is no longer the active identity.
     */
    public suspend fun remove(accountId: String?, item: ContinueWatchingItem): AppResult<Unit>

    public companion object {
        public const val DEFAULT_LIMIT: Int = 20
        /** Always Ready(null, emptyList()); remove() fails with Unavailable(Unsupported). For tests and previews. */
        public val None: ContinueWatchingSource
    }
}
```

`ContinueWatchingItem.toString()` prints the progress fraction only (no title, ID or token).

### 3.2 `:data:youtube-innertube`

**Parsing the removal token (`history()` only).** For each video tile of an `FEhistory` response (initial and
continuation pages), the parser looks for `feedbackEndpoint.feedbackToken` in the tile's menu, in this order (the
two shapes SmartTube handles, `TileItem.java`/`VideoItem.java`):

1. `tileRenderer.menu.menuRenderer.items[*].menuServiceItemRenderer.serviceEndpoint.feedbackEndpoint.feedbackToken`;
2. `tileRenderer.onLongPressCommand.showMenuCommand.menu.menuRenderer.items[*]` (same item path);
3. for a web-shaped item (`videoRenderer`, if a fixture shows one): `videoRenderer.menu.menuRenderer.items[*]…`.
   *Not implemented in PR-C1:* the TV parser maps no `videoRenderer` items and no response shows one.

- A menu item counts only if it is **identified as the remove-from-history action**: either its `icon.iconType` is
  in `HistoryRemovalIcons` (initially `{"DELETE", "REMOVE"}`, the icons SmartTube's and YouTube's history menus use;
  a source constant, updated only from recorded responses, §7 decision 10), **or** it has no icon and its
  `feedbackEndpoint.uiActions.hideEnclosingContainer` is `true`. The second rule matches the real TV `FEhistory`
  (checked 2026-12-01, §7 decision 10): the entry sits at path 2 and has no icon. Feedback items with any other icon
  ("Not interested", etc.) are ignored, even when they are the only ones. *Residual risk:* a future icon-less feedback
  item that also hides the tile (e.g. an icon-less "Not interested") would be accepted when it is the tile's only
  identified item; next to the real entry it gives two distinct tokens and so `null` (fail closed). Menu text is
  localized and is never matched.
- Exactly one distinct token from identified items → it is the removal token. Zero, or more than one distinct
  token → `removal = null`, plus a debug log that names only the renderer type. It fails closed: a wrong token must
  never be sent.
- The token must have 1…4096 characters from `[A-Za-z0-9_%=.-]` (base64url, padding, percent-encoding). Anything
  else → `removal = null` (logged by renderer type only).
- The token is wrapped like page tokens (innertube §3.3 "Page tokens"): `HistoryRemoval("v1." + Base64url(JSON
  {acct, kind: "historyRemoval", video, token}))`, with the same `acct` hash. Other methods never set `removal`.

**`removeFromHistory(video, removal)`.** Follows the innertube call lifecycle (snapshot, pre-flight, `AuthAccountKey`,
post-response check). Before any request:

- malformed wrapper, unknown version or `kind` ≠ `historyRemoval` → `Failure(AppError.Parsing)`;
- `acct` of another account → `Failure(AuthRequired(NotSignedIn))`;
- `video` in the wrapper ≠ [video] → `Failure(AppError.Parsing)`;
- inner token fails the character/length check → `Failure(AppError.Security)`.

None of these sends a request. Otherwise it sends one `POST {BASE_URL}feedback?prettyPrint=false` with the usual
TV-client context and `{"feedbackTokens": [token], "isFeedbackTokenUnencrypted": false, "shouldMerge": false}`.
Success requires a 2xx, no `error` object, and a `feedbackResponses` entry with `isProcessed == true` (SmartTube
ignores the response; we do not). A 2xx without it → `Failure(AppError.Unknown)` (message: endpoint and "not
processed"). Errors otherwise as innertube §3.3's table. The request is a mutation: never retried automatically,
serialised per (account, video) with the existing mutation locks. On success the instance also forgets the
remembered feed-tile progress of (account, video) (innertube §8 note 6), so the player no longer resumes it.

| Method | Endpoint | Payload |
|---|---|---|
| `removeFromHistory` | `feedback` | `feedbackTokens: [token]`, `isFeedbackTokenUnencrypted: false`, `shouldMerge: false` |

**Logging.** The feedback token, the wrapper and the request body are never logged; error messages carry the
endpoint name and status only (innertube AC-30 extended).

**Fixtures.** The synthetic `history` fixture (generator script, innertube §8 note 1) gains: tiles with the token in
`menu`, tiles with it in `onLongPressCommand`, a tile in the real TV shape (no icon, `hideEnclosingContainer`, next
to Play and Watch later entries), a tile with two distinct identified tokens, a tile whose only
feedback item has another icon (e.g. `NOT_INTERESTED`), a tile with an invalid token, an icon-less feedback item
that does not hide the tile, a tile without a menu, and a continuation (scenario `history-continuation`, one
real-shaped tile). `subscriptions`, `playlist-wl` and the home fixtures gain history-shaped menus (AC-1: other methods
ignore them). New synthetic scenarios `history-remove` (processed), `history-remove-unprocessed`
(`isProcessed: false`) and `history-remove-error` (a 2xx `error` body). Tokens are synthetic (`synthFeedbackN…`).
A recording with a real account is not committed (innertube §7 decision 11).

**`:data:youtube-testing`.** `FakeAuthenticatedYouTube` gains `removeFromHistoryResult` and records
`"removeFromHistory(<video>)"` in `calls` (never the token; the received removals are in a separate `removals` list).
`AuthenticatedYouTubeContract` adds: signed out → `AuthRequired` and no request; a `HistoryRemoval` from another
account (supplied by the implementation through the open `removalOfAnotherAccount()`) → `AuthRequired(NotSignedIn)`,
no request.
`FakeContinueWatchingSource` (settable state flow, recorded `refresh`/`remove` calls, settable remove result) is
added for Home tests.

### 3.3 `:core:database` and `LocalWatchHistory` (`:feature:library`)

`WatchHistory.sq` gains `deleteOne: DELETE FROM watch_history WHERE owner = ? AND video_id = ?;` (a query only; the
schema version stays; `library.md` §3.3 lists it).

```kotlin
public interface LocalWatchHistory {
    // … unchanged members …
    /** Deletes the row of [video] for [owner], if any; other owners' rows are untouched. */
    public suspend fun remove(owner: HistoryOwner, video: VideoId)
}
```

### 3.4 `DefaultContinueWatching` (`:feature:library`)

```kotlin
public class DefaultContinueWatching(
    youtube: suspend () -> AuthenticatedYouTube,   // resolved lazily: a guest never creates InnerTube (library AC-27)
    auth: AuthRepository,
    local: LocalWatchHistory,
    changes: HistoryChanges,                         // shared with DefaultPlaybackHistory (below)
    clock: Clock,
    scope: CoroutineScope,                           // the app scope
) : ContinueWatchingSource

/** One finished recording of [video] by [owner]; toString() prints neither the video nor the account. */
public data class RecordingFinished(val owner: HistoryOwner, val video: VideoId)

/** In-process signal between DefaultPlaybackHistory and DefaultContinueWatching (one instance, libraryModule). */
public class HistoryChanges {
    /** Emitted after a recording's last local write and, when signed in, after WatchSession.finish returned. */
    public val recordingFinished: SharedFlow<RecordingFinished>
}
```

The event carries the video (user decision in PR-C1, 2026-12-01): the pending rule of step 3 needs to know which
video finished.

`DefaultPlaybackHistory` gets `changes: HistoryChanges` (a new constructor parameter with a default instance, so
existing tests compile) and emits `RecordingFinished(owner, video)` at the end of each recording that wrote anything, including when
`finish` sent nothing to the account.

**Rule U — unfinished** (normative; the same constants as `DefaultPlaybackHistory.Companion`, no copies):
an item is shown only if it is not live, its duration `d` is known (> 0) and its position `p` satisfies
`MinResume ≤ p ≤ d − CompletedMargin` and `p / d < COMPLETED_FRACTION`. For local rows `p` is the stored position
(a completed row, `position = duration`, is never shown). For account items `p = progress.position ?:
progress.fraction × d`; an account item without progress is not shown.

**Identity.** As `DefaultPlaybackHistory` step 1: every snapshot awaits `auth.loadState.first { it != Loading }`, then
`owner = HistoryOwner.account(id)` or `Guest`. While waiting, `observe` emits `Loading`. On an identity change it
emits `Loading` and drops every in-flight load of the previous identity; a result is applied only for the identity
that requested it, and `Ready.accountId` names that identity.

**Guest.** `local.observe(Guest, limit = 200)` filtered by rule U, newest `updatedAt` first, `take(limit)`;
`removal = null`. It is a live `Flow`: a playback or removal shows up without a reload. No `AuthenticatedYouTube` call.

**Signed-in account.**

1. `history()` (first page only, §7 decision 7) runs when the identity becomes active, on `refresh()`, and after
   `recordingFinished(owner of this account)` (debounced by `RefetchDelay` = 2 s, so the final watch-time ping is
   counted by YouTube first; one load at a time, a newer trigger restarts it).
2. The account's local rows are observed live (`local.observe(owner, 200)`).
3. Merge (§7 decision 9): start from the history videos in server order (non-live `VideoItem`s, de-duplicated by
   video ID, first occurrence wins). Progress: the account's local row wins while it is **newer than the server's**,
   i.e. its `updatedAt` is at or after the start of the fetch that returned the page; then its position and duration
   replace the server progress (a completed local row hides the video). Once a fetch that started after the local
   write returns the video, the server progress is the newer one and is used. **Pending** videos come first, newest local
   `updatedAt` first: a video becomes pending when a recording of it finishes in this process for this identity,
   and stops being pending when a successful fetch that **started after** that recording finished lists it (then
   server order applies), when its local row is completed, or when it is removed. A pending video keeps the server
   item's `removal` if the page has it, else `removal = null` (YouTube may list it only later; stale pages never
   drop it). The pending set is in memory only and cleared on identity change. It belongs to the active identity, not to a
   collector (PR-C2, #78 review): finished recordings are tracked on the app scope even while nobody observes, and
   a collector that subscribes again (e.g. Home recreated) gets the same page and pending videos. Rule U then filters, `take(limit)`.
4. A failed fetch keeps the last `Ready` of the same identity if there is one (stale is better than a jumping
   row), else emits `Failed`. Each video appears at most once in the row (pending or server, never both). `AuthRequired(NotSignedIn)` caused by an identity change emits nothing (the change
   handler reloads).

**Removal** (`remove(accountId, item)`):

- If `accountId` ≠ the active identity → `Failure(AuthRequired(NotSignedIn))`, nothing changes.
- Guest: `local.remove(Guest, item.video.id)` → `Success`.
- Account with `item.removal != null`: `youtube.removeFromHistory(id, removal)`; on `Success` also
  `local.remove(owner, id)`; on `Failure` nothing local changes and the failure is returned.
- Account with `removal == null` (a local-only item, step 3): one `history()` fetch first; if the video now has a
  removal, continue as above; otherwise `Failure(Unavailable(Unsupported))` and nothing changes.
- After a successful removal the video is **suppressed** for that identity in this process until a new recording
  of it starts (a local row of the video written after the removal: a recording writes its first row at its start),
  so an eventually consistent history response cannot bring it back. The next emission no longer
  contains it. At most `MAX_SUPPRESSED` (100) removed videos are remembered per owner; beyond that the oldest
  removal is forgotten first (PR-C2, #78 review).
- Concurrent removals of the same video are serialised; a second one after success returns `Success` without a
  request.

**Logging.** Error types only; no titles, IDs, tokens or account IDs.

### 3.5 Home (`:feature:home`, package `tv.telvy.feature.home`)

```kotlin
/** The Continue watching row. Empty items → the row is hidden. */
public data class ContinueWatchingRow(
    /** Stable for one identity: "cw:i<identityGeneration>" (focus restore never crosses identities). */
    val key: String,
    val items: List<ContinueWatchingItem>,
)

/** The confirm dialog of a removal. */
public data class RemovalPrompt(
    val item: ContinueWatchingItem,
    val signedIn: Boolean,
    val inProgress: Boolean = false,
    /** Set after a failed attempt; the dialog shows it and offers Try again. */
    val error: AppError? = null,
)

public data class HomeUiState(
    val accountLoading: Boolean,
    val personal: PersonalHome?,
    val sections: List<HomeSection>,
    val notice: HomeNotice?,
    /** Null while loading, on failure, or when there is nothing to continue: the row is not shown. */
    val continueWatching: ContinueWatchingRow? = null,
    val removalPrompt: RemovalPrompt? = null,
    /**
     * PR-C2 addition: true once the source settled (`Ready`/`Failed`) for the current identity, or when there is no
     * source (resolution failed, `ContinueWatchingSource.None`); initial focus waits for it at most `RowSettleWait`.
     */
    val continueWatchingSettled: Boolean = false,
)

public class HomeViewModel(
    source: YouTubeSource,
    auth: suspend () -> AuthRepository,
    youtube: suspend () -> AuthenticatedYouTube,
    /** Resolved once, off the main thread, after auth has loaded. Throwing → no row (logged by type). */
    continueWatching: suspend () -> ContinueWatchingSource = { ContinueWatchingSource.None },
    // … unchanged parameters …
) : ViewModel() {
    /** Opens the confirm dialog for [video] of the current row (menu → Remove). */
    public fun requestRemoval(video: VideoId)
    /** Confirm: runs the removal; on success the prompt closes and the row drops the item. */
    public fun confirmRemoval()
    public fun dismissRemoval()
    // refresh() also calls ContinueWatchingSource.refresh().
}
```

**Rules (normative).**

- **Source of truth.** The VM collects `observe(DEFAULT_LIMIT)` for its lifetime. It applies a `Ready` only if its
  `accountId` is the VM's current identity; `Ready` with no items, `Loading` and `Failed` → `continueWatching =
  null`. The VM does not filter or reorder items.
- **Identity change.** In the same emission that clears `personal` (home-personalized §3.4), `continueWatching =
  null` and `removalPrompt = null`. The row key uses an **identity generation** (incremented only on identity
  change, not on chip selection or refresh), so the key is stable for one identity. The open item menu is keyed by
  the row key and closes with it. A removal already sent is not cancelled, but its completion is applied (prompt,
  error, item drop) only if the identity generation is still the one it started in; otherwise it is discarded.
- **Independent of the feed.** The row does not depend on the selected chip, the personal-feed fallback or the
  public sections; a chip change keeps it. `refresh()` refreshes both.
- **Removal flow.** `requestRemoval(id)` (only for an item in the current row) sets `removalPrompt(item,
  signedIn)`. `confirmRemoval()` sets `inProgress = true` and calls `remove(accountId, item)`: `Success` → prompt
  closed, the item is dropped from `continueWatching` at once (without waiting for the source's next emission);
  `Failure` → `inProgress = false`, `error = it` (the item stays). `dismissRemoval()` while `inProgress` does
  nothing (the request is not cancelled half-way); otherwise it closes the prompt. A prompt whose item has
  disappeared from the row (e.g. a refresh) stays until confirmed or dismissed; confirming still removes it.
- **Logging and `toString()`.** `HomeUiState.toString()` adds `continueWatching=<count>` and
  `removalPrompt=<inProgress|error type|open>`; never titles, IDs or tokens (home-personalized AC-26 extended).

**Layout** (all device types; TV, Phone compact, Phone medium/expanded and Desktop as features-public §3.9):

| Mode | Vertical order |
|---|---|
| Guest | Continue watching → trending rows → Refresh |
| Signed-in, fallback | notice → Continue watching → trending rows → Refresh |
| Signed-in, personal | chips → Continue watching → feed rows → (paging item) → Refresh |

- The row is a `ContentRow` with the `SectionHeader` title `home_continue_watching`, `VideoCard(video, progress =
  progress.fraction)` per item, no "All" action, no paging, item key = video ID. While the row is null nothing is
  shown in its place (no skeleton; §7 decision 5).
- Card click opens the video as other Home cards do (TV: player directly, AC-51; Phone/Desktop: `VideoRoute`); the
  player resumes through `PlaybackHistory` (no new argument).
- Each card has `Modifier.itemMenu(…)` (§3.6) with one entry, `continue_watching_remove`. Other Home cards get no
  menu in this task.
- **Confirm dialog** (`TelvyDialog`): title `continue_watching_remove_title`; body
  `continue_watching_remove_account` or `…_guest` with the (branded) title; actions
  `TelvyDialogActions(dismiss = action_cancel, confirm = continue_watching_remove_confirm, confirmTone = Error)`;
  `defaultFocus` = Cancel. `confirmEnabled = false` for `ConfirmGuard` (500 ms) after the dialog appears, so a key
  held or repeated from the menu cannot confirm (`TelvyDialog.inputGuard` guards only Back). While `inProgress` the
  confirm button shows `continue_watching_removing`, both buttons are disabled (additive `dismissEnabled: Boolean =
  true` parameter of `TelvyDialogActions`, screens-restyle §3.1 updated in PR-C2) and Back does nothing. With `error` the `notice` slot shows `TelvyNotice(continue_watching_remove_failed, tone = Error,
  liveRegion = true)` and the confirm label becomes `action_retry`.

**Focus (TV, and Desktop with keyboard focus).**

- **Initial focus**: the first card of the first row, as features-public AC-15 and home-personalized AC-22 were
  before the hero; when the Continue watching row is shown it is that row. The row of a signed-in user usually
  arrives after the feed: initial focus waits until the row has settled (`Ready`/`Failed`) or `RowSettleWait`
  (1 s) has passed since the first feed row became focusable, whichever is first. A row that arrives later never
  moves focus; if the list is still at its top it stays scrolled to the top so the new row is visible.
- **D-pad**: Up from the row → the chips (personal) / the notice action (fallback) / nothing (guest); Down → the
  first card of the next row. Entering Home from the navigation restores the remembered element, else the first card
  of the first row (the hero's `onEnter` rule, retargeted).
- **After removal**: focus goes to the card that now has the removed card's index, else to the new last card; if
  the row became empty (hidden), to the first card of the next row, else to Refresh (Home's empty-state Refresh
  when no row is left at all). The list does not jump: the
  focused card is brought into view with `FocusBleed`.
- **After the menu or dialog closes without removal** (Back, Cancel): focus returns to the invoking card by item
  key; if it has disappeared meanwhile, the "after removal" fallback applies.
- **After playback** (Back from the player): restore by item key. If the played video moved to the front, focus is
  on it at its new index; if it was finished and dropped, focus follows the "after removal" rule.
- **Phone**: no focus handling; removal keeps the scroll position.

### 3.6 Item menu (`:core:ui`, package `tv.telvy.core.ui.component`)

```kotlin
public data class ItemMenuAction(val label: String, val icon: TelvyIcon? = null, val onClick: () -> Unit)

/**
 * Opens a menu for this item on: a long press (touch, mouse primary button held), a secondary (right) click, a held
 * OK/Enter/DpadCenter for at least the platform long-press timeout (ViewConfiguration.longPressTimeoutMillis), the
 * Menu key (KEYCODE_MENU) and the keyboard context-menu key or Shift+F10. A long press never also fires the item's
 * click: the KeyUp/pointer-up that ends it is consumed. Adds a semantics custom action per entry (TalkBack /
 * accessibility) and haptic feedback on touch long press.
 */
@Composable // reads the "More options" label and the platform long-press timeout
public fun Modifier.itemMenu(
    enabled: Boolean = true,
    /** The entries exposed as accessibility custom actions (PR-C2: the menu's entries, invoked directly). */
    actions: List<ItemMenuAction> = emptyList(),
    onOpen: () -> Unit,
): Modifier

/**
 * The menu: a TelvySheet with the default placement (bottom sheet on Phone, side panel on TV/Desktop) titled with
 * [title], one TelvyButton row per action, focus on the first action. Back closes it. The KeyUp of the press that
 * opened it is ignored. Selecting an action closes the menu, then runs the action.
 */
@Composable public fun BoxScope.ItemMenu(title: String, actions: List<ItemMenuAction>, onDismissRequest: () -> Unit)
```

`itemMenu` composes with the existing card `clickable`/`focusHighlight` (no change to `VideoCard`'s signature: the
caller passes it through `modifier`). The menu is a modal layer (`LocalModalOpen`), so app-level key handlers ignore
keys while it is open (Modal rule). On Android 16 Back reaches it through `ModalStack.handleBack()` (not
`ScreenBackHandler`), once per press, as for every modal layer; the same holds for the removal dialog. The custom
actions are "More options" (`item_menu_more_options`, opens the menu) and one per entry of `actions`.
*Amended by [video-card-menu](video-card-menu.md) §3.1:* `ItemMenuAction` gains `busy` and `keepsMenuOpen`, and
`ItemMenu` gains an optional `notice`; existing callers are unchanged.
`ContentRow` gains an optional `listState` (cards-and-rows-restyle §3.3, PR-C2) so Home can scroll a card of the row
into view before focusing it (focus after removal or playback).

### 3.7 Strings (`:core:resources`, en / ru)

| Key | English | Russian |
|---|---|---|
| `home_continue_watching` | Continue watching | Продолжить просмотр |
| `continue_watching_remove` | Remove from watch history | Удалить из истории просмотра |
| `continue_watching_remove_title` | Remove from watch history? | Удалить из истории просмотра? |
| `continue_watching_remove_account` | "%1$s" will be removed from your YouTube watch history on all your devices. | «%1$s» будет удалено из истории просмотра YouTube на всех ваших устройствах. |
| `continue_watching_remove_guest` | "%1$s" will be removed from the watch history on this device. | «%1$s» будет удалено из истории просмотра на этом устройстве. |
| `continue_watching_remove_confirm` | Remove | Удалить |
| `continue_watching_removing` | Removing… | Удаление… |
| `continue_watching_remove_failed` | Couldn't remove the video. Check your connection and try again. | Не удалось удалить видео. Проверьте подключение и попробуйте ещё раз. |
| `item_menu_more_options` | More options | Другие действия |

`item_menu_more_options` is the accessibility label of the menu's custom action group. Cancel and Retry reuse
`action_cancel` and `action_retry`. All `home_hero_*` keys are deleted (§3.8).

### 3.8 Hero removal (`:feature:home`, `:app:shared`, `:core:resources`)

Deleted: `HomeHero.kt` (`HomeHero`, `HeroBackdrop`, `HeroDefaults`, hero keys), `HeroKind`, `HeroItem`,
`HomeUiState.hero` and its derivation and private resume constants in `HomeViewModel`, `HomeTags.HERO*`, the
`HomeScreen` parameters `onPlay`, `onOpenDetails` and `backdropFollowsFocus`, `rememberBackdropFollowsFocus`
(`:app:shared`, expect/actual), the hero tests (`HomeHeroViewModelTest`, `HomeHeroScreenTest`, `HeroTestSupport`,
`TelvyAppHeroUiTest`, `HeroMatchers`) and hero assertions in other tests, and the `home_hero_*` strings.

Kept, behaviour unchanged: the public `FocusMemory` API in `:core:ui` (screens-restyle depends on it); the single
saveable `initialFocusDone` flag (tv-home-hero §8 note 7: a chip change does not move focus); Home's
`contentPadding` parameter and `TelvyApp` passing the overscan padding to it (`HomePadding.kt`), now applied to the
whole foreground (there is no backdrop to draw under it); the D-pad entry `onEnter` rule, retargeted to the first card
of the first row.

### 3.9 Wiring (`:app:shared`)

- `libraryModule`: single `HistoryChanges`; `DefaultPlaybackHistory(…, changes = get())`;
  `single<ContinueWatchingSource> { DefaultContinueWatching(youtube = { io { get() } }, get(), get(), get(),
  get(), appScope) }`.
- `featuresModule`: `HomeViewModel(…, continueWatching = { io { get<ContinueWatchingSource>() } })`. Koin start and
  the first composition still create no `SecureStorage`/`HttpClient`/database (app-shells AC-11).
- `composable<HomeRoute>`: hero callbacks removed; cards keep `openVideoCard(id, directToPlayer = deviceType == Tv)`.

## 4. Acceptance criteria

### 4.0 Implementation PRs

- **PR-C1 — data**: §3.1–3.4 (AC-1…AC-12).
- **PR-C2 — home**: §3.5–3.9 (AC-13…AC-30). Depends on PR-C1.

Tests run offline: data tests with the innertube test environment (real `DefaultAuthRepository`, `MockEngine`,
fixtures); library tests with an in-memory SQLDelight driver, `FakeAuthRepository`, `FakeAuthenticatedYouTube`,
virtual time; Home tests with `FakeContinueWatchingSource`, `FakeYouTubeSource`, `FakeAuthenticatedYouTube`,
`TestDispatcherProvider` and a `RecordingLogSink`; UI tests in `desktopTest` with TV/Phone/Desktop windows
(1920×1080, 360×640, 1280×800 dp) sized with `runDesktopComposeUiTest(w, h)`.

### 4.1 PR-C1 — data and library

- AC-1 Parsing: from the extended `history` fixture, tiles with the token in `menu` and in `onLongPressCommand` get a
  `removal`; the tile with two distinct identified tokens, the tile whose only feedback item has another icon, the
  invalid token and the tile without a menu get `null`;
  entries of `homeFeed`, `subscriptionsFeed` and `playlistEntries` never have a `removal`. `HistoryRemoval.toString()`
  and `FeedEntry.toString()` do not contain the token.
- AC-2 Request: `removeFromHistory(v, r)` sends exactly one `POST …/youtubei/v1/feedback` with the TV-client context,
  `feedbackTokens == [token]`, `isFeedbackTokenUnencrypted == false`, `shouldMerge == false`, the active account's
  token through `GoogleAuth` only (innertube AC-3/AC-7 pattern). `history-remove` → `Success`;
  `history-remove-unprocessed` → `Failure(Unknown)`; `history-remove-error` → `Failure(Parsing)`; HTTP 401 twice →
  `AuthRequired(ReauthRequired)`; `IOException` → `Network` with exactly one request (no retry).
- AC-3 Validation: a malformed wrapper, an unknown version, another `kind` (a page token), a different `video` →
  `Parsing`; another account's removal → `AuthRequired(NotSignedIn)`; an inner token with a forbidden character →
  `Security`; signed out → `AuthRequired(NotSignedIn)`. Zero requests in every case.
- AC-4 Lifecycle and locks: a switch during the call → `AuthRequired(NotSignedIn)`; two concurrent removals of the same
  video are sent in call order, never in parallel (gated `MockEngine`).
- AC-5 Progress cache: after a successful removal, `videoState(v).progress` no longer returns the remembered feed-tile
  progress for that account (innertube §8 note 6); another account's entry is untouched.
- AC-6 Logs: with `Log.minLevel = Verbose`, no log entry or `AppError.message` contains a fixture feedback token,
  wrapper, title or ID; the innertube AC-31 fixture scan covers the new fixtures.
- AC-7 `LocalWatchHistory.remove(owner, v)` deletes only that row: the same video of another owner and other videos of
  the owner stay.
- AC-8 Rule U (guest, table test with 600 s videos): positions 5 s, 10 s, 300 s, 569 s, 570 s (= 0.95), 581 s, a
  completed row and an unknown duration → only 10 s, 300 s and 569 s are shown, newest first (live videos never get
  a local row: `startRecording` is a no-op for them, library §3.4; account live items are covered by AC-9); at most
  `limit` items; `removal == null`; no `AuthenticatedYouTube` is resolved (the factory lambda is never called).
  A new guest playback row appears in the next emission without `refresh()`.
- AC-9 Account merge: server page [A (40 %), B (no progress), C (97 %), D (live), E (30 %)], local rows of the account
  for E (completed, written after the fetch started) and F (120 s of 600, recording of F finished after the fetch
  started), and a guest row G →
  `Ready(acct, [F, A])`: F first (pending) with `removal == null`, A with its server removal, B/C/D filtered, E hidden
  by its newer local row, G never shown. A local row of A at 300 s written **before** the fetch started does not
  replace A's server progress; one written after it does. Two further successful fetches that still do not list F keep F first; a
  fetch started after F's recording that lists F ends pending (server order). A finished recording of A moves A to
  the front with A's removal and the local position.
- AC-10 Refresh: `recordingFinished` of the account triggers one `history()` call after `RefetchDelay` (two finishes
  within it → one call); a finish of another owner triggers none; `refresh()` triggers one; a failing refetch keeps
  the last `Ready`; a failing first fetch emits `Failed`.
- AC-11 Identity: switching A → B with A's `history()` held emits `Loading`, then only `Ready(B, …)`; A's late result is
  never emitted. Sign-out → guest rows. While auth is `Loading`, only `Loading` is emitted and nothing is requested.
- AC-12 Removal: guest → the local row is deleted, `Success`, the item is gone from the next emission. Account with
  removal → `removeFromHistory` then the local row deleted; on `Failure(Network)` the local row stays and the failure
  is returned. A local-only item → one `history()` fetch, then removal with the new token, or
  `Unavailable(Unsupported)` without any change. A stale `accountId` → `AuthRequired(NotSignedIn)`, no call. A refetch
  that still lists the removed video does not bring it back; a new recording of it does. `DefaultPlaybackHistory`
  emits `recordingFinished` exactly once per recording that wrote anything (none when `RecordWatchHistory` is off;
  library AC-10 unchanged).

### 4.2 PR-C2 — Home, menu, hero removal

- AC-13 VM: a `Ready` of the current identity with items → `continueWatching` with key `cw:i<identityGeneration>` and
  the items in source order; empty `Ready`, `Loading`, `Failed` → null; a `Ready` of another identity is ignored.
  Chip selection, refresh and the personal fallback keep the row and its key; `refresh()` calls
  `ContinueWatchingSource.refresh()` once.
- AC-14 VM identity: on switch/sign-out the same emission that clears `personal` has `continueWatching == null` and
  `removalPrompt == null` (Turbine). With A's `remove` held in the fake, switching to B and then releasing it with
  `Success` or `Failure` changes no later state (no prompt, error or row change for B); the call is not cancelled.
  (UI) An open item menu closes on the switch.
- AC-15 VM removal: `requestRemoval` → prompt with `signedIn` per identity; `confirmRemoval` → `inProgress`, then on
  `Success` the prompt is null and the item is gone in the same emission; on `Failure` `error` is set and the item
  stays; `dismissRemoval` during `inProgress` is ignored; `requestRemoval` of an ID not in the row does nothing.
- AC-16 (UI, TV, Phone, Desktop) Layout: with items, the row titled `home_continue_watching` is the first row below the
  chips/notice, its cards show the progress bar; without items there is no row node and no gap. Guest, fallback and
  personal modes follow the §3.5 order.
- AC-17 (UI, TV) Long press: holding OK on a Continue watching card for the long-press timeout opens `ItemMenu` with
  focus on "Remove from watch history" and does **not** navigate; a short OK opens the player (AC-51); the KeyUp of the
  long press does not activate the menu entry; the Menu key opens the menu too. Other Home cards open no menu.
  *Amended by [video-card-menu](video-card-menu.md) AC-8:* focus opens on "Go to channel" (the first entry) and every
  Home video card has a menu; the rest of AC-17 stands.
- AC-18 (UI, Phone) Long tap opens the menu as a bottom sheet (no navigation); a tap opens `VideoRoute`.
- AC-19 (UI, Desktop) Right-click opens the menu; a mouse long press and Shift+F10 on a focused card open it; a click
  opens `VideoRoute`.
- AC-20 (UI) Confirm: choosing Remove closes the menu and shows the `TelvyDialog` with the title, the guest or account
  body containing the video title, Cancel focused; the confirm button is disabled for `ConfirmGuard` (moving focus
  to it and pressing Enter, or invoking its click semantics, within 500 ms does nothing); Cancel/Back closes it with
  no call; Remove calls `remove` once; while in progress both buttons are disabled and show
  `continue_watching_removing`; a failure shows the error notice (live region) and `action_retry`.
- AC-21 (UI, TV) Focus after removal: removing card 2 of 4 focuses the new card 2; removing the last card focuses the
  new last card; removing the only card hides the row and focuses the first card of the next row (or Refresh if none).
  Closing the menu with Back and the dialog with Cancel returns focus to the invoking card.
- AC-22 (UI, TV) Initial focus: with the row `Ready` before the feed, initial focus is its first card; when the row
  arrives within `RowSettleWait` after the feed, initial focus waits and lands on it; when it arrives later, focus stays
  on the feed's first card and the list is scrolled to the top showing the row. Up/Down per §3.5. Entry from the
  navigation without a remembered element focuses the first card of the first row.
- AC-23 (UI, `TelvyApp`, TV) Playback return: open card 2 of the row → player → Back: focus is on the same video (now
  first after the source re-orders it, simulated by the fake); if the fake drops it, the "after removal" rule applies.
- AC-24 (UI) Accessibility: each Continue watching card exposes a custom action "Remove from watch history"; invoking it
  opens the confirm dialog. The dialog has `paneTitle` and heading semantics (TelvyDialog).
- AC-25 Hero removed: no `Hero*`/`hero` symbol remains in `:feature:home` and `:app:shared` main code (source scan);
  no `home_hero_*` key remains in `values`/`values-ru`; `FocusMemory` stays public; features-public AC-15 and
  home-personalized AC-22/AC-24 tests pass with the restored first-card rules.
- AC-26 Strings: all §3.7 keys exist in `values` and `values-ru` (parity test); `HardcodedUiText` passes; the Russian
  locale shows "Продолжить просмотр" and "Удалить из истории просмотра".
- AC-27 Logs: Home and menu tests with `Log.minLevel = Verbose` record no title, video ID, token or account data;
  `HomeUiState.toString()` contains none of them.
- AC-28 Modal rules: while `ItemMenu` or the dialog is open, `LocalModalOpen.isOpen` is true and app-level key handlers
  (voice search, player keys) ignore input; on the `android16Back` path one Back closes one layer.
- AC-29 Dependencies: `:feature:home` adds no module dependency (`verifyFeatureDependencies`), references no
  `:core:database`; `:core:ui` adds none; `verifyYouTubeApiIsolation` passes.
- AC-30 `./gradlew prePr` passes; Kover thresholds hold for `:feature:home`, `:feature:library`, `:core:ui` and
  `:data:youtube-innertube`.

### 4.3 Manual checks (PR-C2 description; need the user's own account)

- TV (emulator and the Philips TV), phone, Desktop: the row shows partially watched videos; play one for a minute,
  Back: it is first with the new progress.
- Signed in: remove one video through the menu; on youtube.com → History it is gone (also confirms the feedback
  endpoint and token path on the real TV response, which the synthetic fixtures cannot).
- Guest: remove one video; it does not come back after an app restart.
- Russian locale: menu and dialog texts fit; long titles ellipsize.

## 5. §3 security checklist

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | Yes | One new endpoint, `https://www.youtube.com/youtubei/v1/feedback`, on the existing host through the existing InnerTube client (`HttpsOnly`, TLS 1.2+, system trust). No server-provided URL is followed: the feedback token is sent as a JSON value only. Response-size cap unchanged. |
| 3.2 Tokens | Yes | No OAuth token handling added; `GoogleAuth` attaches the active account's token. The **feedback token** is server data: it is accepted only from `history()` responses, validated (charset, length, exactly one per tile, AC-1), wrapped and bound to the account and video (AC-3), kept in memory only, never persisted. |
| 3.3 Auth-header isolation | Yes | The removal request is authenticated **only as the active account**: lifecycle snapshot + `AuthAccountKey` + post-response check; a removal produced for another account is refused before any request (AC-3, AC-4); `remove(accountId, …)` refuses a stale identity (AC-12). Guest removal never touches the network. |
| 3.4 Backups | Yes (unchanged) | Only deletes from the existing `watch_history` (private DB, excluded from backups). |
| 3.5 Android components | No | No components, intents or permissions. |
| 3.6 Updates | No | — |
| 3.7 Remote JS | No | Titles shown as plain text. |
| 3.8 Logs | Yes | Feedback tokens, wrappers, request bodies, titles, video and account IDs are never logged; `toString()` redacted (AC-1, AC-6, AC-27). |
| 3.9 Privacy | Yes | Guest and account rows stay separate (hashed owners, identity checks per emission, AC-8, AC-9, AC-11, AC-14); removal is destructive and confirmed, its scope (this device / all devices) is stated in the dialog (AC-20). Fixtures are synthetic: no personal data, no real tokens (AC-6). |
| 3.10 Supply chain | Yes | No new dependencies. |
| 3.11 R8 | Yes | The wrapper reuses the `@Serializable` page-token machinery; release builds in `prePr`. |
| 3.12 DIAL/cast | No | — |

## 6. Dependencies

- **Merged prerequisites**: `library` (PR-L1/L2), `innertube`, `home-personalized` (PR-H1/H2), `screens-restyle` S1
  (`TelvyDialog`, `TelvySheet`, `TelvyNotice`, #67), `tv-home-hero` (#66, removed here), resume from account progress
  (#73) and sign-out progress purge (#74).
- **Parallel work**: TV performance PRs (player overlay, Home row recomposition/stability "F6"). This task keeps
  their assumptions: `ContentRow`/`VideoCard` signatures unchanged, stable item keys (video IDs) and row keys, list
  state as immutable `List`s in `HomeUiState`, no new per-frame state in rows. The implementation rebases on them;
  if F6 changes how Home rows are keyed or held, PR-C2 follows it and updates §3.5.
- **Spec amendments in this spec PR**: `tv-home-hero` (status superseded), `innertube` §2 and §7 decision 6,
  `library` §2 and §3.3, `home-personalized` §3.5 and AC-22/AC-24, `features-public` §3.4, §3.9, AC-15, AC-51,
  `telvy-plan.md` §7 (new task row).
- **Shared files**: `HomeScreen.kt`, `HomeState.kt`, `HomeViewModel.kt`, `TelvyApp.kt`, `FeaturesModule.kt`,
  `LibraryModule`, `AuthenticatedYouTube.kt`, `TvParser.kt`, `InnerTubeAuthenticatedYouTube.kt`, `WatchHistory.sq`,
  `strings.xml` (en/ru), the Home UI tests.

## 7. Resolved decisions

Decisions confirmed by the user (2026-12-01):

1. **Remove = delete from history.** Signed in: from the account's YouTube watch history (reverses innertube §7
   decision 6 for single items only; clear/pause stay out). Guest: the local row.
2. **Source.** Signed in: the account's YouTube history; guest: this device's local history. Unfinished = rule U.
3. **Hero removed** from TV/Desktop Home entirely; `tv-home-hero` is superseded.

Further decisions (proposals accepted, and the open questions of the spec PR answered by the user, 2026-12-01):

4. **Confirmation instead of undo.** The menu entry opens a `TelvyDialog` with Cancel focused; no undo snackbar
   (Home has no snackbar component, and the server removal cannot be undone).
5. **No loading skeleton for the row.** It appears when ready; initial focus waits up to `RowSettleWait` (1 s) so it
   usually lands on the row. A skeleton would reserve space for a row that is often empty (new or guest users).
6. **Row position**: below the chips (personal) / the notice (fallback), above all feed rows, on every chip.
7. **Item limit and paging** (user). At most 20 items (`DEFAULT_LIMIT`), from the first `history()` page only: one
   request per Home open, refresh or finished playback, never further pages.
8. **Library History** (user). No removal menu there in this task; Library stays read-only. Adding `itemMenu` to
   Library History is a follow-up. *Amended by [video-card-menu](video-card-menu.md) §7 decision 1:* Library video
   cards get the item menu with Go to channel only; removal there stays a follow-up.
9. **Just-played videos for a signed-in user** (user). A video just played on this device is shown first (pending),
   even before YouTube's history lists it; the row is de-duplicated by video ID; the local position wins until the
   server's is newer (§3.4 step 3).
10. **Real response shape** (user). The token paths and the `HistoryRemovalIcons` discriminator come from SmartTube
    and synthetic fixtures and stay a **manual check** on the user's real account (§4.3); the implementation may
    inspect one real response locally, without committing it. If the real TV history has no per-item feedback
    token, PR-C1 reports back before switching to another client (web `FEhistory`) for the removal.
    *Result (PR-C1, 2026-12-01, the user's account on a phone, a temporary uncommitted diagnostic that logged only key
    shapes):* every video tile of the TV `FEhistory` carries exactly one feedback token, at path 2
    (`onLongPressCommand`), 98 characters within the allowed set, but its menu item has **no icon**; the feedback
    endpoint has `uiActions.hideEnclosingContainer: true` and a toast action. The coordinator approved the icon-less
    rule of §3.2. One real removal of a video the user chose returned `isProcessed: true`, and the user confirmed the
    video was gone from the YouTube history. The TV client stays; no web `FEhistory` is needed.
