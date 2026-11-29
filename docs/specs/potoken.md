# Spec: potoken

Task `potoken` from [`telvy-plan.md`](../../telvy-plan.md) §7. Depends on `core-modules` (spec #3).
Status: **accepted** (decisions in §7). The implementation PR must reference the
acceptance-criteria IDs (`AC-n`) below in test names/KDoc and in its description.

## 1. Goal

Provide `:data:potoken`: a `PoTokenProvider` that obtains YouTube Proof-of-Origin tokens (PoTokens) by running
Google BotGuard in a **strictly isolated** browser engine, used **only** for BotGuard (plan §1, §3 item 7, §6):

| Platform | Runner | Isolation boundary |
|---|---|---|
| Android | System `android.webkit.WebView`, created in a private, non-exported `Service` running in the `:potoken` process with its own WebView data directory (`setDataDirectorySuffix("potoken")`) | separate app process + WebView renderer process |
| Desktop | JCEF (Chromium Embedded Framework) in windowless (off-screen) mode, inside a short-lived child process of the Telvy launcher with a throw-away CEF cache directory | separate child process + CEF renderer processes |

The token pipeline (identical on both platforms, `commonMain` code executed inside the isolated process):

1. Fetch a visitor ID (`visitorData`) for an anonymous session (if the caller has none).
2. Fetch a BotGuard challenge (`POST https://www.youtube.com/api/jnn/v1/Create`), and the interpreter script if the
   challenge only references it by URL.
3. Load a local wrapper page into the runner, inject the interpreter and program, run BotGuard, read back the
   BotGuard response.
4. Exchange the response for an integrity token (`POST https://www.youtube.com/api/jnn/v1/GenerateIT`).
5. Mint PoTokens in the runner for the requested identifiers: `visitorData` (session-bound token for streaming
   URLs) and each `videoId` (content-bound token for player requests).
6. Destroy the runner and wipe its profile; return tokens and their expiry to the app process.

All HTTP in steps 1, 2, 4 is done by Kotlin with a dedicated cookie-less client, so the runner itself needs **no
network access**. The app process caches tokens in memory until they expire.

PoTokens are an optional aid: the provider never throws and returns `AppResult.Failure` when BotGuard is unavailable,
so `youtube-newpipe` can continue without a token (NewPipeExtractor treats the provider as optional).

Package: `tv.telvy.data.potoken`, convention `telvy.kmp.library` (Android `minSdk 28`, Desktop JVM 21), `explicitApi()`.

## 2. Out of scope

- The NewPipeExtractor adapter (`org.schabi.newpipe.extractor.services.youtube.PoTokenProvider` → our
  `PoTokenProvider`) and the decision which InnerTube clients need tokens — task `youtube-newpipe`.
- Tokens for signed-in sessions (bound to `dataSyncId`) — not needed in MVP (authorized requests use the TV client);
  revisit in `innertube` if required.
- Koin wiring, `Application`/`main` process routing — task `app-shells` (this spec defines what they must call, §6).
- UI for the BotGuard on/off toggle — task `settings-feature` (this task only defines the setting key).
- n-param / signature deciphering — stays in NewPipeExtractor (Rhino with `ClassShutter`, plan §3.7).
- Persisting tokens to disk (tokens are in-memory only).
- SABR streaming.

## 3. Public interfaces

Signatures are normative for names and semantics; minor shape changes (extra default parameters, extension
helpers) are allowed if this spec is updated in the same PR. `internal` types are listed because ACs test them.

### 3.1 Contract in `:data:youtube-api` (authoritative, adopted verbatim by `youtube-newpipe`, see Q1)

```kotlin
package tv.telvy.data.youtube.api

public enum class PoTokenClient { Web, WebEmbedded }

public interface PoTokenProvider {
    /**
     * Tokens for an InnerTube player request of [videoId] made by [client].
     * Never throws (except CancellationException); Failure when BotGuard is disabled or unavailable.
     */
    public suspend fun poToken(videoId: VideoId, client: PoTokenClient = PoTokenClient.Web): AppResult<PoTokenResult>

    /** Drops all cached tokens, e.g. after HTTP 403 on a streaming URL that carried a token. */
    public suspend fun invalidate()
}

public data class PoTokenResult(
    /** Visitor ID the tokens are bound to; the caller must send the same value in its InnerTube context. */
    val visitorData: String,
    val playerRequestPoToken: PoToken,
    /** Session-bound token appended as `pot=` to streaming URLs. */
    val streamingDataPoToken: PoToken,
    val expiresAt: Instant,
) {
    /** Redacts visitorData and both tokens: "PoTokenResult(visitorData=[REDACTED], …, expiresAt=…)" (Q13). */
    override fun toString(): String
}

/** Base64url token; toString() is "[REDACTED]" so it cannot leak through logs or string templates. */
@JvmInline public value class PoToken(public val value: String) {
    override fun toString(): String = "[REDACTED]"
    public companion object { public fun parseOrNull(value: String): PoToken? }   // see AC-9
}

/** Used when BotGuard is unsupported/disabled; always Failure(AppError.Unknown("PoToken unavailable")). */
public object UnavailablePoTokenProvider : PoTokenProvider
```

### 3.2 `:data:potoken` — `commonMain`

```kotlin
package tv.telvy.data.potoken

public data class PoTokenConfig(
    val mintTimeout: Duration = 30.seconds,          // whole pipeline, incl. process/runner start
    val refreshMargin: Duration = 10.minutes,        // a token is "expired" at expiresAt - refreshMargin
    val maxTokenLifetime: Duration = 6.hours,        // upper bound regardless of server TTL
    val playerTokenCacheSize: Int = 64,              // LRU of content-bound tokens per visitorData
    val failureBackoff: Duration = 5.minutes,        // after 3 consecutive failures
    val runnerIdleTimeout: Duration = Duration.ZERO, // ZERO = destroy right after each mint (plan §3.7); see Q2
)

/** The app-process implementation of [PoTokenProvider]: settings gate, cache, single-flight, backoff. */
public class BotGuardPoTokenProvider(
    private val minter: PoTokenMinter,
    private val settings: Settings,
    private val clock: Clock,
    private val config: PoTokenConfig = PoTokenConfig(),
) : PoTokenProvider

/** Boundary to the isolated process. Platform implementations below; fakes in tests. */
public interface PoTokenMinter {
    public suspend fun mint(request: MintRequest): AppResult<MintResult>
    /** Kills the isolated process / runner if alive. Idempotent. */
    public suspend fun shutdown()
}
public data class MintRequest(
    val client: PoTokenClient,
    val visitorData: String?,          // null = isolated side fetches a fresh one
    val videoIds: List<VideoId>,       // 0..8 content-bound tokens to mint
)
public data class MintResult(
    val visitorData: String,
    val streamingDataPoToken: PoToken,
    val playerRequestPoTokens: Map<VideoId, PoToken>,
    val expiresAt: Instant,
)

public object PoTokenSettings {
    /** Default true. Name avoids "token" because core:settings rejects secret-looking key names. */
    public val BotGuardEnabled: SettingKey.BooleanKey   // name = "botguard_enabled"
}
// settings-feature §3.1: the key now lives in :core:settings; implement this as
// `PoTokenSettings.BotGuardEnabled = AppSettings.BotGuardEnabled` (one key object per name).
```

Internal pipeline types (run inside the isolated process; shapes may change, behaviour is fixed by ACs):

```kotlin
internal class BotGuardPipeline(http: BotGuardHttp, runnerFactory: () -> BotGuardRunner, clock: Clock, config: PoTokenConfig) {
    suspend fun mint(request: MintRequest): AppResult<MintResult>     // steps 1–6 of §1, runner always closed
}
/** Cookie-less Ktor client from core:network + HostAllowList; no Authorization, no HttpCookies plugin. */
internal class BotGuardHttp(client: HttpClient) {
    suspend fun visitorData(client: PoTokenClient): String
    suspend fun challenge(): BotGuardChallenge
    suspend fun interpreter(url: String): String                    // only https://www.google.com/js/th/…
    suspend fun integrityToken(botguardResponse: String): IntegrityToken
}
internal interface BotGuardRunner : AutoCloseable {
    suspend fun loadWrapper()                                          // local page, CSP, no network
    suspend fun runChallenge(challenge: BotGuardChallenge, interpreterJs: String): String   // BotGuard response
    suspend fun mint(integrityToken: IntegrityToken, identifiers: List<String>): Map<String, String>
}
/** Single source of truth for what the runner may load. */
internal object BotGuardUrlPolicy {
    const val WRAPPER_URL: String = "https://www.youtube.com/telvy-botguard/"   // served locally, never fetched
    fun isAllowedNavigation(url: String, isInitialWrapperLoad: Boolean): Boolean
    fun isAllowedSubresource(url: String): Boolean                    // empty allow-list by default, see Q9
}
/** JSON-string encoding for every value interpolated into JS (quotes, backslashes, </script>, U+2028/2029). */
internal object JsLiteral { fun string(value: String): String }
internal object ResultFormat { fun parse(raw: String, nonce: String): RunnerMessage? }   // strict schema, ≤ 64 KiB
```

`AppError` mapping (core:common `AppError` is sealed, so no new subtypes): HTTP/IO failures → `Network`/`Http`;
policy violations, malformed runner output, failed integrity checks → `Security`; disabled, unsupported platform,
missing/too-old WebView, JCEF init failure, timeout, backoff → `Unknown` with a fixed, non-secret message.

### 3.3 `androidMain`

```kotlin
package tv.telvy.data.potoken

/** Binds PoTokenService (same UID, explicit component) and exchanges Messenger messages with it. */
public class AndroidPoTokenMinter(context: Context, dispatchers: DispatcherProvider) : PoTokenMinter

public object PoTokenProcess {
    public const val PROCESS_SUFFIX: String = ":potoken"
    /** True inside the :potoken process (Application.getProcessName(), API 28). */
    public fun isCurrent(context: Context): Boolean
}

// internal:
//   class PoTokenService : Service       — declared in the module manifest:
//       <service android:name=".PoTokenService" android:exported="false" android:process=":potoken" />
//       (no intent-filter, no permission needed because it is not exported)
//   class WebViewBotGuardRunner : BotGuardRunner
//   class IsolatedWebViewClient : WebViewClient, class IsolatedWebChromeClient : WebChromeClient
//   object WebViewEnvironment { fun init(context: Context) }  — setDataDirectorySuffix + version gate
```

WebView configuration (all mandatory):

- `WebView.setDataDirectorySuffix("potoken")` before the first WebView use in the `:potoken` process; the main
  process never creates a WebView.
- Version gate: `WebViewCompat.getCurrentWebViewPackage()` major version ≥ `MIN_WEBVIEW_MAJOR` (Q7), otherwise
  `Failure(Unknown)`. Missing/disabled WebView (`AndroidRuntimeException`/`MissingWebViewPackageException`) → same.
- `WebSettings`: `javaScriptEnabled = true`; `allowFileAccess`, `allowContentAccess`,
  `allowFileAccessFromFileURLs`, `allowUniversalAccessFromFileURLs` = `false`; `domStorageEnabled = false` (Q8);
  `databaseEnabled = false`; `setGeolocationEnabled(false)`; `setSupportMultipleWindows(false)`;
  `javaScriptCanOpenWindowsAutomatically = false`; `mediaPlaybackRequiresUserGesture = true`;
  `blockNetworkImage = true`; `blockNetworkLoads = true` when the subresource allow-list is empty;
  `mixedContentMode = MIXED_CONTENT_NEVER_ALLOW`; `cacheMode = LOAD_NO_CACHE`; `safeBrowsingEnabled = true`.
- `CookieManager`: `setAcceptCookie(false)`, `setAcceptThirdPartyCookies(webView, false)`.
- `WebView.setWebContentsDebuggingEnabled(false)` in release builds.
- **No** `addJavascriptInterface`, `addWebMessageListener`, `createWebMessageChannel` or `postWebMessage`.
  Data goes into the page only via `evaluateJavascript` with `JsLiteral`-encoded values; results come back only as the
  return value of `evaluateJavascript` (polling a page-global state slot, because `evaluateJavascript` does not await
  promises) and are validated by `ResultFormat` with a per-run random nonce.
- `IsolatedWebViewClient`: `shouldOverrideUrlLoading` → always `true` (blocked; the wrapper is loaded via
  `loadDataWithBaseURL(WRAPPER_URL, html, …)`, which does not call it); `shouldInterceptRequest` → empty `403`
  response for anything `BotGuardUrlPolicy.isAllowedSubresource` rejects; `onRenderProcessGone` → `true`, run fails,
  WebView destroyed; SSL errors are never overridden (default cancel; detekt `ForbiddenSecurityApi`).
- `IsolatedWebChromeClient`: `onPermissionRequest` → `deny()`; `onGeolocationPermissionsShowPrompt` →
  `callback(origin, false, false)`; `onCreateWindow` → `false`; `onShowFileChooser` → `false`; JS dialogs
  (`onJsAlert/Confirm/Prompt/BeforeUnload`) → `result.cancel()`, `true`. `setDownloadListener` ignores downloads.
- The WebView is never attached to a window/activity (created with the Service context, laid out off-screen).
- After every run (success, failure, timeout or cancellation): `stopLoading`, `CookieManager.removeAllCookies`,
  `WebStorage.deleteAllData`, `clearCache(true)`, `clearHistory`, `destroy()`, then `stopSelf()` when idle.
- `PoTokenService` accepts messages only when `Message.sendingUid == Process.myUid()`; request/response bundles
  contain only primitives (`visitorData`, video IDs, tokens, expiry) and are size-checked.
- HTTP for the pipeline runs inside `:potoken` (so the large interpreter script never crosses Binder).

### 3.4 `desktopMain`

```kotlin
package tv.telvy.data.potoken

/** Starts the potoken host as a child process, talks a line-delimited JSON protocol over stdin/stdout. */
public class DesktopPoTokenMinter(launcher: HostProcessLauncher, dispatchers: DispatcherProvider, config: PoTokenConfig) : PoTokenMinter

public fun interface HostProcessLauncher { public fun start(): Process }
public object PoTokenHost {
    /** app/desktop main() must delegate to [main] when args[0] == ARG (see §6, Q3). */
    public const val ARG: String = "--telvy-potoken-host"
    public fun main(args: Array<String>)
    /** Launcher that re-executes the current Telvy executable/JVM with [ARG]. */
    public fun defaultLauncher(): HostProcessLauncher
}

// internal:
//   class JcefBotGuardRunner : BotGuardRunner        — windowless CefBrowser, never shown
//   class IsolatedCefRequestHandler : CefRequestHandlerAdapter, class LocalWrapperResourceHandler
//   class BotGuardQueryHandler : CefMessageRouterHandlerAdapter   — the only JS→Kotlin channel
//   object JcefNatives { fun verify(dir: Path): Boolean }        — SHA-256 manifest check
```

JCEF configuration (all mandatory):

- JCEF version pinned in the version catalog; natives come from pinned Maven artifacts covered by Gradle dependency
  verification (Q4). Before `CefApp` init, `JcefNatives.verify` checks SHA-256 of every native file against a manifest
  generated at build time; mismatch → no load, `Failure(Security)`. Natives are never downloaded at runtime.
- `CefSettings`: `windowless_rendering_enabled = true`; `cache_path` and `root_cache_path` = a fresh directory under
  the OS temp dir created with owner-only permissions, deleted when the host exits; `persist_session_cookies = false`;
  `remote_debugging_port = 0` (disabled); `log_severity = LOGSEVERITY_DISABLE` in release; no extensions/plugins
  (`--disable-extensions`, `--disable-plugins`); no PDF viewer; no proxy changes.
- `CefCookieManager` of the browser: all cookies rejected/deleted; the host process has its own profile, so nothing is
  shared with the app (which never uses JCEF).
- `IsolatedCefRequestHandler.onBeforeBrowse` → cancel unless `isAllowedNavigation(url, isInitialWrapperLoad)`;
  `getResourceRequestHandler` → serves `WRAPPER_URL` from memory (`LocalWrapperResourceHandler`, never hits the
  network) and cancels every request `isAllowedSubresource` rejects; `onCertificateError` → `false` (cancel);
  `onOpenURLFromTab` → `true` (cancel).
- `CefLifeSpanHandler.onBeforePopup` → `true` (block); `CefDownloadHandler` cancels; `CefPermissionHandler` /
  media access → deny; `CefJSDialogHandler` suppresses dialogs; `CefContextMenuHandler` clears the menu;
  `CefDialogHandler` (file chooser) cancels.
- The only JS→Kotlin channel is one `CefMessageRouter` (`cefQuery`) with `BotGuardQueryHandler`, which accepts
  **only** messages from the wrapper frame URL, carrying the per-run nonce, matching the `ResultFormat` schema, at
  most one terminal message per run; all others are answered with `failure` and ignored. No other routers or
  `CefJSHandler`s.
- Data is injected only with `CefBrowser.executeJavaScript` and `JsLiteral`-encoded values.
- Child-process protocol: one JSON object per line, ≤ 64 KiB per line; unknown fields or types → protocol error →
  child killed. The child exits when stdin closes; the parent kills it (`destroyForcibly`) on timeout, cancellation,
  after the run (or after `runnerIdleTimeout`), and on app exit (shutdown hook).
- The child never initialises Koin, SecureStorage, the database, settings or the auth stack; it receives no tokens,
  cookies or account data — only `MintRequest` fields.

## 4. Acceptance criteria

Each AC maps to at least one test named/annotated with its ID. "Host tests" = `commonTest`/`desktopTest`/Android
host (Robolectric) tests run by `./gradlew prePr`. "Manual" = instrumented/integration tests run on a real
device/OS, not part of `prePr` (Q6), with results stated in the implementation PR.

**Provider, cache, expiry (commonTest, fake minter, `FakeClock`)**
- AC-1 `poToken` returns `Success` with `visitorData`, both tokens and `expiresAt` from the minter's `MintResult`.
- AC-2 A second call for the same video before `expiresAt - refreshMargin` is served from cache with no new mint;
  a call for another video reuses the cached `visitorData`/streaming token and mints only the new content token.
- AC-3 At or after `expiresAt - refreshMargin` the cache entry is stale and a new mint is performed; `expiresAt` is
  never later than mint time + `maxTokenLifetime`, even if the server TTL is longer.
- AC-4 The player-token cache is LRU-bounded to `playerTokenCacheSize`; evicted videos trigger a new mint.
- AC-5 `invalidate()` clears all cached tokens; the next call mints again with a fresh `visitorData`.
- AC-6 Concurrent calls (10 coroutines, same or different videos) result in exactly one in-flight mint at a time
  (single-flight via `Mutex`); waiters receive the shared result.
- AC-7 Failures are not cached; after 3 consecutive failures calls return `Failure` without invoking the minter until
  `failureBackoff` elapses; a success resets the counter.
- AC-8 With `PoTokenSettings.BotGuardEnabled = false`, `poToken` returns `Failure` and the minter is never called;
  switching it off calls `minter.shutdown()` and clears the cache.
- AC-9 `PoToken.parseOrNull` accepts base64url (`[A-Za-z0-9_-]` with optional `=` padding, 16–512 chars) and rejects
  empty, oversized, whitespace, `+`/`/`, and non-ASCII input; a `MintResult` with an invalid token or `visitorData`
  (`[A-Za-z0-9_%=-]`, 8–256 chars) is turned into `Failure(Security)`.
- AC-10 Cancelling the caller cancels the mint and calls `minter.shutdown()`; `mintTimeout` expiry yields
  `Failure(Unknown)` and also shuts the minter down.
- AC-11 `UnavailablePoTokenProvider` always returns `Failure` and never throws.

**Pipeline and HTTP (commonTest/desktopTest, Ktor `MockEngine`, fake runner)**
- AC-12 `BotGuardPipeline` performs steps 1–6 of §1 in order against recorded fixtures of `visitor_id`, `Create`
  and `GenerateIT` responses and returns the runner's tokens; the runner is closed exactly once on success, on every
  failure branch, on timeout and on cancellation.
- AC-13 Malformed, truncated or oversized (> 2 MiB) `Create`/`GenerateIT`/interpreter responses yield
  `Failure` without starting/continuing the runner.
- AC-14 An interpreter URL is fetched only if it is `https://www.google.com/js/th/…` (exact host, port 443, no
  userinfo, normalised path); any other URL → `Failure(Security)` and no request is sent.
- AC-15 The BotGuard `HttpClient` only reaches `www.youtube.com` and `www.google.com` (`HostAllowList` rejects other
  hosts before the engine), never sends `Authorization`, and never sends a `Cookie` header — including after a
  response with `Set-Cookie`.
- AC-16 `JsLiteral.string` output, evaluated by a JS engine (Rhino in desktopTest), round-trips inputs containing
  `"`, `'`, `\`, newlines, `</script>`, `${`, U+2028/U+2029 and lone surrogates, and never terminates the literal early.
- AC-17 `ResultFormat.parse` accepts only the documented schema with the current run's nonce; it rejects wrong
  nonce, unknown fields, wrong types, extra terminal messages and payloads > 64 KiB.
- AC-18 During a full fake run with `Log.minLevel = Verbose` and network logging at `Headers`, the
  `RecordingLogSink` contains no token, `visitorData`, integrity token or BotGuard response value
  (`PoToken.toString()` is `[REDACTED]`; `PoTokenResult.toString()` redacts `visitorData` and both tokens, Q13 —
  covered in `:data:youtube-api` by youtube-newpipe AC-3).

**URL allow-list (commonTest — the single policy used by both runners)**
- AC-19 `isAllowedNavigation` is true only for the initial load of exactly `WRAPPER_URL`; it is false for any later
  navigation to it and for: `https://www.youtube.com/`, `https://example.com/`, `http://` variants, `javascript:`,
  `data:`, `blob:`, `file:`, `content:`, `intent:`, `about:blank`, `chrome://…`, `view-source:`.
- AC-20 `isAllowedSubresource` (with the default allow-list) rejects every URL, and with the optional
  `https://www.google.com/js/th/` prefix (Q9) rejects bypass attempts: `https://www.google.com.evil.com/js/th/x.js`,
  `https://evil.com/https://www.google.com/js/th/`, `https://user@www.google.com/js/th/x.js`,
  `https://www.google.com:8443/js/th/x.js`, `http://www.google.com/js/th/x.js`,
  `https://www.google.com/js/th/../../x`, `https://www.google.com/js/thx/x.js`, `https://WWW.GOOGLE.COM./js/th/x`
  and IDN/percent-encoded host variants.

**Android (Robolectric host tests unless marked Manual)**
- AC-21 `WebViewBotGuardRunner` creates its WebView with every `WebSettings`/`CookieManager` value listed in §3.3
  (asserted one by one).
- AC-22 No JavaScript interface or web-message channel is registered (`ShadowWebView` reports no
  `addJavascriptInterface` objects); detekt `ForbiddenSecurityApi` passes on the module (no
  `addJavascriptInterface`/`@JavascriptInterface`).
- AC-23 `IsolatedWebViewClient.shouldOverrideUrlLoading` returns `true` for every URL of AC-19 and AC-20 (incl. the
  wrapper URL and redirects); `shouldInterceptRequest` returns a blocking response for every URL rejected by
  `BotGuardUrlPolicy` and `null` only for allowed ones.
- AC-24 `IsolatedWebChromeClient` denies permission requests (camera, microphone, protected media, MIDI),
  geolocation, new windows and file choosers, and cancels JS dialogs; downloads are ignored.
- AC-25 After success, failure, timeout and cancellation the runner has called `removeAllCookies`,
  `WebStorage.deleteAllData`, `clearCache(true)` and `destroy()`; `onRenderProcessGone` fails the run without crashing.
- AC-26 `WebViewEnvironment.init` calls `setDataDirectorySuffix("potoken")` before any WebView is created and only
  in the `:potoken` process; a too-old or missing WebView yields `Failure(Unknown)` without creating a WebView.
- AC-27 The module's merged manifest declares `PoTokenService` with `exported="false"`, `process=":potoken"` and no
  intent-filter, and no other components.
- AC-28 `PoTokenService` ignores messages whose `sendingUid` differs from its own UID and rejects oversized or
  malformed bundles.
- AC-29 *Manual (`connectedAndroidTest`)*: in a real WebView, a page script that tries `location.href=`,
  `location.replace`, `window.open`, `<a target=_blank>` click, form submit, `<meta refresh>`, an `<iframe>` and
  `fetch`/XHR/`<img>`/`<script src>` to a non-allowed host, and `file:///` / `content://` loads results in no
  navigation (page URL unchanged), no outgoing request (verified via `shouldInterceptRequest` log and a local
  HTTPS test server receiving nothing), `document.cookie` stays empty, and no object other than standard browser
  globals is exposed to JS. Run on an API 28 emulator and the newest API.

**Desktop (desktopTest with test doubles, no native CEF, unless marked Manual)**
- AC-30 `IsolatedCefRequestHandler.onBeforeBrowse` cancels every URL of AC-19 except the initial wrapper load;
  `getResourceRequestHandler` serves `WRAPPER_URL` from memory without network and cancels all URLs of AC-20;
  `onCertificateError` cancels; `onOpenURLFromTab` cancels.
- AC-31 Popups, downloads, permission/media requests, file dialogs, JS dialogs and context menus are blocked by the
  respective handlers.
- AC-32 `BotGuardQueryHandler` accepts one valid terminal message per run from the wrapper frame and rejects
  (callback `failure`, no effect): wrong frame URL, wrong nonce, malformed JSON, oversized payload, second message.
- AC-33 The `CefSettings`/command-line built by the runner match §3.4 (windowless, fresh owner-only cache dir,
  no persisted cookies, remote debugging off, extensions/plugins off); the cache dir is deleted after the host exits.
- AC-34 `JcefNatives.verify` returns false if any file is missing, extra, or has a different SHA-256, and the runner
  then fails with `Failure(Security)` without calling `CefApp` init.
- AC-35 `DesktopPoTokenMinter` with a fake host process: valid exchange → `Success`; malformed line, line > 64 KiB,
  unknown field, early exit or timeout → `Failure`, and the child process is destroyed in every case; closing stdin
  makes the host exit.
- AC-36 *Manual (`:data:potoken:jcefIntegrationTest`, run on macOS, Windows and Linux)*: the same navigation and
  request-blocking scenarios as AC-29 in a real windowless JCEF browser, plus `cefQuery` is the only injected global
  and `document.cookie` stays empty.

**End-to-end and build**
- AC-37 *Manual (nightly live smoke test, plan §5)*: on Android and Desktop, a real mint against YouTube returns
  tokens that pass `PoToken.parseOrNull`, and a WEB-client player request for a public video with those tokens
  returns playable streams.
- AC-38 `./gradlew prePr` passes; every new artifact (incl. JCEF natives) is recorded in
  `gradle/verification-metadata.xml`.

## 5. Plan §3 security checklist

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | Yes | Kotlin HTTP uses `core:network` (HTTPS-only, TLS 1.2+, system trust) plus `HostAllowList` (AC-15); WebView mixed content never allowed, SSL errors never overridden, JCEF `onCertificateError` cancels (AC-21, AC-30). |
| 3.2 Tokens | Yes | PoTokens live only in memory (no disk); `PoToken` and `PoTokenResult` redact `toString()` (Q13); OAuth tokens/SecureStorage are never passed to the isolated process (§3.4). |
| 3.3 Auth header isolation | Yes | The BotGuard client is a separate `HttpClient` without the auth plugin and without cookies (AC-15). |
| 3.4 Backups | Yes | Nothing persisted; Android WebView profile is wiped after each run (AC-25) and lives in app-private storage excluded by `allowBackup=false`; JCEF cache in a temp dir deleted on exit (AC-33). |
| 3.5 Android components | Yes | Only `PoTokenService`, `exported=false`, own process, no intent-filter, same-UID check (AC-27, AC-28). |
| 3.6 Updates | No | — |
| 3.7 Remote JS | **Core** | Runner used only for BotGuard; no JS bridges — Android: no `addJavascriptInterface`/web-message APIs, results only via `evaluateJavascript` + strict format (AC-17, AC-22); Desktop: one `cefQuery` handler with frame/nonce/schema checks (AC-32). Navigation blocked except the local wrapper; subresources blocked (allow-list empty by default) (AC-19, AC-20, AC-23, AC-29, AC-30, AC-36). File/content access, geolocation, camera/mic, popups, downloads off (AC-21, AC-24, AC-31). Separate cookies/storage: Android `:potoken` process + `setDataDirectorySuffix`, cookies off and wiped; Desktop child process + throw-away cache path (AC-25, AC-26, AC-33). Never shown, destroyed after the token (AC-25, AC-35; Q2). Safe Browsing on, WebView version gate (AC-21, AC-26); JCEF pinned with SHA-256-verified natives (AC-34, AC-38). |
| 3.8 Logs | Yes | No token/visitorData/BotGuard data in logs (AC-18); JCEF/WebView console output is not forwarded to `Log`; CEF logging disabled in release. |
| 3.9 Privacy | Yes | User can disable BotGuard (`botguard_enabled`, AC-8); the isolated process gets no account data; anonymous `visitorData` only. |
| 3.10 Supply chain | Yes | JCEF + natives pinned and verified (AC-34, AC-38); Chromium CVEs tracked via Renovate/Dependabot updates of the JCEF artifact; `androidx.webkit` pinned. |
| 3.11 R8/debuggable | Partially | Consumer ProGuard rules keep only what JCEF/WebView clients need; WebView debugging off in release. |
| 3.12 DIAL/cast | No | — |

Residual risks (accepted by plan §6, recorded here): BotGuard is remote, obfuscated JS executed in a real browser
engine; JCEF does not enable the Chromium sandbox on every OS (Q12); JCEF adds ~100+ MB to Desktop packages; old
WebViews on Fire TV/boxes may fail the version gate (then no PoToken, graceful degradation).

## 6. Dependencies and impact on other modules

New catalog entries (latest stable at implementation time, recorded in the impl PR): `androidx.webkit:webkit`
(`WebViewCompat` version check), JCEF via `me.friwi:jcefmaven` with per-OS `jcef-natives-*` artifacts (Q4).
Existing: Ktor/OkHttp, kotlinx-serialization, coroutines, `core:*`; Rhino as a test-only dependency for AC-16.

Module graph:

```
data/potoken  → data/youtube-api (PoTokenProvider, PoTokenResult, PoToken)
              → core/common, core/model, core/network, core/settings
              (test) → core/testing
```

Impact:
- `settings.gradle.kts`: add `:data:potoken`; `data/youtube-api` must exist first (created by `youtube-newpipe`), or
  this task creates the minimal file with the §3.1 contract if it merges first (Q1).
- `data/youtube-api`: hosts the §3.1 types. `youtube-newpipe` adapts them to NewPipeExtractor's
  `PoTokenProvider` (blocking call on the extractor's IO thread, `null` on `Failure`), sends the returned
  `visitorData` in its InnerTube context, and calls `invalidate()` on HTTP 403 for a `pot`-carrying URL.
- `app-shells`:
  - Android `Application.onCreate`: if `PoTokenProcess.isCurrent(this)`, return after minimal init (no Koin graph,
    no Crashlytics, no SecureStorage/DB/auth). Binds `AndroidPoTokenMinter` + `BotGuardPoTokenProvider` in DI.
  - Desktop `main(args)`: if `args.firstOrNull() == PoTokenHost.ARG`, call `PoTokenHost.main(args)` and return before
    any app initialisation. Packaging (task `packaging`) must include the current OS JCEF natives and the generated
    SHA-256 manifest.
  - If the platform is unsupported or JCEF natives are absent, bind `UnavailablePoTokenProvider`.
- `settings-feature`: shows the `botguard_enabled` toggle under privacy.
- `core:network`: no change (the host allow-list plugin lives in `data/potoken`; `auth`/`innertube` build their own).
- detekt: existing `ForbiddenSecurityApi` already forbids `addJavascriptInterface`/`@JavascriptInterface`/
  `onReceivedSslError`; this task adds `addWebMessageListener`, `createWebMessageChannel`, `postWebMessage` to it.

## 7. Resolved decisions

All proposals below were accepted by the coordinator on behalf of the user. References `Qn` elsewhere in this spec
point to item n.

1. **`PoTokenProvider` signature and ownership** (alignment with the parallel `youtube-newpipe` spec).
   *Decision*: the interface and value types live in `:data:youtube-api` exactly as in §3.1 (`suspend`, `AppResult`,
   one call returns both tokens + `visitorData`, mirroring NewPipe's `PoTokenResult`; `PoTokenClient` covers WEB and
   WEB_EMBEDDED; `invalidate()`). This contract is authoritative; `youtube-newpipe` adopts it verbatim.
2. **Runner lifetime vs. latency**. Plan §3.7 says the runner is destroyed after obtaining the token, but each new
   video needs a content-bound token, i.e. a full BotGuard run (≈1–4 s; process start included).
   *Decision*: keep the plan literally — `runnerIdleTimeout = 0` (destroy after every mint), batch all known
   identifiers into one run, and cache the session token. If the live smoke test (AC-37) shows unacceptable start-up
   latency, a **follow-up** may propose an idle keep-alive of ≤ 30 s (still invisible, same isolation); that is a
   plan change and requires explicit user approval. It is not part of this task.
3. **Desktop process isolation**. *Decision*: run JCEF in a child process started by re-executing the Telvy launcher
   with `--telvy-potoken-host` (works with jpackage, which strips `bin/java`), because `CefApp` cannot be
   re-initialised in one JVM, so "destroy after use" and a throw-away profile need a fresh process. Alternative
   (rejected): in-process JCEF with a persistent `CefApp`.
4. **JCEF distribution**. *Decision*: `me.friwi:jcefmaven` with natives as pinned Maven artifacts (covered by Gradle
   dependency verification), runtime download disabled, plus the SHA-256 manifest check (AC-34). Alternative: switch
   the Desktop runtime to JetBrains Runtime with bundled JCEF — affects the whole app's packaging, so not chosen.
5. **Source of `visitorData`**. *Decision*: the isolated pipeline fetches it itself (`/youtubei/v1/visitor_id`
   through the BotGuard client) and returns it in `PoTokenResult`, so `potoken` does not depend on NewPipeExtractor
   and the token/visitor binding is guaranteed. Alternative: `youtube-newpipe` passes its own `visitorData` in.
6. **Real-engine tests outside `prePr`**. `prePr` has no emulator and may lack a display/JCEF natives.
   *Decision*: AC-29 (`connectedAndroidTest`) and AC-36 (`jcefIntegrationTest`) are manual and their results are
   reported in the implementation PR (like OS-dependent checks in plan §8); all policy/handler logic is covered by
   host tests in `prePr` (AC-19…AC-35).
7. **Minimum WebView version**. *Decision*: Chromium major ≥ 90 (2021); below that, no PoToken (graceful
   `Failure`). Adjust after the live test on Fire TV OS 7.
8. **DOM storage**. *Decision*: disabled; if BotGuard requires `localStorage`, enable it only inside the isolated
   profile (it is wiped after each run) and update §3.3.
9. **Subresource allow-list**. *Decision*: empty by default (Kotlin fetches the interpreter). The only pre-approved
   addition, if the live test proves BotGuard needs it, is the prefix `https://www.google.com/js/th/`; anything else
   needs a spec change.
10. **Toggle default**. *Decision*: `botguard_enabled = true` (playback reliability), switchable in privacy
    settings; on `foss` the same default.
11. **Signed-in tokens** (bound to `dataSyncId`). *Decision*: out of scope for MVP; anonymous `visitorData` only.
12. **JCEF without Chromium sandbox** on some OSes. *Decision*: accept as residual risk (mitigated by no network, no
    bridges, child process, short lifetime, wiped profile); never add `--no-sandbox` ourselves where the sandbox is
    available; revisit when JCEF supports it on all OSes.
13. **`PoTokenResult.toString()` redacts `visitorData`** (review finding on the `youtube-newpipe` implementation PR,
    which owns the contract types in `:data:youtube-api`). The data-class `toString()` would print `visitorData`,
    which `core-modules` treats as sensitive (`X-Goog-Visitor-Id`). *Decision*: the `youtube-newpipe` implementation
    PR overrides `toString()` to `PoTokenResult(visitorData=[REDACTED], playerRequestPoToken=[REDACTED],
    streamingDataPoToken=[REDACTED], expiresAt=<instant>)`, tested by youtube-newpipe AC-3; `equals`/`hashCode`/`copy`
    stay data-class generated. This supersedes youtube-newpipe §7 decision 12 ("the `potoken` PR overrides it").
