# Spec: voice-search

Task `voice-search` (P2) from [`telvy-plan.md`](../../telvy-plan.md) §7: "Android SpeechRecognizer, integration with
Android TV search through a protected provider". Plan §4 P2: "voice search: Android `SpeechRecognizer`/RECORD_AUDIO
on demand; integration with Android TV search (Assistant) through a protected provider". Depends on
`features-public` ([spec](features-public.md)), and builds on `app-shells` ([spec](app-shells.md): manifest rules
§3.5, AC-22 intent sanitisation) and `settings-feature` ([spec](settings-feature.md): Search section, settings
registry).
Status: **accepted**. The user accepted all proposals; decisions are in §7. The implementation PRs must reference the
`AC-n` IDs below in test names or KDoc and in their descriptions.

## 1. Goal

Let people search by voice, and let Android TV system search find Telvy videos, without widening the attack surface
the way SmartTube did.

| Part | Behaviour |
|---|---|
| Voice input in Search (Android) | A mic button next to the search field. Pressing it requests `RECORD_AUDIO` **only then** (with a rationale after a denial, and a "blocked" state with a link to system settings after a permanent denial), runs the platform `SpeechRecognizer`, shows partial text live in the field and submits the final text as a normal search. |
| TV remote mic / search key | `KEYCODE_SEARCH` and `KEYCODE_VOICE_ASSIST`, when the system delivers them to Telvy, and `Activity.onSearchRequested()` open Search and start voice input. |
| Android TV global search | A `GlobalSearchProvider` protected by the system-only `android.permission.GLOBAL_SEARCH` returns **public** video results (title, channel, thumbnail, duration) for the system search UI. It never uses an account. |
| External search entry | A display-less, exported `ExternalSearchActivity` (the searchable activity) accepts exactly two inputs: a search query (`ACTION_SEARCH` + `SearchManager.QUERY`) and a validated video reference from a global-search result. It hands a sanitised request to the app in memory and starts `MainActivity` with a clean launcher intent, so `MainActivity` keeps dropping every intent (app-shells AC-22). |
| Settings | A "Show Telvy results in Android TV search" toggle in Settings › Search (Android only). |
| Desktop | No voice input in this task (the mic button is not shown); see §7 decision 6. |

Everything user-visible is localized (en + ru), through `:core:resources` for Compose UI and Android `res/values*`
for the system-search label and hint.

### SmartTube issues this design avoids

SmartTube's exported search provider had no permission, so **any installed app** could query it. It ran searches
with the signed-in account, so results revealed account-personalised data, and an `account_name` extra switched the
active account. Here:

- the provider requires `GLOBAL_SEARCH` (protection level `signature|privileged`: only the platform and
  privileged system search apps hold it), and a build check enforces the exact declaration (AC-24, AC-25);
- the provider and the external entry use only the public `YouTubeSource` (no `AuthenticatedYouTube`, no
  `AuthRepository`, no tokens); a test proves that no account component is created (AC-21);
- no extra other than `SearchManager.QUERY` is read, there is no account parameter of any kind, and no external
  input can change state other than showing a search or a details screen (AC-15…AC-19).

## 2. Out of scope

- Desktop speech recognition (macOS `SFSpeechRecognizer`, Windows `Windows.Media.SpeechRecognition`/SAPI, Linux
  engines). All need native bridges; see §7 decision 6.
- Bundling a speech engine or any speech SDK (Google Cloud Speech, ML Kit, Vosk, Whisper). Recognition uses only the
  device's system `RecognitionService` through the platform `android.speech` API.
- General deep links (`ACTION_VIEW` filters for `youtube.com`/`youtu.be` URLs, `BROWSABLE`). Still deferred
  (app-shells §7 decision 4); the only `ACTION_VIEW` input accepted is the internal `telvy://video/<id>` form produced
  by our own provider rows, and it opens details, not playback (§7 decision 3).
- Google Assistant "Media Actions"/catalog integration, Watch Next and home-screen channels (separate P2 item in plan
  §4), Fire TV Alexa/VSK integration. Fire TV does not query `SearchManager` providers.
- Voice commands other than search (playback control by voice).
- Voice input outside Search (e.g. a mic in the player overlay).
- Account-specific results anywhere in the external surface (§1).
- Re-mapping the remote's Assistant button. When the system intercepts it (most Google TV devices), Telvy does not
  receive it and does not try to.

## 3. Public interfaces

Signatures are normative for names and semantics. Minor shape changes (extra default parameters, helpers) are
allowed if this spec is updated in the same PR. Modules keep `explicitApi()`. The dependency rule (plan §2) holds:
`:feature:search` sees only interfaces; Android implementations live in `:app:shared` (`androidMain`) and
`:app:android`.

### 3.1 Voice input contract (`:feature:search`, `commonMain`, package `tv.telvy.feature.search.voice`)

```kotlin
/** Platform speech input. Android: AndroidVoiceInput (:app:shared androidMain). Desktop and tests: NoVoiceInput. */
public interface VoiceInput {
    /** False when no system RecognitionService exists (common on foss-only devices and Desktop). The mic button
     *  is shown only while this is true. Re-evaluated on every Search entry (a service may be installed later). */
    public fun isAvailable(): Boolean

    /** Current RECORD_AUDIO state without prompting. */
    public fun micPermission(): MicPermission

    /** Shows the system permission prompt (main thread, needs the attached activity). Never called unless the user
     *  pressed the mic button or confirmed the rationale. */
    public suspend fun requestMicPermission(): MicPermissionResult

    /** Opens the app's system settings page. Returns false if no activity can handle it (some TV builds). */
    public fun openAppSettings(): Boolean

    /** Cold flow: collecting starts one recognition session; cancelling the collector stops and destroys the
     *  recognizer. Emits partial text, then exactly one terminal event (Final or Failed), then completes.
     *  [languageTag] is a BCP-47 tag ("en", "ru") or null for the system default. */
    public fun listen(languageTag: String?): Flow<VoiceEvent>
}

public enum class MicPermission { Granted, NotGranted, NotGrantedShowRationale }
public enum class MicPermissionResult { Granted, Denied, Blocked }  // Blocked = denied and the system will not ask again

public sealed interface VoiceEvent {
    public data object Ready : VoiceEvent                           // recognizer is listening
    public data class Level(val level: Float) : VoiceEvent          // 0f..1f, normalised RMS; UI only
    public data class Partial(val text: String) : VoiceEvent
    public data class Final(val text: String) : VoiceEvent          // best hypothesis only
    public data class Failed(val error: VoiceError) : VoiceEvent
}

public enum class VoiceError { NoMatch, Timeout, Network, Busy, Audio, PermissionDenied, Unavailable, Other }

public object NoVoiceInput : VoiceInput  // isAvailable() = false; listen() emits Failed(Unavailable)
```

`toString()` of `Partial`/`Final` omits the text (`Partial(length=5)`), like `SearchUiState` (features-public §3.5).

### 3.2 Search changes (`:feature:search`, additive)

```kotlin
public sealed interface VoiceUiState {
    public data object Hidden : VoiceUiState            // no VoiceInput available: no mic button
    public data object Idle : VoiceUiState              // mic button shown
    public data object Rationale : VoiceUiState         // in-app explanation before re-asking (after a denial)
    public data object PermissionBlocked : VoiceUiState // "Microphone access is off" + Open settings
    public data class Listening(val partial: String, val level: Float) : VoiceUiState
    public data class Failed(val error: VoiceError) : VoiceUiState
}

public data class SearchUiState(
    /* existing fields */
    val voice: VoiceUiState = VoiceUiState.Hidden,  // toString(): Listening shows partial.length only
    val voicePermissionDenied: Boolean = false,     // PR-V1: shows search_voice_permission_denied below the field
)

public class SearchViewModel(
    source: YouTubeSource, history: SearchHistoryRepository, settings: Settings,
    voice: VoiceInput = NoVoiceInput, requests: SearchRequests = SearchRequests(),
) : ViewModel() {
    public fun startVoice()              // mic button / remote key
    public fun confirmVoiceRationale()   // "Continue" on the rationale
    public fun cancelVoice()             // Cancel / Back / leaving Search / ViewModel cleared
    public fun openMicSettings()         // from PermissionBlocked
    public companion object { public val VoiceSessionLimit: Duration }  // 15 s, then cancel with Timeout
}

/** App-scoped, in-memory hand-off of search requests from outside the Search screen (remote key, external entry).
 *  Single slot: a newer request replaces an unconsumed one. Nothing is persisted. */
public class SearchRequests {
    public val pending: StateFlow<SearchRequest?>
    public fun post(request: SearchRequest)
    public fun consume(request: SearchRequest)      // compare-and-clear
}

public sealed interface SearchRequest {
    public data object StartVoice : SearchRequest
    /** From ExternalSearchActivity. Already normalised. Submitted without writing history (§7 decision 4). */
    public data class ExternalQuery(val query: String) : SearchRequest
}
```

Voice flow (normative), driven by `startVoice()`:

| `micPermission()` | Action |
|---|---|
| `Granted` | start `listen()` |
| `NotGranted` | `requestMicPermission()` directly (the user just pressed the mic, so the context is clear) |
| `NotGrantedShowRationale` | `voice = Rationale`; `confirmVoiceRationale()` → `requestMicPermission()`; Cancel → `Idle` |

`requestMicPermission()` result: `Granted` → `listen()`; `Denied` → `Idle` with a short message
(`search_voice_permission_denied`, carried by `SearchUiState.voicePermissionDenied` until the next `startVoice()`); `Blocked` → `PermissionBlocked`. No "asked before" flag is stored: a blocked
permission returns `Blocked` immediately on the next request, without UI.

While listening: `Partial` replaces the field text (`onQueryChange` semantics, but no suggestion requests while
listening); `Final` sets the text and calls `submit()` (normalisation, history and filters as for typed queries);
`Failed` → `Failed(error)` with a Retry action (`NoMatch`, `Timeout`, `Network`, `Busy`, `Audio`, `Other`), or
`PermissionBlocked` for `PermissionDenied` (revoked while running), or `Hidden` for `Unavailable`. A blank `Final`
counts as `NoMatch`. Cancelling restores the text that was in the field before listening started.

`openMicSettings()`: if `openAppSettings()` returns false (no settings activity), the `PermissionBlocked` panel is
dismissed (`Idle`), so a non-working Open settings button does not stay on screen (§7 decision 2).

*PR-V1 shape notes (spec updated with the implementation):* `SearchUiState.voicePermissionDenied` is added because
`Idle` is a data object and the denied message needs a state; `voice`/`requests` have defaults so existing callers
and tests keep compiling (Koin always passes both). `SearchScreen` consumes requests through internal ViewModel
helpers (`handleRequests()`, collected while the screen is composed; `refreshVoiceAvailability()` on every entry).

`languageTag`: `AppSettings.UiLanguage` if non-empty (`"en"`/`"ru"`), else null (system default).

UI (normative):
- The mic button (`TelvyIcon.Mic`, new icon; `contentDescription = search_voice_button`) sits at the end of the
  field row on every Android layout; it is a normal focusable `TelvyButton`, reachable with Right from the field on
  TV. It is absent on Desktop and whenever `voice == Hidden`.
- `Listening` shows an inline panel below the field (`search_voice_listening`, a level indicator, a Cancel button
  with focus). `Rationale`, `PermissionBlocked` and `Failed` use the same inline panel with `TelvyMessage` text and
  buttons; no modal dialogs. Back while the panel is shown cancels/dismisses it first (consumed), then behaves as
  before. This holds for a Back delivered only through `OnBackPressedDispatcher` (Android 16+, targetSdk ≥ 36) too:
  the panel registers `cancelVoice()` as a screen Back step (screens-restyle §3.1 "Screen Back steps").
- `SearchScreen` collects `SearchRequests.pending`: `StartVoice` → `startVoice()`; `ExternalQuery(q)` → sets the field
  to `q` and submits without history.

### 3.3 Android voice implementation (`:app:shared` `androidMain`, package `tv.telvy.app.voice`)

```kotlin
/** SpeechRecognizer on the main thread, created per session and destroyed when the flow completes or is cancelled.
 *  Uses the activity attached by MainActivity (PlayerActivityHolder pattern) for the permission launcher. */
public class AndroidVoiceInput(private val context: Context, private val host: VoiceActivityHolder) : VoiceInput
public class VoiceActivityHolder {
    public fun attach(activity: ComponentActivity); public fun detach(activity: ComponentActivity)
    public fun onStop(activity: ComponentActivity)   // stops every running session
}
```

*PR-V1 deviation:* both classes are `public` instead of `internal`, like `PlayerActivityHolder`: `MainActivity` (which
attaches the holder and forwards `onStop`) and the AC-13/AC-14 Robolectric tests live in `:app:android`, a different
module, where `internal` declarations are invisible. Neither adds behaviour beyond §3.3.

- `isAvailable()` = `SpeechRecognizer.isRecognitionAvailable(context)`; package visibility for API 30+ comes from a
  `<queries><intent><action android:name="android.speech.RecognitionService" /></intent></queries>` entry.
- Recognizer intent: `ACTION_RECOGNIZE_SPEECH`, `LANGUAGE_MODEL_WEB_SEARCH`, `EXTRA_PARTIAL_RESULTS=true`,
  `EXTRA_MAX_RESULTS=1`, `EXTRA_CALLING_PACKAGE=packageName`, `EXTRA_LANGUAGE` only when `languageTag != null`. No other
  extras. `onBufferReceived` is ignored: Telvy never reads, stores or sends audio itself.
- Error mapping: `ERROR_NO_MATCH`→`NoMatch`, `ERROR_SPEECH_TIMEOUT`→`Timeout`, `ERROR_NETWORK`/`ERROR_NETWORK_TIMEOUT`/
  `ERROR_SERVER`/`ERROR_SERVER_DISCONNECTED`→`Network`, `ERROR_RECOGNIZER_BUSY`/`ERROR_TOO_MANY_REQUESTS`→`Busy`,
  `ERROR_AUDIO`→`Audio`, `ERROR_INSUFFICIENT_PERMISSIONS`→`PermissionDenied`, `ERROR_LANGUAGE_NOT_SUPPORTED`/
  `ERROR_LANGUAGE_UNAVAILABLE`→`Other`, `ERROR_CLIENT` after our own cancel → nothing (the flow is already
  cancelled), anything else → `Other`. Codes added after API 28 are referenced through constants guarded by
  `SDK_INT` (lint `NewApi` stays an error).
- `MainActivity.onStop` cancels any running session (no listening in the background or in PiP).
- The permission request uses `ActivityResultContracts.RequestPermission` registered in `MainActivity` before
  `STARTED` and exposed through `VoiceActivityHolder`; `Blocked` = denied and
  `!shouldShowRequestPermissionRationale(RECORD_AUDIO)`.
- `openAppSettings()` = `ACTION_APPLICATION_DETAILS_SETTINGS` with `package:<applicationId>`, only if it resolves.

### 3.4 Remote search key (`:app:shared` + `:app:android`)

- `TelvyApp`'s root key handler (next to `EscapeToBack`) handles `Key.Search` and `Key.VoiceAssist`
  (`KEYCODE_SEARCH`, `KEYCODE_VOICE_ASSIST`) on key up when no child consumed them: it posts
  `SearchRequest.StartVoice`; `TelvyApp` observes `SearchRequests.pending` and calls `navigateToTopLevel(Search)` for a
  pending `StartVoice` unless Search is already shown (one navigation path for the key and `MainActivity`). From the player route the player is left the same
  way as with the Search menu item (playback stops as on any navigation away from `PlayerRoute`).
- `MainActivity.onSearchRequested()` and `onSearchRequested(SearchEvent)` post `StartVoice` (TelvyApp navigates) and
  return `true`, so the legacy system search dialog never appears. For this, `:app:android` depends on
  `:feature:search` (`SearchRequests`).
- On Desktop these keys do not exist on normal keyboards; nothing is mapped (the handler is not installed for
  `DeviceType.Desktop`).

### 3.5 Android TV global search

Manifest additions (`:app:android` `src/main/AndroidManifest.xml`):

```xml
<uses-permission android:name="android.permission.RECORD_AUDIO" />
<uses-feature android:name="android.hardware.microphone" android:required="false" />
<queries>
    <!-- existing SAF entries -->
    <intent><action android:name="android.speech.RecognitionService" /></intent>
</queries>

<application …>
    <!-- Searchable activity: display-less trampoline. Validates, hands off in memory, finishes. -->
    <activity
        android:name=".ExternalSearchActivity"
        android:exported="true"
        android:excludeFromRecents="true"
        android:noHistory="true"
        android:taskAffinity=""
        android:theme="@android:style/Theme.NoDisplay">
        <intent-filter>
            <action android:name="android.intent.action.SEARCH" />
            <category android:name="android.intent.category.DEFAULT" />
        </intent-filter>
        <meta-data android:name="android.app.searchable" android:resource="@xml/searchable" />
    </activity>

    <provider
        android:name=".GlobalSearchProvider"
        android:authorities="${applicationId}.globalsearch"
        android:exported="true"
        android:permission="android.permission.GLOBAL_SEARCH"
        android:grantUriPermissions="false"
        android:multiprocess="false" />
</application>
```

`res/xml/searchable.xml`:

```xml
<searchable xmlns:android="http://schemas.android.com/apk/res/android"
    android:label="@string/app_name"
    android:hint="@string/global_search_hint"
    android:searchSuggestAuthority="@string/global_search_authority"
    android:searchSuggestIntentAction="android.intent.action.VIEW"
    android:searchSuggestSelection=" ?"
    android:includeInGlobalSearch="true"
    android:queryAfterZeroResults="true" />
```

`global_search_authority` is a Gradle `resValue` equal to `"${applicationId}.globalsearch"`, so `full` and `foss`
can be installed together without an authority clash. `global_search_hint` is in `res/values` and
`res/values-ru` (new directory).

```kotlin
// :app:android, package tv.telvy
/** Exported only to holders of GLOBAL_SEARCH. Read-only; public data only. */
public class GlobalSearchProvider : ContentProvider() {
    override fun onCreate(): Boolean                    // true; resolves nothing (Koin may not be started yet)
    override fun query(uri: Uri, projection: Array<String>?, selection: String?, selectionArgs: Array<String>?,
                       sortOrder: String?, cancellationSignal: CancellationSignal?): Cursor?
    override fun getType(uri: Uri): String?             // SearchManager.SUGGEST_MIME_TYPE for the suggest path, else null
    // insert/update/delete/bulkInsert/call/openFile → throw UnsupportedOperationException
}

/** Display-less trampoline. finish() is always called in onCreate (Theme.NoDisplay contract). */
public class ExternalSearchActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?)  // parse → post → start MainActivity (clean intent) → finish()
    override fun onNewIntent(intent: Intent)            // same as onCreate (noHistory makes this rare)
}
```

Pure, unit-tested logic (`:feature:search`, `commonMain`, package `tv.telvy.feature.search.external`):

```kotlin
/** Platform-neutral view of an incoming intent, built by ExternalSearchActivity from only these fields. */
public data class ExternalSearchInput(val action: String?, val query: String?, val dataUri: String?)

public sealed interface ExternalRequest {
    public data class Search(val query: String) : ExternalRequest     // normalised, 1..200 chars
    public data class OpenVideo(val videoId: VideoId) : ExternalRequest
}

public object ExternalSearchParser {
    public const val VIDEO_URI_PREFIX: String = "telvy://video/"
    /** null = ignore the intent (MainActivity is still brought to front on its start destination / current state). */
    public fun parse(input: ExternalSearchInput): ExternalRequest?
}

/** Rows for the system search UI (public data only). */
public object GlobalSearchRows {
    public const val MAX_ROWS: Int = 10
    public val Timeout: Duration                  // 5 s per query
    public data class Row(
        val id: Long, val title: String, val channel: String?, val thumbnailUrl: String?,
        val durationMs: Long?, val isLive: Boolean, val intentData: String,   // "telvy://video/<id>"
    )
    public fun from(items: List<ContentItem>): List<Row>   // videos only, first MAX_ROWS, thumbnail only if YouTubeImagePolicy allows it
}
```

Rules (normative):

- **Provider `query`**: accepts only `content://<authority>/search_suggest_query` and
  `content://<authority>/search_suggest_query/<q>` (`SearchManager.SUGGEST_URI_PATH_QUERY`). Any other URI → empty
  cursor with the fixed columns. The query is `selectionArgs[0]` if present, else the last path segment; it is
  normalised with the Search rules (trim, collapse, ≤ 200 chars); blank → empty cursor. `projection`, `selection`
  text and `sortOrder` are ignored (the column set is fixed). The `limit` query parameter, if a positive integer, caps
  rows below `MAX_ROWS`.
- If `AppSettings.TvGlobalSearchEnabled` is false, Koin is not started yet, or the timeout/`cancellationSignal`
  fires: empty cursor, and no network request is made in the first two cases.
- Data: `YouTubeSource.search(query, SearchFilter.Videos)` first page, the same public source as Search. The provider
  resolves exactly `YouTubeSource` and `Settings` from Koin. It writes nothing: no search history, no settings, no
  database, no watch history.
- Columns: `_ID`, `SUGGEST_COLUMN_TEXT_1` (title), `SUGGEST_COLUMN_TEXT_2` (channel name), `SUGGEST_COLUMN_RESULT_CARD_IMAGE`
  (HTTPS thumbnail, only if `:core:ui` `YouTubeImagePolicy` allows it), `SUGGEST_COLUMN_DURATION`,
  `SUGGEST_COLUMN_IS_LIVE`, `SUGGEST_COLUMN_INTENT_DATA` (`telvy://video/<id>`). No account, cookie, token, signed URL
  or stream URL is ever returned.
- **Parser**: input is read with `intent.action`, `getStringExtra(SearchManager.QUERY)` and `intent.dataString`
  only, inside `try/catch` (`BadParcelableException`/`RuntimeException` from a hostile `Bundle` → ignore the intent).
  `action == ACTION_SEARCH` with a non-blank normalised `query` → `Search`. `action == ACTION_VIEW` with `dataUri`
  exactly `telvy://video/<id>` (lower-case scheme and host, one path segment, no query, fragment, user info or port,
  `VideoId.parseOrNull` succeeds) → `OpenVideo`. Everything else → null. Other extras (including `account_name`,
  `SearchManager.APP_DATA`, `user_query`, `intent_extra_data_key`), flags, clip data, categories and the referrer are
  never read.
- **Hand-off**: `Search(q)` → `SearchRequests.post(ExternalQuery(q))`; `OpenVideo(id)` → `ExternalNavigation.post(id)`
  (same single-slot in-memory pattern, in `:app:shared`), which `TelvyApp` turns into `navigate(VideoRoute(id))` on
  **every** device type, i.e. details, never the player and never autoplay (§7 decision 3). Then
  `startActivity(Intent(this, MainActivity::class.java).setAction(ACTION_MAIN).addCategory(CATEGORY_LAUNCHER)
  .addFlags(FLAG_ACTIVITY_NEW_TASK or FLAG_ACTIVITY_REORDER_TO_FRONT))` with no data and no extras, and `finish()`.
- `MainActivity` is unchanged with respect to intents: it still replaces every incoming intent with a clean launcher
  intent (app-shells AC-22 keeps passing).

### 3.6 Settings (`:core:settings`, `:feature:settings`, additive)

| Key | Type, default | Used by |
|---|---|---|
| `TvGlobalSearchEnabled` (`"tv_global_search_enabled"`) | Boolean, `true` | `GlobalSearchProvider`: empty results and no network when false |

- `SettingsRegistry`: exportable, validator = any Boolean.
- Settings › Search gains a toggle (`settings_search_tv_global`, description `settings_search_tv_global_desc`:
  "Android TV search can show Telvy videos. What you type there is sent to YouTube.") on Android only (hidden for
  `Distribution.Desktop`). `SearchUiState` (settings) gains `tvGlobalSearchEnabled: Boolean?` (null = hidden).

### 3.7 Build checks (`build-logic` `ManifestSecurityRules`, rule changes)

| Rule | Change |
|---|---|
| `exported` | Exactly one additional exported component is allowed: activity `tv.telvy.ExternalSearchActivity`, only if its intent filters contain only the action `android.intent.action.SEARCH` and the category `android.intent.category.DEFAULT`, with no `<data>` and no `BROWSABLE`; it has `android:theme="@android:style/Theme.NoDisplay"`. Any other shape of that activity, or any other exported component, is a violation. |
| `provider` | Exactly one exported provider is allowed: `tv.telvy.GlobalSearchProvider`, only if `android:permission` is exactly `android.permission.GLOBAL_SEARCH`, `readPermission`/`writePermission` are absent (they would override it), `grantUriPermissions` is absent or exactly `"false"`, it has no `<grant-uri-permission>` or `<path-permission>` children, and `android:authorities` is exactly `<applicationId>.globalsearch`. Everything else stays as before. |
| `permissions` | `android.permission.RECORD_AUDIO` is added to `AllowedPermissions` (every flavor) with the justification "voice search, requested on demand". |
| `features` | `android.hardware.microphone` must be present with `required="false"` (otherwise RECORD_AUDIO implies a required microphone and filters out TVs whose mic is in the remote). |

`ExternalSearchActivity` must not appear in the `launcher` rule's set; the rule still requires exactly one
`MAIN`+`LAUNCHER`+`LEANBACK_LAUNCHER` activity, `tv.telvy.MainActivity`.

### 3.8 Koin wiring (`:app:shared`)

- Android: `single { VoiceActivityHolder() }`, `single<VoiceInput> { AndroidVoiceInput(androidContext(), get()) }`.
  Desktop: `single<VoiceInput> { NoVoiceInput }`.
- Both: `single { SearchRequests() }`, `single { ExternalNavigation() }`; `SearchViewModel` gets `voice` and
  `requests`.
- Creating `AndroidVoiceInput` creates no `SpeechRecognizer`; Koin start and composing the app still touch no
  microphone, keyring, database or network (app-shells AC-11).

### 3.9 Strings (en / ru, `:core:resources`)

| Key | en | ru |
|---|---|---|
| `search_voice_button` | Voice search | Голосовой поиск |
| `search_voice_listening` | Listening… | Говорите… |
| `search_voice_rationale` | Telvy needs the microphone to hear your search. Audio goes to your device's speech service and is used only for this search. | Telvy нужен микрофон, чтобы услышать запрос. Звук передаётся системному сервису распознавания речи и используется только для этого поиска. |
| `search_voice_continue` | Continue | Продолжить |
| `search_voice_permission_denied` | Voice search needs microphone access | Для голосового поиска нужен доступ к микрофону |
| `search_voice_permission_blocked` | Microphone access is off for Telvy. You can turn it on in system settings. | Доступ к микрофону для Telvy выключен. Его можно включить в системных настройках. |
| `search_voice_open_settings` | Open settings | Открыть настройки |
| `search_voice_no_match` | Didn't catch that. Try again. | Не удалось распознать. Попробуйте ещё раз. |
| `search_voice_error_network` | Speech service is unreachable. Check the connection. | Сервис распознавания недоступен. Проверьте подключение. |
| `search_voice_error_busy` | Speech service is busy. Try again. | Сервис распознавания занят. Попробуйте ещё раз. |
| `search_voice_error_audio` | Couldn't use the microphone | Не удалось использовать микрофон |
| `search_voice_error_other` | Voice search failed | Ошибка голосового поиска |
| `settings_search_tv_global` | Show Telvy results in Android TV search | Показывать результаты Telvy в поиске Android TV |
| `settings_search_tv_global_desc` | Android TV search can show Telvy videos. What you type there is sent to YouTube. | Поиск Android TV сможет показывать видео из Telvy. Введённый там текст отправляется в YouTube. |

`action_cancel` and `action_retry` are reused. Android `res/values{,-ru}/strings.xml`: `global_search_hint` = "Search
videos" / "Поиск видео" (the system search UI cannot read Compose resources).

## 4. Acceptance criteria

### 4.0 Implementation PRs

| PR | Title | Scope | ACs |
|---|---|---|---|
| **PR-V1** | `voice-search: mic in Search and remote search key` | §3.1–3.4, `VoiceInput`, `AndroidVoiceInput`, `RECORD_AUDIO`/`microphone`/`queries` manifest + rule changes, strings | AC-1…AC-14, AC-26…AC-29 |
| **PR-V2** | `voice-search: Android TV global search` | §3.5–3.7, provider, trampoline, parser, setting, `exported`/`provider` rule changes | AC-15…AC-25, AC-26…AC-29 |

Tests: pure logic in `commonTest`; Compose UI in `desktopTest` with a fake `VoiceInput` (designsystem decision 6);
Android classes (`AndroidVoiceInput` mapping, `GlobalSearchProvider`, `ExternalSearchActivity`) in Robolectric host
tests (`testFullDebugUnitTest`/`testFossDebugUnitTest`, offline, as app-shells AC-22). Tests that trigger
`Log.w/e` install a `RecordingLogSink`.

### 4.1 PR-V1 — voice input

- AC-1 `SearchViewModel` with `NoVoiceInput` (and with a fake whose `isAvailable()` is false) has `voice = Hidden`;
  `SearchScreen` (UI) shows no mic button. With an available fake it is `Idle` and the button is shown.
- AC-2 Permission flow with a fake `VoiceInput`: `Granted` → `listen` is collected and `requestMicPermission` is never
  called; `NotGranted` → one `requestMicPermission`, then `listen` on `Granted`; `NotGrantedShowRationale` →
  `Rationale` and no request until `confirmVoiceRationale()`; Cancel from `Rationale` → `Idle`, no request.
- AC-3 `requestMicPermission` → `Denied` gives `Idle` and the `search_voice_permission_denied` message; `Blocked` gives
  `PermissionBlocked`; `openMicSettings()` calls `openAppSettings()` once.
- AC-4 No permission request and no `listen` happen without `startVoice()`: creating the ViewModel, entering/leaving
  Search, typing and submitting call neither (recording fake).
- AC-5 `Partial("ca")`, `Partial("cats")` update the field text in order and trigger **no** `searchSuggestions` calls;
  `Final("cats")` sets the text and submits exactly once (one `search` call, history written iff
  `SearchHistoryEnabled`). A blank `Final` gives `Failed(NoMatch)` and no search.
- AC-6 Each `VoiceError` maps to its `VoiceUiState`: `PermissionDenied` → `PermissionBlocked`, `Unavailable` →
  `Hidden`, the others → `Failed(error)`; Retry from `Failed` starts a new `listen`.
- AC-7 `cancelVoice()`, Back on the panel (UI), leaving Search and `onCleared` cancel the `listen` collector
  (fake records cancellation) and restore the pre-listening field text. A session longer than `VoiceSessionLimit`
  (virtual time) is cancelled with `Failed(Timeout)`.
- AC-8 `languageTag` passed to `listen` is `"ru"`/`"en"` when `UiLanguage` is set, null when it is empty.
- AC-9 With a `RecordingLogSink` at `Verbose` over AC-2…AC-7, no log entry contains a partial or final transcript;
  `VoiceEvent.Partial/Final.toString()` and `SearchUiState.toString()` contain no transcript text.
- AC-10 (UI, TV) With an available fake: from the focused field Right moves focus to the mic button; Enter starts
  listening; the Cancel button of the panel has focus while listening; Back cancels and returns focus to the mic
  button. (UI, Desktop) no mic button is composed for `NoVoiceInput`.
- AC-11 (UI) The root key handler: `Key.Search` and `Key.VoiceAssist` key-up on Home, Library and the player route
  post `StartVoice` and show Search with the voice panel `Listening` (available fake); with `Hidden` they only open
  Search with the field focused.
- AC-12 (Robolectric) `MainActivity.onSearchRequested()` returns true and posts `StartVoice`; no system search dialog
  is started (`ShadowActivity` next started activity is null).
- AC-13 (Robolectric) `AndroidVoiceInput`: the recognizer intent has exactly the extras in §3.3 (and
  `EXTRA_LANGUAGE` only when a tag is given); every `SpeechRecognizer.ERROR_*` constant available at compile SDK maps
  as in §3.3; cancelling the flow calls `cancel()` and `destroy()` on the recognizer; `isAvailable()` follows
  `ShadowSpeechRecognizer`/package-manager availability.
- AC-14 (Robolectric) `MainActivity.onStop` while listening cancels the session (recognizer destroyed).

### 4.2 PR-V2 — global search and external entry

- AC-15 `ExternalSearchParser`: `ACTION_SEARCH` + `"  cats   and dogs "` → `Search("cats and dogs")`; blank/missing
  query → null; 500-char query → truncated to 200; `ACTION_VIEW` + `telvy://video/dQw4w9WgXcQ` → `OpenVideo`.
- AC-16 Parser rejects (null) each of: other actions (`MAIN`, `SEND`, GMS `SEARCH_ACTION`, null), `ACTION_VIEW` with
  `https://www.youtube.com/watch?v=…`, `TELVY://video/…`, `telvy://Video/…`, `telvy://video/` + invalid id, extra path
  segment, query string, fragment, user info, port, `telvy://channel/…`, `ACTION_SEARCH` with only `dataUri`.
- AC-17 (Robolectric) `ExternalSearchActivity` started with `ACTION_SEARCH` + `query` + hostile extras
  (`account_name`, `SearchManager.APP_DATA` bundle, `deepLinkIds`, an unparcelable custom `Parcelable`) posts only
  `ExternalQuery(q)`; the account state of a recording `AuthRepository` fake is unchanged and was never read; the
  next started activity is `MainActivity` with action `MAIN`, category `LAUNCHER`, no data and no extras; the
  activity is finishing after `onCreate`. A `Bundle` that throws on unparcel → nothing posted, still finishing, no
  crash.
- AC-18 (Robolectric) `ACTION_VIEW` `telvy://video/<id>` → `ExternalNavigation` holds `id`; `TelvyApp` (UI test with a
  posted id, on TV and Phone device types) shows `VideoRoute(id)` and **no** `PlayerRoute` is on the back stack and no
  `PlayerController` is created.
- AC-19 `SearchScreen` consuming `ExternalQuery(q)` submits `q` once and does **not** write search history even when
  `SearchHistoryEnabled` is true; the request is consumed (a recomposition does not resubmit).
- AC-20 (Robolectric) `GlobalSearchProvider.query` for `search_suggest_query/cats` and for `selectionArgs = ["cats"]`
  returns at most `MAX_ROWS` rows built from a `FakeYouTubeSource` (`SearchFilter.Videos`), with exactly the §3.5
  columns; `intentData` is `telvy://video/<id>`; non-allow-listed thumbnail hosts give a null image; channel/playlist
  items are dropped; `limit=3` caps at 3. With a `RecordingLogSink` at `Verbose` over AC-15…AC-22, no log entry
  contains a query or a video ID from an intent.
- AC-21 The provider path resolves only `YouTubeSource` and `Settings`: with recording overrides,
  `AuthenticatedYouTube`, `AuthRepository`, `SecureStorage`, `TelvyDatabase` and
  `SearchHistoryRepository` are never created during `query`, and no search history row is written.
- AC-22 Provider returns an empty cursor (fixed columns, no `search` call) for: `TvGlobalSearchEnabled = false`, a
  blank query, an unknown path (`/`, `/videos`, `search_suggest_shortcut`), Koin not started; and returns an empty
  cursor after `Timeout` (fake source that never completes, virtual time) or when the `CancellationSignal` is
  cancelled (the source call is cancelled).
- AC-23 `insert`, `update`, `delete`, `bulkInsert`, `call` and `openFile` throw `UnsupportedOperationException`;
  `getType` returns `SUGGEST_MIME_TYPE` only for the suggest path.
- AC-24 `ManifestSecurityRules` unit tests (new fixtures, each producing exactly its rule's violation): provider
  without `permission`; with `permission` = `GLOBAL_SEARCH` but `readPermission` or `writePermission` set; with
  another permission; with `grantUriPermissions="true"`; with a `<path-permission>` child; with authority
  `tv.telvy.search`; a second exported provider; `ExternalSearchActivity` with a `<data>`, a `BROWSABLE` category, an
  extra action, or without `Theme.NoDisplay`; another exported activity; `RECORD_AUDIO` without the `microphone`
  feature, or with `required="true"`. The updated real-world valid fixture (with the §3.5 manifest) has no
  violations.
- AC-25 `check<Variant>ManifestSecurity` passes for all four variants; the merged `full` and `foss` manifests have
  provider authorities `tv.telvy.globalsearch` and `tv.telvy.foss.globalsearch`; `searchable.xml`'s authority
  resource resolves to the same value per variant (host test reading `R.string.global_search_authority`).

### 4.3 Cross-cutting (both PRs)

- AC-26 Settings: `TvGlobalSearchEnabled` is in `AppSettings.all` and `SettingsRegistry` (exportable, Boolean); the
  Settings › Search toggle exists on Android and is absent for `Distribution.Desktop` (UI test); toggling it writes
  the key.
- AC-27 Every new string key in §3.9 exists in `values` and `values-ru` of `:core:resources` (existing resource
  completeness test), and `global_search_hint` exists in `app/android` `res/values` and `res/values-ru`.
- AC-28 app-shells AC-11 and AC-22 still pass unchanged (Koin start touches no microphone/keyring/DB/network;
  `MainActivity` still drops hostile intents).
- AC-29 `./gradlew prePr` passes (all four Android variants, Desktop distributable; `checkFossDependencies`
  unchanged: no new dependency in any `foss` configuration; dependency verification updated only if a new test
  artifact is needed).

### 4.4 Manual checks (PR description, device matrix from plan §5)

- Chromecast GTV and Shield: mic button → permission prompt → recognition in en and ru; deny / "don't ask again" →
  rationale / blocked panel → Open settings.
- Remote mic/search button: record which device delivers `KEYCODE_SEARCH`/`VOICE_ASSIST` to the app and which
  routes it to the Assistant.
- System search on Android TV (Shield, Android TV 11 emulator image): Telvy results appear, selecting one opens the
  details screen; `adb shell content query --uri content://tv.telvy.globalsearch/search_suggest_query/cats` from the
  shell user is **denied** (no `GLOBAL_SEARCH`); a test app without the permission gets `SecurityException`.
- A `foss` build on an emulator image without Google apps: mic button hidden.

## 5. §3 security checklist

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | Yes | No new HTTP client. The provider uses the existing public `YouTubeSource` (HTTPS-only `createHttpClient`). Speech traffic is the system recognition service's, not Telvy's. Thumbnails returned to the system UI pass `:core:ui` `YouTubeImagePolicy` (HTTPS YouTube image hosts only) (AC-20). |
| 3.2 Tokens | Yes (non-use) | Neither the provider nor the external entry touches `SecureStorage`, tokens or accounts (AC-21, AC-17). |
| 3.3 Auth-header isolation | Yes (non-use) | Only the plain public source is used; no `GoogleApiHttpClient`, no `AuthenticatedYouTube` (AC-21). This is the direct fix for SmartTube's authenticated exported search. |
| 3.4 Backups | Yes | No new stored data except one Boolean setting (non-secret, exportable). No audio or transcript is stored; external queries are not written to history (AC-19). |
| 3.5 Android components | **Core** | Two new exported components, each the minimum Android requires and each pinned by a build rule (AC-24, AC-25): (1) `GlobalSearchProvider`, `android:permission="android.permission.GLOBAL_SEARCH"` (`signature|privileged`), read-only, no URI grants, public data only, fixed columns, strict URI/argument handling (AC-20…AC-23) — satisfies "no exported ContentProvider without permission"; (2) `ExternalSearchActivity`, the searchable activity, `Theme.NoDisplay`, only `ACTION_SEARCH`/`DEFAULT` in its filter, no `<data>`, not `BROWSABLE`. It cannot be permission-protected because the Assistant and the TV search app launch it as ordinary callers; instead it reads only `action`, `SearchManager.QUERY` and `dataString` (strict `telvy://video/<id>`), ignores every other extra (no `account_name` or any account selection), and can only show a search or a video details screen — no playback, no history writes, no account or settings change (AC-15…AC-19). Intent validation follows app-shells AC-22: `MainActivity` still receives only a clean launcher intent (AC-17, AC-28). `RECORD_AUDIO` is the only new permission, allow-listed with a justification and requested only after a user action (AC-2, AC-4). |
| 3.6 Updates | No | — |
| 3.7 Remote JS | No | No WebView/JCEF. |
| 3.8 Logs | Yes | Transcripts, partial text, provider queries and external queries are never logged; errors are logged by type/code only (AC-9, AC-20). |
| 3.9 Privacy | Yes | Microphone only on demand, never in the background or PiP (AC-4, AC-14); the rationale states that audio goes to the device's speech service. Android TV search integration can be switched off in Settings (AC-26), and then no query leaves the device through Telvy (AC-22). `foss` gains no Google dependency: `SpeechRecognizer` is a platform API (AC-29). |
| 3.10 Supply chain | Yes | No new runtime dependency. Robolectric is already pinned. |
| 3.11 R8 / debuggable | Yes | The provider and activity are manifest-referenced (kept by AAPT rules); release builds in `prePr` (AC-29). |
| 3.12 DIAL / cast | No | — |

## 6. Dependencies

### 6.1 Upstream (merged)

`features-public` (`:feature:search`, `SearchViewModel`, `:core:ui` `YouTubeImagePolicy`, `VideoRoute`, `TelvyApp` key
handling), `app-shells` (`ManifestSecurityRules`, `MainActivity` intent replacement, Robolectric setup),
`settings-feature` (Settings › Search, `SettingsRegistry`), `youtube-newpipe` (public `YouTubeSource`).

### 6.2 Changes to other modules (additive)

- `:feature:search`: `voice` and `external` packages; `SearchViewModel` constructor gains `voice` and `requests`;
  `SearchUiState.voice`; mic button and voice panel in `SearchScreen`.
- `:core:ui`: `TelvyIcon.Mic` (hand-written `ImageVector`, as the other icons).
- `:core:settings`: `AppSettings.TvGlobalSearchEnabled`.
- `:feature:settings`: registry entry and the Search-section toggle.
- `:core:resources`: §3.9 strings (en, ru).
- `:app:shared`: `AndroidVoiceInput`, `VoiceActivityHolder` (androidMain), `ExternalNavigation`, Koin bindings, root
  key handling for `Search`/`VoiceAssist`.
- `:app:android`: manifest (§3.5), `GlobalSearchProvider`, `ExternalSearchActivity`, `res/xml/searchable.xml`,
  `res/values-ru/strings.xml`, `resValue` for the authority, `MainActivity.onSearchRequested`/`onStop` hooks and
  permission launcher registration.
- `build-logic`: `ManifestSecurityRules` rule changes (§3.7) and fixtures.
- Docs: `features-public.md` §2 ("voice search (P2)") and `app-shells.md` §3.5 rule table get a pointer to this spec
  in the implementing PRs.

New libraries: **none** (`android.speech`, `SearchManager`, `ContentProvider` are platform APIs;
`androidx.activity` result contracts are already on the classpath).

Module graph additions: none (no new module; `:feature:search` keeps depending only on `:core:*` and
`:data:youtube-api`).

## 7. Resolved decisions

All proposals below were accepted by the user (relayed by the coordinator).

1. **In-app `SpeechRecognizer` or the system `RecognizerIntent` activity?** `ACTION_RECOGNIZE_SPEECH` needs no
   `RECORD_AUDIO` in Telvy, but on many TV builds no activity handles it, and its UI does not follow the remote/focus
   rules. *Decision*: `SpeechRecognizer` as the plan says, with `RECORD_AUDIO` on demand. No `RecognizerIntent`
   fallback: when no `RecognitionService` exists the mic is hidden, and when the user denied the permission we do not
   route around that choice.
2. **When to show the rationale.** *Decision*: not before the first prompt (the mic press is the context); only when
   `shouldShowRequestPermissionRationale` is true, as an inline panel, never a modal. After a permanent denial show
   the "blocked" panel with Open settings, hidden if the settings activity does not resolve.
3. **What a global-search result opens.** Opening the player directly would let any app that can start an exported
   activity start playback, which writes to the signed-in account's watch history (library) — an account-changing
   action from an intent, forbidden by §3.5. *Decision*: always `VideoRoute` (details) on every device type; playback
   requires the user to press Play. Accept only the internal `telvy://video/<id>` form, no general YouTube URLs
   (deep links stay deferred).
4. **Do external queries (TV search, Assistant) go into search history?** Any app can launch the searchable
   activity, so it could fill the history with arbitrary text. *Decision*: no; the query is shown and submitted, and
   the user's own later submit of it writes history as usual. Voice queries spoken in Telvy's own Search **are**
   written (they are ordinary user submits).
5. **Default of `TvGlobalSearchEnabled`.** Whatever is typed in the TV's system search is sent to YouTube through
   Telvy. *Decision*: default `true` (it is the feature the plan asks for, the data is the same as a YouTube search,
   no account is used), with the toggle and its disclosure text in Settings › Search. Exportable.
6. **Desktop.** macOS `SFSpeechRecognizer` needs an Objective-C/Swift bridge, a usage-description entitlement and
   notarization changes; Windows needs WinRT/COM interop; Linux has no system engine. None is trivial from the JVM.
   *Decision*: no voice input on Desktop in this task (no mic button, `NoVoiceInput`); revisit as a separate task if
   wanted.
7. **foss vs full.** *Decision*: identical code and manifest in both flavors. Neither bundles a speech library;
   availability depends on the device's `RecognitionService` (Google app on most Google TV devices; often none on
   AOSP/foss devices, where the mic is hidden). Fire TV usually has no `RecognitionService` either. `checkFossDependencies`
   is unchanged.
8. **Google Assistant "search for X on Telvy" / GMS `SEARCH_ACTION`.** Assistant on TV routes app searches only for
   apps registered with Google's media catalog; accepting `com.google.android.gms.actions.SEARCH_ACTION` would add
   another exported action for unclear benefit. *Decision*: accept only `android.intent.action.SEARCH` now (the
   standard action Assistant/system search use for searchable apps); add GMS `SEARCH_ACTION` later only if device
   testing shows Assistant sends it, with its own AC and rule update.
9. **Provider result type: full video rows or plain query suggestions?** *Decision*: video rows (Android TV search
   shows cards; query suggestions add nothing over the system's own). First page of `SearchFilter.Videos`, at most
   10 rows, 5 s timeout, no caching.
10. **Remote search key while in the player.** *Decision*: leave the player and open Search with voice (same as
    selecting Search in the menu). The player overlay gets no own mic in this task.
11. **Trampoline activity vs adding the search filter to `MainActivity`.** Adding `ACTION_SEARCH` to `MainActivity`
    would break the "MainActivity accepts nothing" invariant behind app-shells AC-22. *Decision*: the separate
    `Theme.NoDisplay` `ExternalSearchActivity` with an in-memory hand-off, so `MainActivity` stays unchanged and the
    validation lives in one pure, unit-tested parser.
12. **Two PRs or one?** *Decision*: two (PR-V1 voice input, PR-V2 global search, §4.0), independent of each other;
    either may land first. Both run full `prePr`.
