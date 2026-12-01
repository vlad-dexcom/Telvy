# Spec: account-switcher

Task `account-switcher` (user request, 2026-12-01): "давай перенесем выбор/добавление аккаунта в главный nav
drawer, по примеру того как это сделано в SmartTube, чтобы можно было быстро переключаться между разными
пользователями". In English: move choosing and adding an account into the main navigation drawer, as SmartTube
does, so the user can switch quickly between users.
It builds on `auth` ([spec](auth.md): `AuthRepository`, multi-account index, `switchTo`/`switchToGuest`, `signIn`,
`loadState`), `navigation-restyle` ([spec](navigation-restyle.md): `TopLevelNavigation`, TV drawer, focus rules),
`screens-restyle` ([spec](screens-restyle.md): `TelvySheet`, `ModalStack`, platform Back), `settings-feature`
([spec](settings-feature.md): Settings › Accounts), and the identity-change rules of `library`
([spec](library.md) §3.4, §3.7), `home-personalized` ([spec](home-personalized.md)), `continue-watching`
([spec](continue-watching.md) §3.5) and `remote-control` ([spec](remote-control.md) §3.6).
Status: **draft**, waiting for the user's decisions on the open questions (§7). The implementation PR must reference
the `AC-n` IDs below in test names or KDoc and in its description.

## 0. What exists today

- **Several accounts at once are already supported** by the data layer. `AuthRepository` (auth §3.1) keeps up to 10
  accounts (`MAX_ACCOUNTS`) with their own credentials in `SecureStorage`. It exposes `accounts`, `activeAccount`
  (`null` = guest) and `loadState`, and has `switchTo(id)`, `switchToGuest()`, `signIn()` (the TV OAuth device flow; the
  new account becomes active) and `signOut(id)`. Switching makes no network request: it rewrites the index, and the
  next authenticated call uses the new account's token (`GoogleAuthConfig.defaultAccountId`).
- **The only UI for it** is Settings › Accounts (settings-feature AC-10…AC-15): the list with the active marker,
  switch, "Use as guest", sign out with confirmation, "Sign in again", and "Add account" (`SignInRoute`).
- **Every identity-scoped screen already reacts to `activeAccount`**, whoever changes it:
  - Home drops the previous identity's feed and its Continue watching row synchronously, then reloads
    (home-personalized, continue-watching §3.5, `identityGeneration`).
  - Library cancels its pagers and drops every loaded section (library AC-18).
  - A playback recording stops writing when the identity changes (library AC-12).
  - The remote-control coordinator drops a held command if the account changed (remote-control §3.6).
- Detail screens (Video, Channel, Playlist, Search) use only public data (no `AuthRepository` or `AuthenticatedYouTube`
  in `:feature:video`, `:feature:channel`, `:feature:playlist`, `:feature:search`). So a detail screen left on the back
  stack shows nothing that belongs to the previous identity, and the back stack is not reset on a switch (§3.6).
- The navigation chrome shows no account today (navigation-restyle §2 excluded an avatar).

So this task is **UI only**: no change to `:data:auth`, `:data:auth-api` or the storage layout. Size: one
implementation PR, a switcher state holder and sheet in `:feature:auth`, an account entry in
`TopLevelNavigation`, the wiring in `TelvyApp`, one additive Settings parameter, two icons, en/ru strings, and tests.

**SmartTube for reference** (read-only checkout, `smarttubetv`/`common` modules). An account "orb" sits in the browse
title bar next to the search orb (`NavigateTitleView.java:197-201`) and shows the selected account's avatar, or a
generic icon when no account is selected (`:282-297`). A click calls `AccountSelectionPresenter.nextAccountOrDialog()`.
It **cycles** to the next account, with "without account" after the last one, or opens account settings when there are
no accounts (`AccountSelectionPresenter.java:110-131`). A long click opens account settings. A radio-list picker
dialog with "without account" and every account (name + email, active marked) is shown on boot and from menus
(`:55-108`). "Add account" and sign out live in account settings. A switch invalidates caches and rebuilds the browse
sections, with no restart (`YouTubeAccountManager.java:287-291`, `BrowsePresenter.java:1140-1153`). SmartTube also has
"select account on boot" and per-account passwords (`AccountsData.java`). Telvy uses a picker instead of blind
cycling (§7 Q2).

## 1. Goal

From the main navigation, on TV, phone and Desktop, the user sees **who is signed in** (avatar and name, or
"Guest") and with two presses can:

- switch to another signed-in account or to Guest,
- add an account (the existing sign-in screen),
- open Settings › Accounts to manage accounts (sign out, sign in again).

A switch reloads every identity-scoped screen through the existing machinery (§0). Nothing loaded for the previous
identity stays visible, is written for the new one, or is attributed to it.

| Layout (designsystem §3.1) | Account entry |
|---|---|
| TV, collapsible drawer | First item of the drawer, **above Home**. Collapsed: avatar only (32 dp, like a TV icon). Expanded: avatar + name (or "Guest"). |
| Desktop/tablet, NavigationRail (96 dp) | First item of the rail: avatar (24 dp) over the label (name ellipsized, or "Guest"). |
| Desktop, SideMenu (240 dp) | First item: avatar + name in a row. |
| Phone compact, BottomBar | Per §7 Q1. Recommended: a fifth item at the **end** of the bar, avatar over the label "Account". |

Selecting the entry opens the **account picker** (`TelvySheet`):

```
Accounts
 (●) [avatar] Anna                 Active
 ( ) [avatar] Boris
 ( ) [avatar] Google account       Sign in again   ← ReauthRequired
 ( ) [icon]   Guest
 ───────────────
 [+] Add account
 [⚙] Manage accounts
```

## 2. Out of scope

- Any change to the auth data layer, the token storage or the device flow (auth §3).
- Signing out from the picker. Sign out stays a confirmed action in Settings › Accounts (§7 Q4).
- "Select account on boot", a PIN or password per account, parental profiles (SmartTube has them; §7 Q5).
- Per-identity search history, settings or local preferences. They stay app-wide (settings-feature §2; §7 Q6).
- Brand accounts / channel switching inside one Google account (auth §2).
- Switching accounts from the player, from a deep link, from a remote-control command, or by voice. The chrome is
  hidden in the player (features-public §3.1), and remote commands can never touch accounts (remote-control §2, AC-23).
- A "switched to …" toast or notice after a switch.
- Changing destinations or their order (`TopLevelDestination` is unchanged; the account entry is not a destination).

## 3. Public interfaces

Names are normative for semantics. Minor shape changes are allowed if this spec is updated in the same PR.

### 3.1 `:feature:auth` (package `tv.telvy.feature.auth`, additive)

`:feature:auth` already depends only on `:data:auth-api`, `core/*` and libraries (auth AC-41); this stays true.

```kotlin
/** What the navigation entry shows. Never contains tokens; toString() redacts the name. */
public sealed interface AccountEntryState {
    /** auth.loadState is Loading, or the repository is not resolved yet: neutral icon, label "Account". */
    public data object Loading : AccountEntryState
    public data object Guest : AccountEntryState
    public data class SignedIn(
        val displayName: String?,          // null or blank → localized "Google account"
        val avatarUrl: String?,            // already filtered by YouTubeImagePolicy (AC-12)
    ) : AccountEntryState
}

public data class AccountPickerRow(
    val id: String,
    val displayName: String?,
    val email: String?,                    // shown per §7 Q3
    val avatarUrl: String?,                // filtered by YouTubeImagePolicy (AC-12)
    val active: Boolean,
    val reauthRequired: Boolean,
)   // toString() redacts id, displayName and email (AC-11)

public data class AccountPickerState(
    val loading: Boolean,                  // loadState == Loading: TelvyLoading instead of the list
    val rows: List<AccountPickerRow>,      // AuthRepository.accounts order
    val guestActive: Boolean,
    val storageUnavailable: Boolean,       // loadState == StorageUnavailable or !isSecureStorageAvailable()
    val canAddAccount: Boolean,            // !storageUnavailable && accounts.size < MAX_ACCOUNTS (as settings AC-14)
    val switching: Boolean,                // a switch is running: every row is disabled (AC-7)
    val error: Boolean,                    // the last switch failed: "Couldn't switch the account" notice
)

public sealed interface AccountSwitcherEvent {
    public data object OpenSignIn : AccountSwitcherEvent        // Add account / Sign in again → SignInRoute
    public data object OpenAccountSettings : AccountSwitcherEvent
    public data object Close : AccountSwitcherEvent             // after a successful switch, or picking the active row
}

/**
 * App-scoped state holder for the account entry and the picker. [auth] is resolved lazily on the io dispatcher on
 * the first collection (the SecureStorage init must not run on the main thread or before the first frame, AC-24).
 */
public class AccountSwitcherViewModel(
    auth: suspend () -> AuthRepository,
    dispatchers: DispatcherProvider,
) : ViewModel {
    public val entry: StateFlow<AccountEntryState>
    public val picker: StateFlow<AccountPickerState>
    public val events: Flow<AccountSwitcherEvent>               // Channel-backed, consumed once
    public fun onPickerShown()                                  // clears a previous error, refreshes canAddAccount
    public fun select(accountId: String)                        // SignedIn → switchTo; ReauthRequired → OpenSignIn
    public fun selectGuest()
    public fun addAccount()                                     // OpenSignIn only when canAddAccount
    public fun manageAccounts()                                 // OpenAccountSettings
}

/** Round avatar: TelvyImage of [avatarUrl] (YouTube hosts only), else the AccountCircle icon. Decorative. */
@Composable
public fun AccountAvatar(avatarUrl: String?, size: Dp, modifier: Modifier = Modifier)

/**
 * The picker as a [TelvySheet] (title "Accounts"). [onDismissRequest] closes without changes. Rows are acted on
 * only while this sheet is the top modal layer (AC-19). defaultFocus = the active row (Guest row when guest).
 */
@Composable
public fun BoxScope.AccountSwitcherSheet(
    viewModel: AccountSwitcherViewModel,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
)
```

Row anatomy: account and Guest rows are `TelvyRadioRow`s (screens-restyle §3.2: one focus target,
`Role.RadioButton`, `selected` semantics, leading radio) in a `selectableGroup`, with the additive `leading` slot of
§3.4:

- radio (selected = active), then `AccountAvatar` (40 dp, TV 48 dp);
- headline: name, or "Google account" when blank; supporting line: e-mail (§7 Q3);
- trailing: "Active" + `TelvyIcon.Check` on the active row, "Sign in again" on a `ReauthRequired` row;
- the Guest row has the `AccountCircle` icon, the headline "Guest" and the supporting line `settings_accounts_guest_desc`;
- below a divider, two `TelvyActionRow`s: **Add account** (`PersonAdd` icon; disabled with the storage or limit reason as
  its supporting line) and **Manage accounts** (`Settings` icon).

### 3.2 `:app:shared` (internal)

```kotlin
// TopLevelNavigation (navigation-restyle §3.2): additive parameters
internal fun TopLevelNavigation(
    /* existing … */
    account: AccountEntryState? = null,          // null = no account entry (tests, previews)
    onAccountClick: () -> Unit = {},
)
internal const val NavigationAccountTestTag: String = "nav-account"
```

- The account entry is a separate focusable item **outside** the destinations' `selectableGroup`, with
  `Role.Button` and no selected state: it never shows the indicator, the gold content or the filled-icon swap of
  navigation-restyle §3.3. It has the same focus, hover and pressed treatment (ring + `surfaceActive` fill on Remote,
  v2 overlays on Mouse/touch) and the same sizes, padding and spacing as a destination item in the same layout. The
  avatar replaces the 24 dp icon (32 dp on TV).
- Semantics: `contentDescription` = "Account: ‹name›. Switch account" / "Account: Guest. Switch account" /
  "Account" while loading. The name is in semantics also when the collapsed drawer does not draw it.
- Focus (TV, rail, side menu): the entry is part of the navigation's focus group and its Up/Down trap. Up from the
  first destination (Home) reaches it, and Up at the entry keeps focus. `enterOnSelected` is unchanged: a
  directional entry from the content still lands on the **selected destination**, never on the account entry.
  Right from the entry goes to `contentFocusRequester`, like any item. The drawer expands while the entry has focus
  (same group).
- Bottom bar (if §7 Q1 = a): the entry is the last item of the Left/Right trap and has the same 48 × 48 dp minimum
  touch target as the other items (AC-3 of navigation-restyle). Five items share the width.
- `TelvyApp` gets the view model with `koinViewModel<AccountSwitcherViewModel>()` at the app root (one instance per
  activity/window, not per NavHost entry). It passes `entry` to `TopLevelNavigation` and hosts
  `AccountSwitcherSheet` in the root `Box` above the chrome while `pickerOpen` (a `rememberSaveable` boolean) is true.
  `onAccountClick` opens it only when `!LocalModalOpen.current.isOpen` (AC-19). Events:
  - `OpenSignIn` → closes the sheet, then `navigate(SignInRoute) { launchSingleTop = true }`;
  - `OpenAccountSettings` → closes the sheet, then opens Settings › Accounts (§3.3);
  - `Close` → closes the sheet.
  When the sheet closes for any reason (switch, Back, `Esc`, scrim tap), focus goes back to the account entry
  (TV, Desktop), unless navigation moved it to a new screen. On phone in touch mode nothing is focused (as today).
- The entry is shown wherever the chrome is shown today (top-level and detail routes). In the player there is no
  chrome, so there is no entry either.
- Koin: `featuresModule` gains `viewModel { AccountSwitcherViewModel(auth = { withContext(io) { koin.get<AuthRepository>() } }, …) }`,
  the same lazy pattern as Home (`FeaturesModule.kt:54`).

### 3.3 `:feature:settings` (additive)

```kotlin
public fun SettingsScreen(
    /* existing … */
    requestedSection: SettingsSection? = null,   // shown once, then onRequestedSectionShown() is called
    onRequestedSectionShown: () -> Unit = {},
)
```

"Manage accounts" calls `navController.navigateToTopLevel(Settings)` and sets the app's pending
`requestedSection = Accounts`. On TV/Desktop/Medium the Settings view model selects the Accounts section (it already
has `selectSection(section)`). On TV the pane is not entered, so focus stays on the section list at Accounts. On compact phones
`settingsDestinations` also pushes `SettingsSectionRoute("Accounts")` (settings-feature §3.3). Today's Settings
behavior is unchanged when no section is requested.

### 3.4 `:core:ui` (public, appended)

- `TelvyIcon.AccountCircle` (Material Symbols `account_circle`, FILL 0) and `TelvyIcon.PersonAdd` (`person_add`,
  FILL 0), path data like the existing entries; `NOTICE` already covers Material Symbols.
- `TelvyRadioRow(…, leading: (@Composable () -> Unit)? = null)`: an additive slot drawn between the radio and the
  texts (decorative, merged into the row's semantics). Existing callers are unchanged.
  `TelvyActionRow` already has `leading`/`trailing` slots and needs no change.

### 3.5 Strings (`:core:resources`, en + ru)

| Key | en | ru |
|---|---|---|
| `account_entry_label` | Account | Аккаунт |
| `account_entry_description` | Account: %1$s. Switch account | Аккаунт: %1$s. Сменить аккаунт |
| `account_switcher_title` | Accounts | Аккаунты |
| `account_switcher_manage` | Manage accounts | Управление аккаунтами |
| `account_switcher_switch_failed` | Couldn't switch the account. Try again. | Не удалось сменить аккаунт. Попробуйте ещё раз. |
| `account_switcher_loading` | Loading accounts… | Загрузка аккаунтов… |

Reused: `settings_accounts_guest`, `settings_accounts_guest_desc`, `settings_accounts_active`,
`settings_accounts_google_account`, `settings_accounts_sign_in_again`, `settings_accounts_add`,
`settings_accounts_secure_storage_unavailable`, `settings_accounts_limit_reached`. Plain `'` in values (no `\'`,
the Compose resources rule).

### 3.6 Switching rules

1. **One way to switch.** The picker calls only `AuthRepository.switchTo(id)` / `switchToGuest()`. Nothing in the
   picker deletes data, revokes tokens or touches `SecureStorage` directly.
2. **One switch at a time.** While `switch*` runs, `switching = true` and every row ignores selection. The sheet
   closes on success (`Close`). On a `Failure` it stays open, shows the error notice and leaves the list unchanged.
3. **Picking the active row** (or Guest while guest) closes the sheet without a call.
4. **What reloads** follows from `activeAccount`, through the existing rules, with no new reload code:
   - Home: personal feed or public sections, chips, and the Continue watching row (dropped synchronously, then
     reloaded);
   - Library: every section, subscriptions included (dropped and reloaded; account sections show the sign-in prompt
     for Guest);
   - a running playback recording: none can run (the player hides the chrome);
   - remote control: a held command is dropped;
   - InnerTube: the next request carries the new account's token (`defaultAccountId`); the per-account feed-tile
     progress cache is keyed per account (innertube §8 note 6).
   The account entry and the picker update from the same flows.
5. **Back stack.** Not reset: detail screens hold only public data (§0). Top-level destinations keep their saved
   state, and their view models apply the identity rules when they are next shown.
6. **Sign-in from the picker** opens `SignInRoute` over the current screen. On success the new account is active
   (auth §3.1) and the sign-in screen pops back. A re-signed existing account keeps its position.

## 4. Acceptance criteria

**View model (`:feature:auth` commonTest, fake `AuthRepository`, `RecordingLogSink` installed)**

- AC-1 Loading: until `loadState` leaves `Loading`, `entry` is `Loading` and `picker.loading` is true, even though
  `accounts` is empty and `activeAccount` is null. No `switch*`/`signOut` call happens.
- AC-2 Mapping: with accounts [A (SignedIn), B (SignedIn), C (ReauthRequired)] and A active, `picker.rows` lists A, B, C
  in that order, with only A `active` and only C `reauthRequired`, and `guestActive` is false. `entry` is
  `SignedIn(A.displayName, A's allowed avatar)`. With `activeAccount = null`, `entry` is `Guest` and `guestActive` is true.
- AC-3 `select(B)` calls `switchTo(B)` exactly once and emits `Close` after success. `select(A)` (active) makes no
  call and emits `Close`.
- AC-4 `selectGuest()` calls `switchToGuest()` once and emits `Close`. When already guest, it makes no call and emits `Close`.
- AC-5 `select(C)` (ReauthRequired) calls no `switch*` and emits `OpenSignIn`.
- AC-6 A `Failure` from `switchTo` sets `error = true`, emits no `Close`, and leaves `rows`/`entry` unchanged.
  `onPickerShown()` clears the error.
- AC-7 Single flight: while a `switchTo(B)` is suspended, `select(C)`, `select(B)` and `selectGuest()` cause no further
  `switch*` call, and `switching` is true until it completes.
- AC-8 `addAccount()` emits `OpenSignIn` only when `canAddAccount`. `canAddAccount` is false with 10 accounts or when
  `isSecureStorageAvailable()` is false, and the picker then shows the matching reason (as settings AC-14).
- AC-9 `manageAccounts()` emits `OpenAccountSettings`.
- AC-10 `loadState = StorageUnavailable`: `entry = Guest`, `rows` empty, `storageUnavailable` and `!canAddAccount`.
- AC-11 Privacy: over the whole test class at `Verbose`, no log line contains an account ID, name, e-mail or avatar URL.
  `toString()` of `AccountEntryState`, `AccountPickerRow` and `AccountPickerState` contains none of them.
- AC-12 Avatars: an avatar URL that `YouTubeImagePolicy` rejects (for example a DeArrow host, `http://`, a look-alike
  host, an IP literal) becomes `avatarUrl = null` in `entry` and in `rows`, so `AccountAvatar` shows the icon and no
  image request is made. Allowed hosts (`yt3.ggpht.com`, `lh3.googleusercontent.com`) are passed through.

**Navigation entry (`:app:shared` desktopTest, Compose UI tests next to `TelvyAppLayoutUiTest`)**

- AC-13 (TV 960×540) `nav-account` is above `nav-item-Home` in the drawer. Collapsed: it draws only the avatar
  (no name text drawn), and its semantics contain the name. Expanded (focus in the drawer): the name is drawn. With
  Guest it shows the `AccountCircle` icon and "Guest".
- AC-14 (TV) Focus: Up from Home focuses `nav-account`, and Up again keeps it there. Left from the content still
  focuses the selected destination (navigation-restyle AC-18 unchanged). Right from `nav-account` enters the content
  (navigation-restyle AC-19). The drawer is expanded while `nav-account` is focused.
- AC-15 (Desktop 800 dp and 1280 dp) The entry is the first item of the rail (avatar over label) and of the side menu
  (avatar + name). A mouse click opens the picker, and hover shows the v2 hover overlay.
- AC-16 (Phone 360×640, if §7 Q1 = a) The bar has five items, the entry is last, every item is ≥ 48 × 48 dp, and a
  tap opens the picker as a bottom sheet.
- AC-17 The entry never draws `nav-indicator-*`, is not `selected` in semantics and has `Role.Button`. The existing
  `TopLevelNavigation` tests (navigation-restyle AC-1…AC-23) pass with the entry present, and with `account = null`
  the layout is exactly as before.

**Picker (`:app:shared` / `:feature:auth` desktopTest)**

- AC-18 TV/Desktop: the picker opens as a `TelvySheet` side panel, and on compact phones as a bottom sheet. The initial
  focus is on the active row (Guest row when guest). D-pad Up/Down moves through rows and actions, and Back/`Esc`
  closes the sheet with no `switch*` call. After the sheet closes, focus is on `nav-account` (TV, Desktop). On
  Android 16+, a platform Back through `OnBackPressedDispatcher` closes it (Robolectric, as `ModalBackDispatcherTest`).
- AC-19 Modal safety:
  - While another `TelvyDialog`/`TelvySheet` is open (for example the Settings sign-out confirmation),
    clicking or pressing Enter on `nav-account` does not open the picker.
  - With an `alwaysOnTop` dialog (the remote pairing prompt) shown above the open picker, Enter, a click or a tap on
    a picker row causes no `switch*` call and no event.
  - After that dialog closes, the picker gets focus back on its default row.
- AC-20 Switch end-to-end (fakes: `AuthRepository`, a recording `YouTubeSource`/`AuthenticatedYouTube`): with Home
  showing account A's feed, picking B in the picker leaves no item loaded as A in Home's state, and the next Home
  request is made as B. Library state has no section loaded as A. The existing identity tests (home-personalized,
  continue-watching AC-*, library AC-18) remain the detailed contract.
- AC-21 "Add account" navigates to `SignInRoute` and closes the picker. A successful fake sign-in pops back, and
  the entry shows the new account. "Sign in again" on a `ReauthRequired` row does the same.
- AC-22 "Manage accounts" shows Settings with the Accounts section selected (TV/Desktop), or
  `SettingsSectionRoute("Accounts")` on top of Settings (compact phone). Opening Settings from the navigation item
  without a request keeps the previously selected section (settings-feature behaviour unchanged).
- AC-23 Settings › Accounts is unchanged: settings-feature AC-10…AC-15 pass.

**Startup, strings, icons**

- AC-24 Startup: composing the app does not resolve `AuthRepository` on the main thread (the `auth` supplier is
  invoked on `dispatchers.io`, asserted with a test dispatcher). The entry shows `Loading` until `loadState` is
  `Loaded`/`StorageUnavailable`, and the first frame does not wait for it.
- AC-25 Every string of §3.5 exists in `values` and `values-ru` with matching format arguments (`StringsTest`).
- AC-26 `TelvyIcon.AccountCircle` and `PersonAdd` build an `ImageVector` with non-empty path data (the existing
  parameterised icon test).

**Manual check (implementation PR, emulator and the real TV)**

- Two real accounts: switching from the drawer reloads Home (personal shelves + Continue watching) and Library
  (history, subscriptions) for the other account, and Guest shows public Home only.
- Add a third account from the picker with the device code flow.
- TV remote: Up from Home reaches the entry, OK opens the picker, Back closes it, and focus returns to the entry.

## 5. §3 security checklist (telvy-plan.md §3)

| § | Applies | How |
|---|---|---|
| 3.1 Network | Yes (indirect) | No new network code. Switching makes no request. Avatars load only through the `:core:ui` Coil loader with `YouTubeImagePolicy` (HTTPS, `*.ytimg.com`, `*.ggpht.com`, `yt[0-9]/lh[0-9].googleusercontent.com`). URLs it rejects are dropped before reaching the loader (AC-12), and DeArrow hosts, which `bestFor` would accept for thumbnails, are rejected for avatars. |
| 3.2 Tokens | Yes (negative) | The feature sees only `Account` (ID, name, e-mail, avatar) and `AccountStatus`. No token, `Secret` or `SecureStorage` access in `:feature:auth`'s switcher or `:app:shared` (auth AC-41 dependency rule stays). |
| 3.3 Auth-header isolation | No change | The active account only changes `defaultAccountId`; the `GoogleAuth` allow-list is untouched. |
| 3.4 Backups | No | Nothing new is persisted. `pickerOpen` is UI state only. |
| 3.5 Android components | Yes (negative) | No new component, intent or deep link. Accounts cannot be switched from an intent, a deep link, a voice query or a remote-control command (remote-control §2, AC-23 unchanged). |
| 3.6 Updates | No | — |
| 3.7 Remote JS | No | — |
| 3.8 Logs | Yes | No account ID, name, e-mail or avatar URL in logs or `toString()` (AC-11). Switch failures are logged by error type only. |
| 3.9 Privacy | Yes | The data of each identity stays separate through the existing rules (§3.6 rule 4, AC-20). No switch while a security-sensitive dialog is shown: the entry is inert while any modal is open, and picker rows are inert unless the picker is the top layer, so the remote pairing prompt (`alwaysOnTop`) or a destructive confirmation always wins (AC-19). Remote-control held commands are dropped on a switch (remote-control §3.6). E-mail visibility per §7 Q3. Search history stays app-wide (§2, §7 Q6). |
| 3.10 Supply chain | No | No new dependency. The two icons are Material Symbols path data (already attributed). |
| 3.11 R8 | No | — |
| 3.12 DIAL/cast | Yes (negative) | Pairings are device-wide: `:data:remote` does not depend on auth (remote-control AC-23), so a switch never changes pairings. A switch is impossible while the pairing prompt is up (AC-19). |

## 6. Dependencies

- `:feature:auth`: unchanged module dependencies (`:data:auth-api`, `:core:*`).
- `:app:shared`: already depends on `:feature:auth`, `:feature:settings`, `:data:auth-api`.
- `:feature:settings`: the additive `requestedSection` parameter only.
- `:core:ui`: two icons and the additive `leading` slots (§3.4).
- Specs amended in this PR: `navigation-restyle` (§2, §3.2 note), `settings-feature` (§1, §3.5 note), `auth` (§2),
  `library` (§2), `home-personalized` (header note), `telvy-plan.md` §7 (task row).
- Parallel work: `TopLevelNavigation` gains parameters with defaults, so other branches touching the chrome rebase
  without conflicts in call sites.

## 7. Open questions (recommendations)

1. **Phone placement.**
   - a) **Recommended:** a fifth item at the end of the bottom bar (avatar over "Account"), like YouTube's "You" tab.
   - b) Avatar only inside the Settings tab.
   - c) An avatar button at the top of Home only (not visible on other tabs).
2. **What a click does.**
   - **Recommended:** open the picker, two presses to switch, with the active account visible before committing.
   - The SmartTube behaviour is to cycle to the next account on each click, with the picker on long-press. It
     switches blindly and reloads Home on every press, which is costly with several accounts.
3. **Show e-mails in the picker?**
   - **Recommended:** yes, as the secondary line (the same as Settings › Accounts), because two accounts can have
     the same display name.
   - The drawer itself shows only the name.
   - Alternative: hide e-mails on TV (a shared screen).
4. **Settings › Accounts.**
   - **Recommended:** keep it unchanged as the place to sign out (with confirmation) and to sign in again. The picker
     links to it with "Manage accounts".
   - Alternative: add sign-out to the picker, which needs a confirmation dialog there too.
5. **Select account on boot / PIN per account** (SmartTube features). **Recommended:** out of scope now, possible
   follow-up tasks.
6. **Per-identity search history.**
   - Today search history is app-wide, so with quick switching another user sees it.
   - **Recommended:** out of scope here, but worth a follow-up (`search-history-per-identity`) if the TV is shared.
7. **Position on TV.**
   - **Recommended:** at the top of the drawer, above Home, like Google TV profiles and near SmartTube's
     title-bar orb.
   - Alternative: at the bottom, below Settings.
8. **Guest row position.** **Recommended:** after the accounts (SmartTube lists "without account" first).
