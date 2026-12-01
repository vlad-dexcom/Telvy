# Spec: auth

Task `auth` from [`telvy-plan.md`](../../telvy-plan.md) §7. Depends on `core-modules` (spec #3) and, for
`feature/auth`, on `designsystem` (spec #2).
Status: **accepted** (decisions in §7). The implementation PR must reference the
acceptance-criteria IDs (`AC-n`) below in test names/KDoc and in its description.

## 1. Goal

Let a user sign in to YouTube with a Google account on Android TV, Android Mobile and Desktop, keep several
accounts, switch between them and sign out — with the plan §3 security requirements enforced in code and tests.

| Module | Purpose |
|---|---|
| `:data:auth-api` | Public contracts used by features and `innertube`: `AuthRepository`, `AccessTokenProvider`, device-flow states, account/status models, errors |
| `:data:auth` | Implementation: OAuth 2.0 Device Authorization Grant (RFC 8628) with the **embedded YouTube TV client ID/secret**, token storage only in `SecureStorage`, single-flight refresh, revoke on sign-out, multi-account index, minimal account-profile lookup, and the `GoogleAuth` Ktor plugin with the Google host allow-list (§3.3) |
| `:feature:auth` | Sign-in screen: user code + verification URL + QR code generated **locally**, expiry countdown, error states; `SignInViewModel` |

Key properties:

- The client ID/secret are compile-time constants in the app (`const val`), never fetched or overridden at
  runtime (no remote config, no settings key, no public API parameter). Rotation only via an app release.
- Credentials exist only in `SecureStorage` and in memory (as `Secret`). If `SecureStorage` is unavailable,
  sign-in is refused **before** any network request and no token is ever written anywhere else.
- Concurrent callers needing a fresh access token for the same account trigger exactly one refresh request.
- Sign-out revokes the refresh token at Google (best effort) and always deletes local credentials.
- The `Authorization` header is attached only to HTTPS requests to allow-listed Google hosts, including after
  redirects; third-party clients never carry it.

All modules use the `telvy.kmp.library` convention (Android `minSdk 28`, Desktop JVM 21), `explicitApi()`; packages
`tv.telvy.data.auth` and `tv.telvy.feature.auth`. `:feature:auth` also applies `telvy.compose`.

## 2. Out of scope

- Authenticated InnerTube requests (feed, history, likes, playlists, …) — task `innertube`. This task only provides
  the `GoogleAuth` plugin/client factory and one minimal `account/accounts_list` call for the account profile.
- Account-management UI (account list, switch, sign-out buttons) — task `settings-feature`; this task provides the
  data API for it. The quick switcher in the main navigation is task `account-switcher` ([spec](account-switcher.md));
  it uses the same API (`switchTo`, `switchToGuest`, `signIn`) without changes.
- Navigation route registration and DI wiring in `app/*` (see §7 Q6).
- Brand accounts / channel switching within one Google account, YouTube Kids/supervised accounts.
- Lounge/DIAL pairing (P2 `remote-control`), even though it also shows a code.
- Encrypted settings export (`settings-feature`) — tokens are never exported anyway.
- A passphrase-protected token file for Linux without Secret Service (core-modules decision 3: refusal in MVP).
- Keeping the screen on during sign-in (TV screensaver); can be added in `app-shells`.

## 3. Public interfaces

Signatures are normative for names and semantics; minor shape changes (extra default parameters, extension
helpers) are allowed if this spec is updated in the same PR. `Secret`, `SecureStorage` come from `:core:security`;
`AppResult`/`AppError`, `DispatcherProvider`, `Log` from `:core:common`; `Account`, `Thumbnail` from `:core:model`;
`Clock`/`Instant`/`Duration` per core-modules decision 5.

### 3.1 `:data:auth-api` (package `tv.telvy.data.auth`)

```kotlin
public enum class AccountStatus {
    SignedIn,
    /** Refresh token rejected (invalid_grant), missing or corrupted: credentials were deleted, user must sign in again. */
    ReauthRequired,
}

public data class AuthAccount(val account: Account, val status: AccountStatus)

public sealed interface AuthError {
    /** No secure backend (e.g. Linux without Secret Service): sign-in refused, nothing was requested or stored. */
    public data object SecureStorageUnavailable : AuthError
    public data object TooManyAccounts : AuthError            // limit AuthRepository.MAX_ACCOUNTS = 10
    public data object CodeExpired : AuthError                // expires_in elapsed or expired_token
    public data object AccessDenied : AuthError               // user declined (access_denied)
    /** Google rejected the embedded client (invalid_client / unauthorized_client) — needs an app update. */
    public data object ClientRejected : AuthError
    public data class Network(val error: AppError) : AuthError
    public data class Protocol(val message: String) : AuthError  // malformed/unexpected response; no secrets in message
}

public sealed interface DeviceFlowState {
    public data object RequestingCode : DeviceFlowState
    public data class AwaitingUser(
        val userCode: String,
        /** Validated https URL on google.com / youtube.com (see AC-9); shown as text. */
        val verificationUrl: String,
        /** Encoded into the QR code: verification_uri_complete if valid, else [verificationUrl]. */
        val qrContent: String,
        val expiresAt: Instant,
    ) : DeviceFlowState
    public data class SignedIn(val account: Account) : DeviceFlowState
    public data class Failed(val error: AuthError) : DeviceFlowState
}

public interface AuthRepository {
    /** Accounts in sign-in order; empty when signed out or SecureStorage is unavailable. */
    public val accounts: StateFlow<List<AuthAccount>>
    /** null = guest. Only a SignedIn account can be active. */
    public val activeAccount: StateFlow<Account?>

    public suspend fun isSecureStorageAvailable(): Boolean

    /**
     * Added by `library` (spec library §3.9). Starts at Loading; moves once to Loaded or StorageUnavailable, published
     * together with [accounts]/[activeAccount]. While Loading, an empty [accounts] and a null [activeAccount] mean
     * "unknown", not "signed out": consumers must not act on them (e.g. delete per-account data).
     */
    public val loadState: StateFlow<AuthLoadState>

    /**
     * Cold flow. Each collection starts a new device authorization and cancels any other running one.
     * Terminal states: SignedIn, Failed. Cancelling the collector stops polling immediately.
     * On success the account is persisted and becomes active; signing in an account that already exists
     * replaces its credentials (old refresh token revoked) and keeps its position.
     */
    public fun signIn(): Flow<DeviceFlowState>

    /** Fails with AppError.Storage for an unknown or ReauthRequired account. */
    public suspend fun switchTo(accountId: String): AppResult<Unit>
    /** Cannot fail: the guest identity is always available. */
    public suspend fun switchToGuest()

    /**
     * Revokes the refresh token (best effort, ≤ 10 s) and always deletes local credentials and profile.
     * If it was the active account, the app becomes guest (no automatic switch to another identity).
     */
    public suspend fun signOut(accountId: String): AppResult<Unit>

    public companion object {
        // account-switcher: moved here from AuthSession, so Settings and the switcher share one limit.
        public const val MAX_ACCOUNTS: Int = 10
    }
}

/** Added by `library` (spec library §3.9). */
public enum class AuthLoadState { Loading, Loaded, StorageUnavailable }

public sealed interface TokenResult {
    public data class Token(val accessToken: Secret, val expiresAt: Instant) : TokenResult
    public data object NotSignedIn : TokenResult
    public data object ReauthRequired : TokenResult
    public data object SecureStorageUnavailable : TokenResult
    /** Transient (network/5xx); stored credentials are kept. */
    public data class Failure(val error: AppError) : TokenResult
}

public interface AccessTokenProvider {
    /** Cached token if it is valid for > 60 s, else refreshes. Single-flight per account. */
    public suspend fun accessToken(accountId: String): TokenResult
    /**
     * Called after a 401 with [rejected]. If a different (newer) token is already cached it is returned without
     * a request; otherwise one forced refresh is performed (single-flight shared with [accessToken]).
     */
    public suspend fun refreshAfterRejection(accountId: String, rejected: Secret): TokenResult
}
```

### 3.2 `:data:auth` (package `tv.telvy.data.auth`, implementation)

```kotlin
/** Embedded YouTube TV OAuth client. Values are source constants; nothing reads them from network or settings. */
internal object YouTubeTvOAuthClient {
    const val CLIENT_ID: String = "…"          // YouTube TV client ID
    const val CLIENT_SECRET: String = "…"      // YouTube TV client secret
    const val SCOPE: String = "http://gdata.youtube.com https://www.googleapis.com/auth/youtube-paid-content"
    const val DEVICE_CODE_URL: String = "https://oauth2.googleapis.com/device/code"
    const val TOKEN_URL: String = "https://oauth2.googleapis.com/token"
    const val REVOKE_URL: String = "https://oauth2.googleapis.com/revoke"
    const val DEVICE_GRANT_TYPE: String = "urn:ietf:params:oauth:grant-type:device_code"
}
// SCOPE is an OAuth scope identifier, not a URL that is requested (§3.1 is unaffected).

/** §3.3 allow-list: https, port 443, host ends with ".youtube.com" or ".googleapis.com" (case-insensitive,
 *  trailing dot ignored, IP literals and look-alikes rejected). */
public object GoogleAuthHosts {
    public fun isAllowed(url: Url): Boolean
}

public class GoogleAuthConfig {
    public lateinit var tokenProvider: AccessTokenProvider
    /** Account used when a request does not set [AuthAccountKey]; usually AuthRepository.activeAccount.value?.id. */
    public var defaultAccountId: () -> String? = { null }
}
/** Per-request account override; set [NoAuth] to send a request without credentials. */
public val AuthAccountKey: AttributeKey<String>
public val NoAuth: AttributeKey<Unit>
/** Per-request explicit token (used only for the profile lookup during sign-in, before the account is stored). */
public val ExplicitBearer: AttributeKey<Secret>

/**
 * On every send (incl. each redirect hop): removes any Authorization header set by the caller, then — only if
 * GoogleAuthHosts.isAllowed(url) and NoAuth is absent — adds "Authorization: Bearer <token>" from
 * ExplicitBearer, else from tokenProvider for AuthAccountKey ?: defaultAccountId().
 * On 401 from an allowed host (provider tokens only): refreshAfterRejection once and retries once.
 */
public val GoogleAuth: ClientPlugin<GoogleAuthConfig>

/** Client for Google APIs (used by innertube): core:network client + GoogleAuth. */
public fun createGoogleApiClient(
    engine: HttpClientEngine?,                  // null = production OkHttp engine
    config: NetworkConfig,
    tokenProvider: AccessTokenProvider,
    defaultAccountId: () -> String?,
): HttpClient

/** Entry point for DI (app-shells). One instance per process; it is both repository and token provider. */
public class DefaultAuthRepository(
    storage: SecureStorage,
    oauthHttpClient: HttpClient,                // plain core:network client, WITHOUT GoogleAuth
    profileSource: AccountProfileSource,
    clock: Clock,
    dispatchers: DispatcherProvider,
    scope: CoroutineScope,
) : AuthRepository, AccessTokenProvider

public data class AccountProfile(
    /** Stable Google-side identifier (e.g. channel ID / obfuscated gaia ID from accounts_list). */
    val externalId: String,
    val displayName: String,
    val email: String?,
    val avatarUrl: String?,
)
public fun interface AccountProfileSource {
    public suspend fun fetch(accessToken: Secret): AppResult<AccountProfile>
}
/** POST https://www.youtube.com/youtubei/v1/account/accounts_list with the TV client context, via a GoogleAuth client. */
public class InnerTubeAccountProfileSource(googleApiClient: HttpClient) : AccountProfileSource
```

**Device flow** (RFC 8628 with Google field names):

1. `isAvailable()` on `SecureStorage`; false → `Failed(SecureStorageUnavailable)`, no request. If there are
   already `MAX_ACCOUNTS` (10) accounts and none of them is `ReauthRequired` → `Failed(TooManyAccounts)`, no
   request. (Otherwise the limit is re-checked in step 5 once the account identity is known.)
2. `POST DEVICE_CODE_URL` form `client_id`, `scope` → `device_code`, `user_code`, `verification_url` (or
   `verification_uri`), optional `verification_uri_complete`, `expires_in`, `interval` (default 5 s).
3. Poll `POST TOKEN_URL` form `client_id`, `client_secret`, `device_code`, `grant_type` every `interval`:
   `authorization_pending` → continue; `slow_down` → interval += 5 s; `access_denied` → `AccessDenied`;
   `expired_token` or `clock.now() >= expiresAt` → `CodeExpired`; `invalid_client`/`unauthorized_client` →
   `ClientRejected`; IO error/5xx → continue until success, another answer or expiry (never terminal: Android 15+
   blocks the network of a backgrounded app while the user is in the browser); after 3 consecutive ones the code is
   re-emitted as `AwaitingUser(connectionProblem = true)`, and with `false` again once the endpoint answers
   `authorization_pending`/`slow_down`; other errors → `Protocol`. Only `IOException`s (incl. timeouts) count as
   network errors; any other client-side failure → `Protocol` (shown as `Unknown`, never as "No connection").
4. Success → `profileSource.fetch(access)`; on failure the account gets a local random `externalId` and empty
   display name (UI shows a localized "Google account"). Account `id` = first 32 hex chars of
   `SHA-256("acct:" + externalId)`.
5. If the account id is new and 10 accounts already exist → revoke the just-issued refresh token, emit
   `Failed(TooManyAccounts)`. Otherwise persist (order below), make active, emit `SignedIn`. If persisting throws,
   revoke the just-issued refresh token, emit `Failed(SecureStorageUnavailable)`.

**Secure storage layout** (all values UTF-8 JSON, each ≤ 1.5 KiB so the Base64 form fits the Windows Credential
Manager 2560-byte blob limit):

| Key | Content |
|---|---|
| `auth.v1.credential.<id>` | `refresh_token`, `access_token`, `access_expires_at_ms`, `scope` |
| `auth.v1.profile.<id>` | `externalId`, `displayName`, `email`, `avatarUrl` (one URL only) |
| `auth.v1.index` | `{ "accounts": [<id>…], "active": <id>|null }` |

Write order credential → profile → index (the index write commits the account); deletion order index → credential
→ profile. On load, ids not in the index are deleted; an indexed id with missing/corrupted credential becomes
`ReauthRequired`; a corrupted index resets to empty and the orphan entries are deleted.
*Implementation note (impl PR):* `SecureStorage` has no key enumeration, so "ids not in the index" are the ones the
repository can know about: a failed sign-in write rolls back immediately (new account: its credential/profile keys are
removed; re-signed account: the previous credential/profile are restored), and for a corrupted index every 32-hex id
still recognizable in its raw bytes is deleted. The profile is shrunk in memory exactly as stored (AC-16); drop order
when a value would exceed 1536 bytes: avatar URL → email → display name truncated to 100 chars → empty name (only the
first step is reachable with the AC-16 maximum inputs). Every state mutation (sign-in persist, refresh, `switchTo`,
`switchToGuest`, `signOut`) runs non-cancellably under the state lock, so a cancelled caller can never leave storage and
memory disagreeing; the sign-out revoke is launched in the repository scope from inside that section.
AC-9 additionally rejects (falls back for) unparseable URLs — never an exception — and URLs longer than 512 chars, so
`qrContent` always fits a QR code; the ViewModel still guards encoding (falls back to `verificationUrl`) and maps any
unexpected failure to `Error(Unknown)` without logging its message. Nothing related to auth
is stored in `:core:settings` or `:core:database`. Tokens in memory are held only as `Secret`; all classes holding
tokens have `toString()` without token values. (Impl PR: `DeviceFlowState.AwaitingUser` and `SignInUiState.ShowCode` also mask the user
code / QR content in `toString()`, since a user code grants sign-in to whoever enters it first.)

**Refresh**: `POST TOKEN_URL` form `client_id`, `client_secret`, `refresh_token`, `grant_type=refresh_token`. One
`Mutex` (or in-flight `Deferred`) per account id. A rotated `refresh_token` in the response is persisted.
`invalid_grant` → credential deleted, status `ReauthRequired`, active account → guest if it was active.

**Revoke**: `POST REVOKE_URL` with form body `token=<refresh_token>` (never in the query string), 10 s timeout;
failures are logged at Warn without the token and do not block local deletion. `signOut` deletes the local data first
and then revokes (so local deletion never waits for the network); the replaced refresh token of a re-signed account is
revoked in the background.

### 3.3 `:feature:auth` (package `tv.telvy.feature.auth`)

```kotlin
public sealed interface SignInUiState {
    public data object Loading : SignInUiState
    public data class ShowCode(
        val userCode: String,
        val verificationUrl: String,
        val qr: QrMatrix,
        val remaining: Duration,        // updated every second from Clock, never negative
        val connectionProblem: Boolean = false, // from AwaitingUser.connectionProblem
    ) : SignInUiState
    public data class Success(val account: Account) : SignInUiState
    public data class Error(val reason: SignInErrorReason) : SignInUiState
}
public enum class SignInErrorReason { StorageUnavailable, TooManyAccounts, Expired, Denied, ClientRejected, Network, Unknown }

public class SignInViewModel(
    repository: AuthRepository,
    clock: Clock,
    qrEncoder: QrEncoder = QrEncoder.Default,
) : ViewModel {                         // org.jetbrains.androidx.lifecycle (KMP)
    public val state: StateFlow<SignInUiState>
    public fun start()                  // idempotent while a flow is running
    public fun retry()                  // new code (Expired / Denied / Network / Unknown)
    public fun cancel()                 // stops polling
}

/** QR module matrix (true = dark); generated locally, no network. */
public class QrMatrix(public val size: Int, private val modules: BooleanArray) {
    public operator fun get(x: Int, y: Int): Boolean
}
public fun interface QrEncoder {
    /** Error correction level M, byte mode, smallest version that fits. */
    public fun encode(text: String): QrMatrix
    public companion object { public val Default: QrEncoder }   // zxing:core only, jvmCommon actual
}

/** Draws [matrix] on Canvas: black on white, 4-module quiet zone, regardless of theme. */
@Composable public fun QrCodeImage(matrix: QrMatrix, contentDescription: String, modifier: Modifier = Modifier)

@Composable
public fun SignInScreen(
    viewModel: SignInViewModel,
    onSignedIn: (Account) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
)
```

Screen layout and behaviour (uses `TelvyTheme`, `TelvyText`, `TelvyButton`, `TelvyLoading`, `TelvyError`,
`TelvyMessage`, `LocalAdaptiveInfo`, `initialFocus`, `dpadFocusGroup` from designsystem):

- `ShowCode`: Expanded/Medium width (TV, desktop, landscape) — QR left, instructions right; Compact — column with
  code first, then QR. Instructions: "Go to `<verificationUrl>` on your phone or computer and enter the code", the
  user code in a large `displayLarge` style, "or scan the QR code", remaining time `m:ss`. QR side ≥ 200 dp on TV,
  ≥ 160 dp elsewhere. With `connectionProblem` a hint "No connection. Still waiting for the sign-in, check the
  network." is shown below the countdown; the code stays on screen.
- Buttons: **Copy code** on every device type, directly under the code (screens-restyle §3.9; copies only the user
  code via `LocalClipboard`, label turns into "Copied"; the device code never reaches the UI), **Cancel** (initial focus on TV), and on `DeviceType.Phone`/`Desktop` only **Open in browser**, which opens
  `verificationUrl` via `LocalUriHandler` (the URL is already validated; no intent extras, no other URLs).
- `Expired`/`Denied`/`Network`/`Unknown`: message + **Get new code**/**Retry**; `StorageUnavailable`: explanation that
  this device has no secure storage (Linux: install/unlock a Secret Service keyring) and only **Close**;
  `ClientRejected`: "Sign-in is temporarily unavailable, update Telvy"; `TooManyAccounts`: limit message.
- `Success` → `onSignedIn(account)` exactly once. Back/Cancel → `cancel()` + `onClose()`.
- Strings are added to `:core:resources` (en + ru): `auth_title`, `auth_instructions`, `auth_scan_qr`,
  `auth_qr_description`, `auth_code_expires_in`, `auth_code_expired`, `auth_get_new_code`, `auth_denied`,
  `auth_open_in_browser`, `auth_storage_unavailable`, `auth_client_rejected`, `auth_too_many_accounts`,
  `auth_default_account_name`, `auth_copy_code`, `auth_code_copied`, `auth_connection_problem`, `auth_close` (label of the **Close** button; added in the impl PR — no existing string
  says "Close"). Network/unknown errors reuse `error_network`/`error_generic`, Retry/Cancel reuse `action_*`.

## 4. Acceptance criteria

Each AC maps to at least one test named/annotated with its ID. Data tests run in `commonTest` (or `jvmCommon`
tests where Java APIs are needed) with Ktor `MockEngine`, `InMemorySecureStorage`/`UnavailableSecureStorage`,
`RecordingLogSink`, virtual-time dispatcher and a clock tied to it. UI tests run in `desktopTest`
(`runComposeUiTest`), as decided for designsystem.

**Device flow (`:data:auth`)**
- AC-1 With `UnavailableSecureStorage`, `signIn()` emits `Failed(SecureStorageUnavailable)` and the engine receives
  **zero** requests.
- AC-2 The device-code request is a form POST to `DEVICE_CODE_URL` with exactly `client_id = CLIENT_ID` and
  `scope = SCOPE`; token polls carry `CLIENT_ID`, `CLIENT_SECRET`, `device_code`, `DEVICE_GRANT_TYPE`. No public
  API, constructor or settings key accepts a client ID/secret (verified by the `explicitApi` surface + review).
- AC-3 Happy path: `RequestingCode` → `AwaitingUser(userCode, verificationUrl, qrContent, expiresAt = now +
  expires_in)` → after N `authorization_pending` polls → `SignedIn(account)`; the account is in `accounts` with
  `SignedIn` and is `activeAccount`.
- AC-4 Polls happen no earlier than `interval` apart (default 5 s when absent); `slow_down` increases the interval
  by 5 s for all following polls.
- AC-5 `access_denied` → `AccessDenied`; `expired_token` → `CodeExpired`; reaching `expiresAt` without an answer →
  `CodeExpired` and no further polls; `invalid_client`/`unauthorized_client` → `ClientRejected`; unknown error or
  malformed JSON → `Protocol` whose message contains no response body.
- AC-6 Transient errors (IOException, 5xx) while polling never end the flow while the code is valid (20 failures in a
  row, then tokens → `SignedIn`; offline until `expiresAt` → `CodeExpired`); after 3 consecutive ones `AwaitingUser`
  is re-emitted with `connectionProblem = true`, and with `false` after the next `authorization_pending`. A non-IO
  client failure (code request or poll) → `Failed(Protocol)`, not `Network`.
- AC-7 Cancelling the collector during `AwaitingUser` stops polling: no request after cancellation. Starting a second
  `signIn()` collection cancels the first one's polling.
- AC-8 With 10 `SignedIn` accounts a new `signIn()` emits `Failed(TooManyAccounts)` with zero requests. With 10
  accounts of which one is `ReauthRequired`, re-signing that account succeeds (replaces it), while a different new
  account is refused after the poll with its refresh token revoked.
- AC-9 `verificationUrl`/`qrContent` are accepted only if https and host is `google.com`, `www.google.com`,
  `youtube.com` or `www.youtube.com`; otherwise `verificationUrl` falls back to `https://www.google.com/device` and
  `qrContent` to `verificationUrl`. A valid `verification_uri_complete` becomes `qrContent`.
- AC-10 If persisting tokens throws after a successful poll, the issued refresh token is revoked, the flow emits
  `Failed(SecureStorageUnavailable)` and `accounts` is unchanged.

**Accounts and storage**
- AC-11 After sign-in, storage contains exactly `auth.v1.credential.<id>`, `auth.v1.profile.<id>`, `auth.v1.index`;
  a new `DefaultAuthRepository` on the same storage restores `accounts` and `activeAccount`.
- AC-12 `id` is the 32-hex SHA-256 prefix of `"acct:" + externalId`; signing in the same Google account again
  replaces its credentials (old refresh token revoked), keeps one entry and its position.
- AC-13 If `profileSource` fails, sign-in still succeeds with a random external id and empty display name.
- AC-14 Crash consistency: when the storage fails on the credential, profile or index write, the persisted state
  after reload contains no partial account (no orphan keys after load, index unchanged).
- AC-15 Load recovery: indexed id with missing or corrupted credential → `ReauthRequired` (and not active);
  corrupted index → empty account list and orphan keys deleted; no exception escapes.
- AC-16 Every stored value is ≤ 1536 bytes for an account with a 100-char name, 254-char email and 2048-char avatar
  URL (the avatar URL is dropped if it would exceed the limit).
- AC-17 `switchTo` changes `activeAccount`; unknown or `ReauthRequired` id → `Failure(AppError.Storage)` and no
  change; `switchToGuest` sets null; the active id survives reload.
- AC-18 No auth data reaches `:core:settings`/`:core:database`: `:data:auth` does not depend on them (build check),
  and its only persistence is `SecureStorage`.

**Tokens and refresh**
- AC-19 `accessToken` returns the cached token while it is valid for > 60 s (no request) and refreshes otherwise;
  a rotated `refresh_token` in the response is persisted.
- AC-20 Single-flight: 50 concurrent `accessToken(id)` calls with an expired token produce exactly **one** refresh
  request and all receive the same token; refreshes for two different accounts run independently.
- AC-21 `refreshAfterRejection(id, old)` returns the already-refreshed token without a request when the cached
  token differs from `old`; otherwise performs one refresh (single-flight with AC-20).
- AC-22 `invalid_grant` on refresh → `ReauthRequired`, credential deleted, account status `ReauthRequired`, and if
  it was active `activeAccount` becomes null. Network/5xx → `Failure`, credential kept.
- AC-23 `accessToken` for an unknown id → `NotSignedIn`; with an unavailable storage at load →
  `SecureStorageUnavailable` and `accounts` empty.

**Sign-out**
- AC-24 `signOut` POSTs `REVOKE_URL` with the refresh token in the form body (the request URL has no query) and
  deletes the account's three keys; the active account becomes null (guest), other accounts stay.
- AC-25 Revoke network failure or timeout (10 s virtual) still deletes local credentials and returns `Success`.

**`GoogleAuth` plugin / allow-list (§3.3)**
- AC-26 `GoogleAuthHosts.isAllowed` accepts `https://www.youtube.com`, `https://m.youtube.com`,
  `https://youtubei.googleapis.com`, `https://oauth2.googleapis.com`, `https://WWW.YOUTUBE.COM.`; rejects
  `http://www.youtube.com`, `https://youtube.com.evil.com`, `https://evilyoutube.com`, `https://youtube.com`,
  `https://googleapis.com`, `https://www.youtube.com:8443`, `https://sponsor.ajay.app`,
  `https://www.youtube.com@evil.com`, IP literals.
- AC-27 A client with `GoogleAuth` adds `Authorization: Bearer <token>` to allowed hosts only; a request to a
  non-allowed host carries no `Authorization`, even if the caller set one manually.
- AC-28 A redirect from an allowed host to a non-allowed host does not forward `Authorization` to the second hop.
- AC-29 `NoAuth` suppresses the header; `AuthAccountKey` selects the account; `ExplicitBearer` is used as-is (allowed
  hosts only, no 401 retry); no account/`NotSignedIn` → request is sent without the header.
- AC-30 401 from an allowed host → exactly one `refreshAfterRejection` and one retry with the new token; a second
  401 is returned to the caller (no loop); `ReauthRequired` → the original 401 is returned.
- AC-31 Clients from `core:network` `createHttpClient` (third-party services) never carry `Authorization` while a
  user is signed in (test builds both clients side by side).

**Logs and secrets (§3.8)**
- AC-32 Running AC-3, AC-19, AC-24 and AC-30 with `Log.minLevel = Verbose` and network `HttpLogLevel.Headers`:
  `RecordingLogSink` contains none of the access token, refresh token, `device_code`, `user_code`, client secret or
  email.
- AC-33 `toString()` of `DeviceFlowState`, `TokenResult`, stored-credential and any internal state object contains
  no token value.

**Feature (`:feature:auth`)**
- AC-34 `QrEncoder.Default` output decodes (zxing:core reader via an in-test `LuminanceSource`, no AWT/javase) back to the input for a 60-char https URL and
  for `verification_uri_complete`-style URLs; `QrCodeImage` renders dark modules black and light white with a
  4-module quiet zone under both light and dark `TelvyColors` (pixel check of `captureToImage`).
- AC-35 `SignInViewModel` maps `DeviceFlowState`/`AuthError` to `SignInUiState` (all `SignInErrorReason` values);
  `remaining` counts down each second via the clock and never goes negative; `retry()` starts a new flow; `cancel()`
  stops it (no further repository emissions consumed).
- AC-36 (UI) `ShowCode` displays the user code and the verification URL text and a QR node with the localized
  content description; Compact width stacks vertically, Expanded places QR and text side by side.
- AC-37 (UI) On `DeviceType.Tv` there is no "Open in browser" button and Cancel has initial focus; on Phone/Desktop
  the button calls `LocalUriHandler.openUri(verificationUrl)` exactly with the validated URL.
- AC-38 (UI) `StorageUnavailable` shows the explanation and Close only (no code, no QR); `Expired` shows
  "Get new code", which triggers `retry()` on Enter/DirectionCenter.
- AC-39 (UI) `Success` invokes `onSignedIn` exactly once; Cancel invokes `cancel()` and `onClose()`.
- AC-39a (UI) On every device type **Copy code** puts exactly the user code on the clipboard and shows "Copied";
  `ShowCode(connectionProblem = true)` shows the connection hint with the code still visible.
- AC-40 The new `auth_*` strings exist in en and ru (covered by designsystem AC-17 parity test).

**Build**
- AC-41 `./gradlew prePr` passes; dependency verification metadata updated for every new artifact; `:feature:auth`
  depends only on `:data:auth-api`, `core/*` and libraries (not on `:data:auth`).

## 5. Plan §3 security checklist

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | Yes | All endpoints are `https` constants; requests use `core:network` (`HttpsOnly`, TLS 1.2/1.3, system trust). Server-provided verification URLs are validated (AC-9). `SCOPE` contains an `http://` scope identifier that is never requested. |
| 3.2 Tokens | Yes | Access/refresh tokens only in `SecureStorage` (Keystore AES-GCM / OS keyring) and in memory as `Secret`; refusal before any request when unavailable (AC-1, AC-10, AC-23); no plaintext fallback; values sized for keyring limits (AC-16). Client ID/secret are embedded constants, never fetched or overridable (AC-2). Profile email also lives only in `SecureStorage`. |
| 3.3 Auth header isolation | Yes | `GoogleAuth` plugin with strict host allow-list (`*.youtube.com`, `*.googleapis.com` incl. `oauth2.googleapis.com`), https + port 443, re-checked per redirect hop, manual headers stripped (AC-26…30); OAuth calls use a plain client (credentials in form body only); third-party clients have no plugin (AC-31). |
| 3.4 Backups | Yes | Nothing in DataStore/SQLDelight (AC-18); Android `SecureStorage` lives in `noBackupFilesDir`, Desktop in the OS keyring; settings export cannot contain tokens. |
| 3.5 Android components | Yes (negative) | No Activity/Service/Receiver/Provider; "Open in browser" uses `LocalUriHandler` with a validated https URL only, no intent handling. |
| 3.6 Updates | No | Client rotation only via a signed release (plan §6). |
| 3.7 Remote JS | No | No WebView/JCEF; QR generated locally by `zxing:core` (pure Java, no AWT/ImageIO), drawn with Compose, no external services. |
| 3.8 Logs | Yes | Only `Log` with `Redactor`; no tokens, codes, client secret, email in logs (AC-32); `Secret`-based `toString()` (AC-33); revoke uses body, not query (AC-24). |
| 3.9 Privacy | Yes | Account profile fetched only from YouTube; QR without third-party services; sign-out of the active account goes to guest, never silently to another identity. |
| 3.10 Supply chain | Yes | New artifacts pinned in the catalog and `verification-metadata.xml` (AC-41). |
| 3.11 R8/debuggable | Yes (indirect) | kotlinx.serialization models need no extra keep rules beyond the plugin's; verified when app shells build release. |
| 3.12 DIAL/cast | No | — |

## 6. Dependencies and impact on other modules

Prerequisites: implementation of `core-modules` (`SecureStorage`, `Secret`, `Redactor`, `createHttpClient`,
`Crypto.sha256`, `:core:testing`) and of `designsystem` (theme, components, focus, `:core:resources`) merged.
`:data:auth-api` and `:data:auth` can be implemented before `designsystem` lands; `:feature:auth` cannot.

New modules and graph (`implementation` unless noted):

```
:data:auth-api   ← api(:core:common, :core:model, :core:security)            + kotlinx-coroutines
:data:auth       ← :data:auth-api (api), :core:network, :core:security, :core:common, ktor, kotlinx-serialization
:feature:auth    ← :data:auth-api, :core:designsystem, :core:resources, :core:common,
                   lifecycle-viewmodel-compose (JetBrains KMP), zxing core (jvmCommon)
tests            ← :core:testing, ktor-client-mock, turbine, compose ui-test
```

New catalog entries: `com.google.zxing:core` 3.5.x only (Apache-2.0, pure Java, no transitive deps; no `javase`/`android-*` artifacts),
`org.jetbrains.androidx.lifecycle:lifecycle-viewmodel-compose` 2.11.0 (if not yet added by `app-shells`).
*Impl PR:* 2.11.0 instead of 2.9.x because Compose Multiplatform 1.12.2 already resolves `androidx.lifecycle` 2.11.0;
pinning 2.9.x is silently upgraded by Gradle's lifecycle alignment to a 2.11.0-beta01 mix, so the stable 2.11.0 is
declared explicitly.

Shared-file changes (append-only): `settings.gradle.kts` (3 includes), `gradle/libs.versions.toml`,
`gradle/verification-metadata.xml`, `:core:resources` `values/strings.xml` + `values-ru/strings.xml` (`auth_*`).
No `build-logic` changes (relies on the `jvmCommon` source set from core-modules decision 2).

Consumers:
- `innertube`: builds its client with `createGoogleApiClient(…)`; must not create its own `Authorization` logic;
  reacts to `ReauthRequired` by surfacing a sign-in prompt.
- `library`, `settings-feature`: observe `accounts`/`activeAccount`; settings shows account list, switch, sign-out.
- `app-shells`: constructs `DefaultAuthRepository` (single instance) with `PlatformSecureStorage`, a plain
  `createHttpClient` for OAuth and `InnerTubeAccountProfileSource`; registers the sign-in route.
  *Done in the auth impl PR (auth merged after app-shells):* `authModule` in `:app:shared` (qualified
  `OAuthHttpClient`/`GoogleApiHttpClient`, unqualified client stays plain) and `SignInRoute` in `:core:navigation`;
  see app-shells §3.2.
- `sponsorblock`/`ryd`/`dearrow`/`updater`: must keep using plain `createHttpClient` (no `GoogleAuth`).
- `security-tests`: reuses AC-26…31 as the §3.3 regression suite.

## 7. Resolved decisions

All proposals were accepted (decided by the coordinator on behalf of the user), with the clarifications noted.

1. **OAuth endpoints**: `oauth2.googleapis.com` (`/device/code`, `/token`, `/revoke`, RFC 8628 grant type
   `urn:ietf:params:oauth:grant-type:device_code`). The implementation PR confirms this with one manual live sign-in.
   Only if Google rejects the TV client there are the constants switched to the TV client's legacy
   `https://www.youtube.com/o/oauth2/*` (grant type `http://oauth.net/grant_type/device/1.0`), and this spec is
   updated. **Clarification:** any endpoint, including the fallback, must stay within the §3.3 auth-header
   allow-list; `www.youtube.com` matches `*.youtube.com` and `oauth2.googleapis.com` matches `*.googleapis.com`,
   so both are covered. Any other host requires a spec change first.
2. **Module split**: `:data:auth-api` + `:data:auth`, mirroring `youtube-api`, so `feature/*` depend only on
   contracts (plan §2 dependency rule).
3. **Account profile source**: `:data:auth` owns the single `account/accounts_list` call (names, avatars, duplicate
   detection at sign-in); `innertube` may later replace `InnerTubeAccountProfileSource` via DI. Failure falls back
   to an unnamed account (AC-13), so a YouTube format change does not block sign-in.
4. **What is persisted**: both refresh and access token (avoids a refresh on every cold start); the access token is
   short-lived and protected identically.
5. **Sign-out of the active account**: switch to guest, never silently to another identity; the user picks another
   account in settings.
6. **App wiring**: the auth implementation PR does not touch `app/*`; whichever of `auth`/`app-shells` merges
   second wires DI and the sign-in route.
7. **QR library and location**: ZXing behind `QrEncoder` in `:feature:auth`; move to `designsystem` when
   `remote-control` needs QR. **Clarification:** only `com.google.zxing:core` (pure Java) is used, in production
   and in tests — no `zxing:android-*` or `zxing:javase` artifacts and no AWT/ImageIO/`BufferedImage`. The encoder
   produces a ZXing `BitMatrix`, which is copied into `QrMatrix` and drawn with Compose `Canvas`
   (`QrCodeImage`). The AC-34 decode test feeds the matrix to the `core` reader through a small in-test
   `LuminanceSource`.
8. **Account limit**: 10 accounts (keeps the index within keyring limits, AC-16); configurable later.
9. **Feature strings location**: `:core:resources` (single place, covered by the existing ru/en parity test).
10. **"Open in browser"**: included on Phone/Desktop, hidden on TV.
