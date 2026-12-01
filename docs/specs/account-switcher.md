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
Status: **accepted**. The user decided every open question (2026-12-01); decisions are in §7. The implementation PR
must reference the `AC-n` IDs below in test names or KDoc and in its description.

## 0. What exists today

- **Several accounts at once are already supported** by the data layer. `AuthRepository` (auth §3.1) keeps up to 10
  accounts (`AuthRepository.MAX_ACCOUNTS`, moved into `:data:auth-api` by this task so that `:data:auth`, Settings and
  the switcher share one constant) with their own credentials in `SecureStorage`. It exposes `accounts`, `activeAccount`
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

So this task is **UI only**: no behaviour change in `:data:auth` or `:data:auth-api` and none to the storage layout.
The only data-layer edits are the shared `MAX_ACCOUNTS` constant and KDoc that `switchToGuest()` cannot fail. Size: one
implementation PR: a switcher state holder, sheet and switch notice in `:feature:auth`, an account entry in
`TopLevelNavigation`, the wiring in `TelvyApp`, one additive Settings parameter, two icons, en/ru strings, and tests.

**SmartTube for reference** (read-only checkout, `smarttubetv`/`common` modules). An account "orb" sits in the browse
title bar next to the search orb (`NavigateTitleView.java:197-201`) and shows the selected account's avatar, or a
generic icon when no account is selected (`:282-297`). A click calls `AccountSelectionPresenter.nextAccountOrDialog()`.
It **cycles** to the next account, with "without account" after the last one, or opens account settings when there are
no accounts (`AccountSelectionPresenter.java:110-131`). A long click opens account settings. A radio-list picker
dialog with "without account" and every account (name + email, active marked) is shown on boot and from menus
(`:55-108`). "Add account" and sign out live in account settings. A switch invalidates caches and rebuilds the browse
sections, with no restart (`YouTubeAccountManager.java:287-291`, `BrowsePresenter.java:1140-1153`). SmartTube also has
"select account on boot" and per-account passwords (`AccountsData.java`). Telvy follows the SmartTube click (cycle) and long click
(picker instead of account settings), and adds a visible notice and a double-click guard (§7 decision 2).

## 1. Goal

From the main navigation on **TV and Desktop**, the user sees **who is signed in** (avatar and name, or "Guest") and
can:

- **press the entry once to switch to the next account** (SmartTube behaviour). The order is the signed-in accounts
  in list order, then Guest, then the first account again. A notice says which account is now active;
- **hold it (long press, Menu key, right-click) to open the account picker** to choose any account or Guest, add an
  account (the existing sign-in screen), or open Settings › Accounts to manage accounts (sign out, sign in again).

On the **phone** nothing changes: accounts are switched only in Settings › Accounts (§7 decision 1).

A switch reloads every identity-scoped screen through the existing machinery (§0). Nothing loaded for the previous
identity stays visible, is written for the new one, or is attributed to it.

| Layout (designsystem §3.1) | Account entry |
|---|---|
| TV, collapsible drawer | First item of the drawer, **above Home**. Collapsed: avatar only (32 dp, like a TV icon). Expanded: avatar + name (or "Guest"); never the e-mail. |
| Desktop, NavigationRail (96 dp) | First item of the rail: avatar (24 dp) over the label (name ellipsized, or "Guest"). |
| Desktop, SideMenu (240 dp) | First item: avatar + name in a row. |
| Desktop, BottomBar | Desktop never lays out a bottom bar (designsystem §3.1: rail below Expanded width); `TopLevelNavigation` ignores `account` in a bottom bar anyway. |
| Phone, any layout | None (§7 decision 1). |

Input on the entry:

| Input | TV remote | Desktop |
|---|---|---|
| Switch to the next account | OK / D-pad Center / Enter (short press) | left click, Enter/Space |
| Open the picker | OK held for the long-press timeout, Menu key | right-click, mouse long press, Shift+F10, context-menu key |
| No signed-in account (only Guest, or only accounts that need to sign in again) | short press opens the picker (with **Add account**) | same |

The **account picker** (`TelvySheet`, side panel):

```
Accounts
 (●) [avatar] Anna                   ✓
              anna@example.com
 ( ) [avatar] Boris
              boris@example.com
 ( ) [avatar] Google account                         ← ReauthRequired
              carol@example.com
              Sign in again
 ( ) [icon]   Guest
 ───────────────
 [+] Add account
 [⚙] Manage accounts
```

The **switch notice**: a non-focusable `TelvyNotice` that reads "Switched to Boris" or "Switched to Guest", shown for
3 s after every switch made from the entry or the picker.

## 2. Out of scope

- Any change to the auth data layer, the token storage or the device flow (auth §3).
- An account entry on the phone (bottom bar, rail, Home), §7 decision 1.
- Signing out from the picker. Sign out stays a confirmed action in Settings › Accounts (§7 decision 4).
- "Select account on boot", a PIN or password per account, parental profiles. SmartTube has them; they are
  follow-ups (§7 decision 5).
- Per-identity search history, settings or local preferences. They stay app-wide (settings-feature §2), and
  per-identity search history is a follow-up (§7 decision 6).
- Brand accounts / channel switching inside one Google account (auth §2).
- Switching accounts from the player, from a deep link, from a remote-control command, or by voice. The chrome is
  hidden in the player (features-public §3.1), and remote commands can never touch accounts (remote-control §2, AC-23).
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
        val avatarUrl: String?,            // already filtered by YouTubeImagePolicy (AC-15)
    ) : AccountEntryState
}

public data class AccountPickerRow(
    val id: String,
    val displayName: String?,
    val email: String?,                    // shown in the picker only (§7 decision 3)
    val avatarUrl: String?,                // filtered by YouTubeImagePolicy (AC-15)
    val active: Boolean,
    val reauthRequired: Boolean,
)   // toString() redacts id, displayName and email (AC-14)

public data class AccountPickerState(
    val loading: Boolean,                  // loadState == Loading: TelvyLoading instead of the list
    val rows: List<AccountPickerRow>,      // AuthRepository.accounts order
    val guestActive: Boolean,
    val storageUnavailable: Boolean,       // loadState == StorageUnavailable or !isSecureStorageAvailable()
    val canAddAccount: Boolean,            // !storageUnavailable && accounts.size < AuthRepository.MAX_ACCOUNTS (settings AC-14)
    val switching: Boolean,                // a switch is running: rows ignore selection (AC-6)
    val error: Boolean,                    // the last picker switchTo failed: "Couldn't switch the account" notice
)

/** The switch notice (§3.6 rule 5). Holds the display name only, never the e-mail or ID; toString() redacts it. */
public sealed interface SwitchNotice {
    public data class Switched(val displayName: String?) : SwitchNotice   // null/blank → "Google account"
    public data object SwitchedToGuest : SwitchNotice
    public data object Failed : SwitchNotice                                // only from a cycle switchTo
}

public sealed interface AccountSwitcherEvent {
    public data object OpenPicker : AccountSwitcherEvent        // cycle() with no signed-in account
    public data object OpenSignIn : AccountSwitcherEvent        // Add account / Sign in again → SignInRoute
    public data object OpenAccountSettings : AccountSwitcherEvent
    public data object ClosePicker : AccountSwitcherEvent       // after a successful picker switch, or picking the active row
}

/**
 * App-scoped state holder for the account entry, the picker and the switch notice. [auth] is resolved on the io
 * dispatcher in a coroutine started when the view model is created (the SecureStorage init must not run on the main
 * thread or before the first frame, AC-29). Timing (guard, notice duration) uses the view model's coroutine time, so tests use virtual time.
 */
public class AccountSwitcherViewModel(
    auth: suspend () -> AuthRepository,
    dispatchers: DispatcherProvider,
) : ViewModel {
    public val entry: StateFlow<AccountEntryState>
    public val picker: StateFlow<AccountPickerState>
    public val notice: StateFlow<SwitchNotice?>
    public val events: Flow<AccountSwitcherEvent>               // Channel-backed, consumed once

    /** Short press on the entry: switch to the next identity of the cycle (§3.6 rules 2–4), or OpenPicker. */
    public fun cycle()
    public fun onPickerShown()                                  // clears a previous error, refreshes canAddAccount
    public fun select(accountId: String)                        // SignedIn → switchTo; ReauthRequired → OpenSignIn
    public fun selectGuest()
    public fun addAccount()                                     // OpenSignIn only when canAddAccount
    public fun manageAccounts()                                 // OpenAccountSettings

    public companion object {
        public val CYCLE_GUARD: Duration = 1.seconds            // §3.6 rule 3
        public val NOTICE_DURATION: Duration = 3.seconds        // §3.6 rule 5
    }
}

/** Round avatar: TelvyImage of [avatarUrl] (YouTube hosts only), else the AccountCircle icon in [tint]. Decorative. */
@Composable
public fun AccountAvatar(avatarUrl: String?, size: Dp, modifier: Modifier = Modifier, tint: Color = onSurfaceVariant)

/**
 * The picker as a [TelvySheet] (title "Accounts", side panel). [onDismissRequest] closes without changes. Rows are
 * acted on only while this sheet is the top modal layer (AC-24: `LocalModalOpen.current.isTop(LocalModalLayer.current)`,
 * §3.4). Its modifier carries `itemMenuKeyGuard()` (§3.4), so the held OK that opened it never activates a row.
 * defaultFocus = the active row (Guest row when guest).
 */
@Composable
public fun BoxScope.AccountSwitcherSheet(
    viewModel: AccountSwitcherViewModel,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
)

/** The switch notice as a polite live-region TelvyNotice; draws nothing when [notice] is null. Never focusable. */
@Composable
public fun AccountSwitchNotice(notice: SwitchNotice?, modifier: Modifier = Modifier)

/** Test tags; rows are tagged by position (`row(index)`), never by account ID. */
public object AccountSwitcherTags
```

Row anatomy: account and Guest rows are `TelvyRadioRow`s (screens-restyle §3.2: one focus target,
`Role.RadioButton`, `selected` semantics, leading radio) in a `selectableGroup`, with the additive `leading` slot of
§3.4:

- radio (selected = active), then `AccountAvatar` (40 dp, TV 48 dp);
- headline: the name, or "Google account" when it is blank; supporting line: the e-mail (§7 decision 3), plus a
  second line "Sign in again" on a `ReauthRequired` row;
- trailing (the additive `TelvyRadioRow` `trailing` slot, §3.4): `TelvyIcon.Check` in `primary` on the active row
  (no "Active" text: the side panel is narrow and a text tag squeezed the e-mail; the radio and `selected` semantics
  already state it);
- the Guest row comes **after** the accounts (§7 decision 8): `AccountCircle` icon, headline "Guest",
  supporting line `settings_accounts_guest_desc`;
- below a divider, two `TelvyActionRow`s: **Add account** (`PersonAdd` icon; disabled with the storage or limit
  reason as its supporting line) and **Manage accounts** (`Settings` icon).

### 3.2 `:app:shared` (internal)

```kotlin
// TopLevelNavigation (navigation-restyle §3.2): additive parameters
internal fun TopLevelNavigation(
    /* existing … */
    account: AccountEntryState? = null,          // null = no account entry (phone, tests, previews)
    onAccountClick: () -> Unit = {},             // short press: AccountSwitcherViewModel.cycle()
    onAccountMenu: () -> Unit = {},              // long press / Menu / right-click / Shift+F10: open the picker
)
internal const val NavigationAccountTestTag: String = "nav-account"
```

- `account` is honoured only for `NavigationRail` and `SideMenu` (including the TV drawer). `TelvyApp` passes
  `null` when `deviceType == DeviceType.Phone` (it does not even create the view model there), and `BottomBar`
  ignores it. A fourth additive parameter `accountFocusRequester: FocusRequester? = null` lets `TelvyApp` return focus
  to the entry when the picker closes.
- The account entry is a separate focusable item **outside** the destinations' `selectableGroup`, with
  `Role.Button` and no selected state. It never shows the indicator, the gold content or the filled-icon swap of
  navigation-restyle §3.3. It has the same focus, hover and pressed treatment as a destination item (ring +
  `surfaceActive` fill on Remote, v2 overlays on Mouse), and the same sizes, padding and spacing. The avatar takes the
  place of the 24 dp icon (32 dp on TV).
- The click is the item's `clickable` (it fires on KeyUp or pointer-up). The menu uses `Modifier.itemMenu(onOpen =
  onAccountMenu)` from continue-watching §3.6. That modifier opens on a held OK/Enter/DpadCenter for the platform
  long-press timeout, the Menu key, a secondary click, a mouse long press and Shift+F10. A long press never also fires
  the click, and the held key's auto-repeat never reaches the item as clicks, so holding OK cannot cycle accounts.
  The semantics get the long-click action as well.
- Semantics: `contentDescription` = "Account: ‹name›. Press to switch to the next account, hold to choose" (or
  "Guest" in place of the name), and "Account" while loading. The name is in semantics also when the collapsed drawer
  does not draw it.
- Focus: the entry is part of the navigation's focus group and its Up/Down trap. Up from the first destination
  (Home) reaches it, and Up at the entry keeps focus. `enterOnSelected` is unchanged: a directional entry from the
  content still lands on the **selected destination**, never on the account entry, so a stray Left followed by OK
  cannot switch accounts. Right from the entry goes to `contentFocusRequester`. The drawer stays expanded while the
  entry has focus, so the current name is visible before every press.
  *navigation-restyle §3.8 (modal drawer):* the expanded drawer dims the content with a scrim. The entry sits on the
  scrim like every drawer item (no panel background since the user's amendment), Right and Back from it close the drawer like any item, and the picker sheet and the switch notice
  are drawn above the scrim.
- `TelvyApp` gets the view model with `koinViewModel<AccountSwitcherViewModel>()` at the app root (one instance per
  activity or window, not per NavHost entry). Only on TV and Desktop does it pass `entry` to `TopLevelNavigation` and
  host the following in the root `Box` above the chrome:
  - `AccountSwitcherSheet`, while `pickerOpen` (a `rememberSaveable` boolean) is true;
  - `AccountSwitchNotice`, at the content's top end, inside the TV overscan `contentPadding`. After a cycle switch
    focus stays on the entry, so the TV drawer is expanded (240 dp); a notice at the top start would cover it.

  The notice does not register in the `ModalStack`, never takes focus and does not block keys or pointer input
  outside its bounds. It is not shown over the player (no chrome there).
- `onAccountClick` and `onAccountMenu` do nothing while `LocalModalOpen.current.isOpen` (AC-24).
- Events:
  - `OpenPicker` → `pickerOpen = true`;
  - `OpenSignIn` → closes the picker, then `navigate(SignInRoute) { launchSingleTop = true }`;
  - `OpenAccountSettings` → closes the picker, then opens Settings › Accounts (§3.3);
  - `ClosePicker` → closes the picker.

  When the picker closes for any reason (switch, Back, `Esc`, scrim click), focus goes back to the account entry,
  unless navigation moved it to a new screen. After a cycle switch, focus stays on the entry.
- The entry is shown wherever the chrome is shown today (top-level and detail routes). In the player there is no
  chrome, so there is no entry either.
- Koin: `featuresModule` gains `viewModel { AccountSwitcherViewModel(auth = { withContext(io) { koin.get<AuthRepository>() } }, …) }`,
  the same lazy pattern as Home (`FeaturesModule.kt:54`).

### 3.3 `:feature:settings` (additive)

```kotlin
public fun SettingsScreen(
    /* existing … */
    requestedSection: SettingsSection? = null,   // selected once, then onRequestedSectionShown() is called
    onRequestedSectionShown: () -> Unit = {},
    remoteControlSection: (@Composable () -> Unit)? = null,   // existing; stays last for trailing-lambda callers
)
```

"Manage accounts" calls `navController.navigateToTopLevel(Settings)` and sets the app's pending
`requestedSection = Accounts`. The Settings view model then selects the Accounts section with its existing
`selectSection(section)`. On TV the pane is not entered, so focus stays on the section list at Accounts. With no
requested section, Settings behaves as today. On the phone Settings › Accounts is unchanged, and
it is the only switcher there.

### 3.4 `:core:ui` (public, appended)

- `TelvyIcon.AccountCircle` (Material Symbols `account_circle`, FILL 0) and `TelvyIcon.PersonAdd` (`person_add`,
  FILL 0), with path data like the existing entries. `NOTICE` already covers Material Symbols.
- `TelvyRadioRow(…, leading: (@Composable () -> Unit)? = null, trailing: (@Composable () -> Unit)? = null)`: additive
  slots, `leading` between the radio and the texts, `trailing` after the texts (decorative, merged into the row's
  semantics). Existing callers are unchanged. `TelvyActionRow` already has `leading`/`trailing` slots.
- **Held-OK hook** (reviewer nit): `@Composable public fun Modifier.itemMenuKeyGuard(): Modifier`. Put on the layer an
  `itemMenu` long press opened (the picker's `TelvySheet`, `ItemMenu`); it consumes the repeats and the KeyUp of the
  OK/Enter/DpadCenter key whose long press opened it, so the held key never activates the row that took focus, and
  forgets the key when it leaves the composition. `ItemMenu` uses it instead of the former internal `ItemMenuKeys`.
- **Per-window held key** (nit from #79): the held key lives in the window's `ModalStack` (internal `HeldMenuKey`),
  not in a process-wide object. `TelvyApp` creates one stack per window, so two Desktop windows never share a held key.
- `public val LocalModalLayer: ProvidableCompositionLocal<ModalLayerToken?>`: provided by `TelvyDialog`/`TelvySheet`
  to their content (null outside one), so content can act only while `LocalModalOpen.current.isTop(layer)` (AC-24).

### 3.5 Strings (`:core:resources`, en + ru)

| Key | en | ru |
|---|---|---|
| `account_entry_label` | Account | Аккаунт |
| `account_entry_description` | Account: %1$s. Press to switch to the next account, hold to choose | Аккаунт: %1$s. Нажмите, чтобы переключиться на следующий, удерживайте, чтобы выбрать |
| `account_switcher_title` | Accounts | Аккаунты |
| `account_switcher_manage` | Manage accounts | Управление аккаунтами |
| `account_switcher_loading` | Loading accounts… | Загрузка аккаунтов… |
| `account_switched_to` | Switched to %1$s | Выбран аккаунт %1$s |
| `account_switched_to_guest` | Switched to Guest | Выбран режим гостя |
| `account_switcher_switch_failed` | Couldn't switch the account. Try again. | Не удалось сменить аккаунт. Попробуйте ещё раз. |

Reused: `settings_accounts_guest`, `settings_accounts_guest_desc`, `settings_accounts_active`,
`settings_accounts_google_account`, `settings_accounts_sign_in_again`, `settings_accounts_add`,
`settings_accounts_secure_storage_unavailable`, `settings_accounts_limit_reached`. Values use a plain `'` (no `\'`),
as Compose resources require.

### 3.6 Switching rules

1. **One way to switch.** The entry and the picker call only `AuthRepository.switchTo(id)` / `switchToGuest()`.
   Nothing here signs in, signs out, deletes data, revokes tokens or touches `SecureStorage` directly.
2. **Cycle order.** The cycle is the `SignedIn` accounts in `AuthRepository.accounts` order, followed by Guest.
   `cycle()` switches from the current identity (the active account, or Guest) to the next one, wrapping from Guest
   to the first account. `ReauthRequired` accounts are skipped, because they cannot be switched to. With no `SignedIn`
   account (none, only `ReauthRequired` ones, or `StorageUnavailable`), `cycle()` emits `OpenPicker` and switches
   nothing. While `loadState` is `Loading`, `cycle()` does nothing.
3. **Double-click guard.** A switch, from the entry or the picker, is accepted only when no switch is in flight and
   at least `CYCLE_GUARD` (1 s) has passed since the previous accepted switch **completed**. Presses inside the guard are
   ignored, not queued. So an accidental double press moves one step, while a user who wants the account after next
   presses again once the notice has appeared. The picker rows are disabled (`switching`) while a switch is in flight.
4. **Picker.** Picking a `SignedIn` non-active row calls `switchTo(id)`, and the picker closes on success
   (`ClosePicker`). Picking the active row (or Guest while guest) closes it without a call. On a `switchTo` `Failure`
   the picker stays open with its error notice and an unchanged list. Picking Guest calls `switchToGuest()`, which
   returns `Unit` and cannot fail, so it always closes the picker. A `ReauthRequired` row emits `OpenSignIn`.
5. **Switch notice.** Every accepted switch that succeeds sets `notice` to `Switched(name)` or `SwitchedToGuest` for
   `NOTICE_DURATION` (3 s). A newer notice replaces the shown one and restarts the timer. A failed cycle `switchTo` sets
   `Failed` (Error tone) and leaves the identity and the entry unchanged; a switch to Guest cannot fail. The notice is a polite live region, so
   TalkBack and screen readers announce the new identity. It shows the display name only (the drawer shows the same
   name), never the e-mail.
6. **What reloads** follows from `activeAccount`, through the existing rules, with no new reload code:
   - Home: the personal feed or the public sections, the chips, and the Continue watching row (dropped
     synchronously, then reloaded);
   - Library: every section, including subscriptions (dropped and reloaded; account sections show the sign-in prompt
     for Guest);
   - playback recording: none can be running (the player hides the chrome);
   - remote control: a held command is dropped;
   - InnerTube: the next request carries the new account's token (`defaultAccountId`), and the feed-tile progress
     cache is per account (innertube §8 note 6).
   The entry, the picker and the notice update from the same flows.
7. **Back stack.** Not reset: detail screens hold only public data (§0). Top-level destinations keep their saved
   state, and their view models apply the identity rules when they are next shown.
8. **Sign-in from the picker** opens `SignInRoute` over the current screen. On success the new account is active
   (auth §3.1) and the sign-in screen pops back. A re-signed existing account keeps its position. If the user cycles
   while a sign-in is pending, the sign-in still makes its account active when it completes (the later action wins,
   auth §3.1).

## 4. Acceptance criteria

**View model (`:feature:auth` commonTest, fake `AuthRepository`, `RecordingLogSink` installed, virtual time)**

- AC-1 Loading: until `loadState` leaves `Loading`, `entry` is `Loading` and `picker.loading` is true, even though
  `accounts` is empty and `activeAccount` is null. `cycle()` makes no call and emits nothing.
- AC-2 Mapping: with accounts [A (SignedIn), B (SignedIn), C (ReauthRequired)] and A active:
  - `picker.rows` is A, B, C in that order, with only A `active` and only C `reauthRequired`, and `guestActive` is false;
  - `entry` is `SignedIn(A.displayName, A's allowed avatar)`.

  With `activeAccount = null`, `entry` is `Guest` and `guestActive` is true.
- AC-3 Cycle order with [A, B, C (ReauthRequired)], each step waiting past `CYCLE_GUARD`:
  - A active: `cycle()` calls `switchTo(B)`;
  - B active: `cycle()` calls `switchToGuest()`;
  - guest: `cycle()` calls `switchTo(A)`;
  - C is never switched to.

  With only [A]: the cycle is A → Guest → A. Each step makes exactly one call.
- AC-4 `cycle()` with no `SignedIn` account (no accounts; only C; `StorageUnavailable`) emits `OpenPicker` and calls
  no `switch*`.
- AC-5 Notice:
  - After a successful cycle to B, `notice` is `Switched(B.displayName)`; after a switch to Guest, it is
    `SwitchedToGuest`. It becomes null after `NOTICE_DURATION`.
  - A second switch 2 s later replaces the notice, and its 3 s start again.
  - A `Failure` from a cycle `switchTo` sets `Failed` and leaves `entry` and `activeAccount` unchanged
    (`switchToGuest()` returns `Unit`: no failure path).
  - A picker switch shows the same notice.
- AC-6 Single flight and guard:
  - While `switchTo(B)` is suspended, `cycle()`, `select(*)` and `selectGuest()` make no further call, and
    `picker.switching` is true.
  - After it completes, a `cycle()` 999 ms later is ignored, not queued.
  - A `cycle()` at 1 000 ms switches.
- AC-7 Picker: `select(B)` (A active) calls `switchTo(B)` exactly once and emits `ClosePicker` after success.
  `select(A)` makes no call and emits `ClosePicker`.
- AC-8 `selectGuest()` calls `switchToGuest()` once and emits `ClosePicker`. When already guest, it makes no call and
  emits `ClosePicker`.
- AC-9 `select(C)` (ReauthRequired) calls no `switch*` and emits `OpenSignIn`.
- AC-10 A picker `switchTo` `Failure` sets `picker.error = true`, emits no `ClosePicker`, and leaves `rows`/`entry` unchanged.
  `onPickerShown()` clears the error.
- AC-11 `addAccount()` emits `OpenSignIn` only when `canAddAccount`. `canAddAccount` is false with
  `AuthRepository.MAX_ACCOUNTS` (10) accounts or
  when `isSecureStorageAvailable()` is false, and the picker then shows the matching reason (as settings AC-14).
- AC-12 `manageAccounts()` emits `OpenAccountSettings`.
- AC-13 `loadState = StorageUnavailable`: `entry = Guest`, `rows` empty, `storageUnavailable` and `!canAddAccount`.
- AC-14 Privacy: over the whole test class at `Verbose`, no log line contains an account ID, name, e-mail or avatar
  URL. The `toString()` of `AccountEntryState`, `AccountPickerRow`, `AccountPickerState` and `SwitchNotice` contains
  none of them, and no state or notice ever holds a token.
- AC-15 Avatars:
  - An avatar URL that `YouTubeImagePolicy` rejects becomes `avatarUrl = null` in `entry` and in `rows`. Examples: a
    DeArrow host, `http://`, a look-alike host, an IP literal. `AccountAvatar` then shows the icon, and no image
    request is made.
  - Allowed hosts (`yt3.ggpht.com`, `lh3.googleusercontent.com`) pass through.

**Navigation entry (`:app:shared` desktopTest, Compose UI tests next to `TelvyAppLayoutUiTest`)**

- AC-16 (TV 960×540) `nav-account` is above `nav-item-Home` in the drawer.
  - Collapsed: it draws only the avatar (no name text), and its semantics contain the name.
  - Expanded (focus in the drawer): the name is drawn and the e-mail is not.
  - Guest: it shows the `AccountCircle` icon and "Guest".
- AC-17 (TV) Focus:
  - Up from Home focuses `nav-account`, and Up again keeps it there.
  - Left from the content still focuses the selected destination (navigation-restyle AC-18 unchanged).
  - Right from `nav-account` enters the content (navigation-restyle AC-19).
  - The drawer is expanded while `nav-account` is focused.
  - After a cycle switch, focus is still on `nav-account`.
- AC-18 (TV) Input, with a fake repository (and in `:core:ui`: `itemMenuKeyGuard` swallows only the held key, and a
  key held in one window's `ModalStack` never swallows a press in another window):
  - A short OK/DpadCenter press on `nav-account` calls `switchTo` for the next account once.
  - Holding OK past the long-press timeout opens the picker and calls no `switch*`. The held key's repeats cause no
    switch, and the KeyUp does not activate the picker's focused row.
  - The Menu key opens the picker.
  - With no signed-in account, a short press opens the picker.
- AC-19 (Desktop 800 dp and 1280 dp) The entry is the first item of the rail (avatar over label) and of the side
  menu (avatar + name). A bottom bar never draws the entry, even when given one (Desktop has no bottom bar).
  - A left click cycles.
  - A right-click, a mouse long press and Shift+F10 open the picker without a switch.
  - Hover shows the v2 hover overlay.
- AC-20 (Phone 360×640 and 840 dp) No `nav-account` exists in any layout. The bottom bar still has exactly the four
  destinations, and Settings › Accounts works as before.
- AC-21 The entry never draws `nav-indicator-*`, is not `selected` in semantics, has `Role.Button` and a long-click
  semantics action. The existing `TopLevelNavigation` tests (navigation-restyle AC-1…AC-23) pass with the entry
  present, and with `account = null` the layout is exactly as before.
- AC-22 Switch notice UI:
  - After a cycle switch, "Switched to ‹name›" is shown as a live-region `TelvyNotice`, without the e-mail.
  - It is gone after 3 s.
  - It is not focusable and does not register in the `ModalStack`: focus stays on `nav-account`, and the next OK
    press still reaches the entry.
  - On TV it does not overlap the drawer, even while the drawer is expanded (focus on the entry).

**Picker (`:app:shared` / `:feature:auth` desktopTest)**

- AC-23 The picker opens as a `TelvySheet` side panel.
  - Initial focus is on the active row (the Guest row when guest), and Guest is listed after the accounts.
  - Each account row shows its e-mail.
  - D-pad Up/Down moves through rows and actions.
  - Back/`Esc` closes the picker with no `switch*` call, and focus returns to `nav-account`.
  - On Android 16+, a platform Back through `OnBackPressedDispatcher` closes it (Robolectric, as
    `ModalBackDispatcherTest`).
- AC-24 Modal safety:
  - While another `TelvyDialog`/`TelvySheet` is open (for example the Settings sign-out confirmation), a click,
    OK/Enter, a long press or the Menu key on `nav-account` neither switches nor opens the picker.
  - With an `alwaysOnTop` dialog (the remote pairing prompt) shown above the open picker, Enter, a click or a tap on
    a picker row causes no `switch*` call and no event.
  - After that dialog closes, the picker gets focus back on its default row.
- AC-25 Switch end-to-end (fakes: `AuthRepository`, a recording `YouTubeSource`/`AuthenticatedYouTube`):
  - Home shows account A's feed. One press on `nav-account` switches to B. Then no item loaded as A remains in Home's
    state, and the next Home request is made as B.
  - Library state has no section loaded as A.
  - The existing identity tests (home-personalized, continue-watching, library AC-18) remain the detailed contract.
- AC-26 "Add account" navigates to `SignInRoute` and closes the picker. A successful fake sign-in pops back, the entry
  shows the new account, and the notice is not shown (sign-in is not a switcher switch). "Sign in again" on a
  `ReauthRequired` row does the same.
- AC-27 "Manage accounts" shows Settings with the Accounts section selected (TV, Desktop). Opening Settings from
  its navigation item without a request keeps the previously selected section (settings-feature behaviour
  unchanged).
- AC-28 Settings › Accounts is unchanged on every device: settings-feature AC-10…AC-15 pass.

**Startup, strings, icons**

- AC-29 Startup: composing the app does not resolve `AuthRepository` on the main thread. The `auth` supplier is
  invoked on `dispatchers.io`, which a test dispatcher asserts. The entry shows `Loading` until `loadState` is
  `Loaded`/`StorageUnavailable`, and the first frame does not wait for it.
- AC-30 Every string of §3.5 exists in `values` and `values-ru` with matching format arguments (`StringsTest`).
- AC-31 `TelvyIcon.AccountCircle` and `PersonAdd` build an `ImageVector` with non-empty path data (the existing
  parameterised icon test).

**Manual check (implementation PR, emulator and the real TV)**

- With two real accounts:
  - OK on the drawer entry switches A → B → Guest → A, and each step shows the notice.
  - Home (personal shelves, Continue watching) and Library (history, subscriptions) reload for each identity.
  - Guest shows only the public Home.
- A fast double press switches only once.
- Holding OK opens the picker. Add a third account from it with the device code flow.
- Back closes the picker, and focus returns to the entry.

## 5. §3 security checklist (telvy-plan.md §3)

| § | Applies | How |
|---|---|---|
| 3.1 Network | Yes (indirect) | No new network code. Switching makes no request. Avatars load only through the `:core:ui` Coil loader with `YouTubeImagePolicy` (HTTPS, `*.ytimg.com`, `*.ggpht.com`, `yt[0-9]/lh[0-9].googleusercontent.com`). URLs it rejects are dropped before reaching the loader (AC-15). DeArrow hosts, which `bestFor` accepts for thumbnails, are rejected for avatars. |
| 3.2 Tokens | Yes (negative) | The feature sees only `Account` (ID, name, e-mail, avatar) and `AccountStatus`. No token, `Secret` or `SecureStorage` access in the switcher, the notice or `:app:shared` (auth AC-41 dependency rule stays; AC-14). |
| 3.3 Auth-header isolation | No change | The active account only changes `defaultAccountId`. The `GoogleAuth` allow-list is untouched. |
| 3.4 Backups | No | Nothing new is persisted. `pickerOpen` and the notice are UI state only. |
| 3.5 Android components | Yes (negative) | No new component, intent or deep link. Accounts cannot be switched from an intent, a deep link, a voice query or a remote-control command (remote-control §2, AC-23 unchanged). |
| 3.6 Updates | No | — |
| 3.7 Remote JS | No | — |
| 3.8 Logs | Yes | No account ID, name, e-mail or avatar URL in logs or `toString()` (AC-14). Switch failures are logged by error type only. |
| 3.9 Privacy | Yes | **One-press switching** (§7 decision 2) makes an accidental identity change cheaper, so: (a) one switch in flight and a 1 s guard after each switch, with extra presses ignored, not queued (AC-6); (b) a held OK opens the picker and never cycles (AC-18); (c) directional entry into the navigation lands on the selected destination, never on the entry, and the expanded drawer shows the current name before a press (AC-17); (d) every switch is announced by a visible, screen-reader-announced notice (AC-5, AC-22); (e) a switch never signs out, deletes or syncs anything, so a wrong switch is undone with more presses. Identity data stays separate through the existing rules (§3.6 rule 6, AC-25). **No switch while a security-sensitive dialog is shown:** the entry ignores click, long press and Menu while any modal is open, and picker rows are inert unless the picker is the top layer, so the remote pairing prompt (`alwaysOnTop`) or a destructive confirmation always wins (AC-24). Remote-control held commands are dropped on a switch (remote-control §3.6). E-mails appear only in the picker, never in the drawer or the notice (§7 decision 3). Search history stays app-wide (§2). |
| 3.10 Supply chain | No | No new dependency. The two icons are Material Symbols path data (already attributed). |
| 3.11 R8 | No | — |
| 3.12 DIAL/cast | Yes (negative) | Pairings are device-wide: `:data:remote` does not depend on auth (remote-control AC-23), so a switch never changes pairings. A switch is impossible while the pairing prompt is up (AC-24). |

## 6. Dependencies

- `:feature:auth`: unchanged module dependencies (`:data:auth-api`, `:core:*`).
- `:data:auth-api`: `AuthRepository.MAX_ACCOUNTS` (moved from `:data:auth`'s `AuthSession`, which now uses it) and
  the `switchToGuest()` KDoc; no behaviour change.
- `:app:shared`: already depends on `:feature:auth`, `:feature:settings`, `:data:auth-api`, `:core:ui` (`itemMenu`).
- `:feature:settings`: the additive `requestedSection` parameter only.
- `:core:ui`: two icons, the additive `TelvyRadioRow` `leading`/`trailing` slots, `itemMenuKeyGuard()`, the
  per-window held key and `LocalModalLayer` (§3.4).
- Specs amended by the spec PR (#81):
  - `navigation-restyle` (§2, §3.2 note);
  - `settings-feature` (§1 table, §3.5 signature);
  - `auth` (§2);
  - `library` (§2);
  - `home-personalized` (header note);
  - `telvy-plan.md` §7 (task row).
- Specs amended by the implementation PR: `auth` §3.1 (`AuthRepository.MAX_ACCOUNTS`, `switchToGuest()` cannot
  fail) and `settings-feature` §3.5 (`SettingsScreen` parameter order).
- Parallel work: `TopLevelNavigation` gains parameters with defaults, so other branches touching the chrome rebase
  without call-site conflicts.

## 7. Resolved decisions (user, 2026-12-01)

1. **Phone placement: Settings only.**
   - The phone gets no account entry: none in the bottom bar, the rail or on Home. Accounts are switched only in
     Settings › Accounts.
   - The entry exists on TV (drawer) and Desktop (rail, side menu). A narrow Desktop window with the bottom bar has
     none.
2. **Click cycles, as in SmartTube.**
   - A short press switches straight to the next account in the list; Guest comes after the accounts and wraps.
   - A long press, the Menu key or a right-click (Shift+F10, mouse long press) opens the picker.
   - With no signed-in account, a click opens the picker (with Add account).
   - Mitigations: one switch in flight, a 1 s guard after each switch, a held OK opening the picker instead of
     repeating, and a 3 s notice naming the now-active identity (§3.6 rules 2–5, §5 row 3.9).
3. **E-mails** are shown in the picker. The drawer and the notice show the name only.
4. **Settings › Accounts stays** for sign-out (with confirmation) and "Sign in again". The picker has no sign-out and
   links there with "Manage accounts".
5. **Select account on boot / PIN per account:** out of scope, follow-up tasks.
6. **Per-identity search history:** out of scope, a follow-up task. Today search history is app-wide and therefore
   shared between users.
7. **TV position:** at the top of the drawer, above Home.
8. **Guest row:** after the accounts in the picker, and last in the cycle.
