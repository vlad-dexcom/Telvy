# Spec: core-modules

Task `core-modules` from [`telvy-plan.md`](../../telvy-plan.md) §7. Depends on `repo-setup` (#1).
Status: **accepted** (decisions in §7). The implementation PR must reference the acceptance-criteria IDs (`AC-n`) below in test
names/KDoc and in its description.

## 1. Goal

Provide the foundation modules every `data/*`, `player/*` and `feature/*` module builds on, with the §3 security
requirements enforced in code and covered by tests:

| Module | Purpose |
|---|---|
| `:core:common` | `AppResult`/`AppError` model, `DispatcherProvider`, clock, logger that always redacts secrets |
| `:core:model` | Domain models (`Video`, `Channel`, `Playlist`, `StreamInfo`, `Segment`, `Account`, …) and validated IDs |
| `:core:network` | Ktor `HttpClient` factory: HTTPS-only, TLS 1.2+, system trust store, timeouts, retries, redacting logger |
| `:core:security` | `SecureStorage` (expect/actual: Android Keystore AES-GCM, Desktop OS keyring, refusal fallback), `Crypto` (AES-GCM, Ed25519 verify, SHA-256), `Secret` wrapper |
| `:core:settings` | Non-secret settings on DataStore Preferences (KMP), with a guard against secret-looking keys |
| `:core:database` | SQLDelight database: watch history, search history, playback queue, SponsorBlock category settings |
| `:core:testing` | Fakes, fixtures and coroutine helpers for tests of other modules |

It also fixes the PR #1 review finding: the detekt `ForbiddenImport` rule for custom `TrustManager`/`HostnameVerifier`
misses star imports and fully-qualified usages. It is replaced by a custom detekt rule (see §3 and AC-30…AC-33).

All modules use the `telvy.kmp.library` convention (targets: Android `minSdk 28`, Desktop JVM 21), `explicitApi()`,
and package `tv.telvy.core.<module>`.

## 2. Out of scope

- Authorization-header plugin and the Google host allow-list (§3.3) — tasks `auth` / `innertube`. `core:network` only
  guarantees that it adds **no** auth headers itself.
- OAuth token model, refresh and multi-account logic — task `auth` (it will store tokens via `SecureStorage`).
- Update-manifest parsing and the full updater verification chain (§3.6) — task `updater`. This task only provides
  the `Crypto.ed25519Verify`/`sha256` primitives.
- Encrypted settings export (Argon2/PBKDF2 + AES-GCM, §3.4) — task `settings-feature`.
- DI wiring (Koin modules) and app-level initialisation — task `app-shells`.
- `designsystem`, `resources`, `navigation` modules.
- Android manifest/backup rules (already in `app/android` from #1).

## 3. Public interfaces

Signatures are normative for names and semantics; minor shape changes (extra default parameters, extension helpers)
are allowed if this spec is updated in the same PR.

### 3.1 `:core:common`

```kotlin
package tv.telvy.core.common

// Result model
public sealed interface AppError {
    public val message: String
    public data class Network(override val message: String, val cause: Throwable? = null) : AppError
    public data class Http(val status: Int, override val message: String) : AppError
    public data class Security(override val message: String, val cause: Throwable? = null) : AppError
    public data class Storage(override val message: String, val cause: Throwable? = null) : AppError
    public data class Unknown(override val message: String, val cause: Throwable? = null) : AppError
    // Added by player-api PR for youtube-newpipe (its spec §3.1):
    public data class Unavailable(val reason: UnavailableReason, override val message: String) : AppError
    public data class Parsing(override val message: String, val cause: Throwable? = null) : AppError
    // Added by the innertube implementation PR (innertube spec §3.1): "show the sign-in prompt".
    public data class AuthRequired(val reason: AuthRequiredReason, override val message: String) : AppError
}
public enum class UnavailableReason {
    NotFound, Private, AgeRestricted, GeoRestricted, Paid, AccountTerminated, BotCheck, Unsupported,
    AgeVerificationRequired, // signed-in-streams §3.7: the signed-in account isn't age-verified on YouTube
    AgeRestrictedSignedOut,  // signed-in-streams §3.7: a guest opened an age-restricted video
}
public enum class AuthRequiredReason { NotSignedIn, ReauthRequired, SecureStorageUnavailable }

public sealed interface AppResult<out T> {
    public data class Success<out T>(val value: T) : AppResult<T>
    public data class Failure(val error: AppError) : AppResult<Nothing>
}
public inline fun <T, R> AppResult<T>.map(transform: (T) -> R): AppResult<R>
public inline fun <T, R> AppResult<T>.flatMap(transform: (T) -> AppResult<R>): AppResult<R>
public fun <T> AppResult<T>.getOrNull(): T?
/** Runs [block]; CancellationException is rethrown, other throwables become Failure(mapError(it)). */
public suspend inline fun <T> appResultOf(
    noinline mapError: (Throwable) -> AppError = { AppError.Unknown(it.message.orEmpty(), it) },
    crossinline block: suspend () -> T,
): AppResult<T>

// Coroutines
public interface DispatcherProvider {
    public val main: CoroutineDispatcher
    public val io: CoroutineDispatcher
    public val default: CoroutineDispatcher
}
public object DefaultDispatcherProvider : DispatcherProvider

// Time: kotlin.time.Clock is used directly (Clock.System in prod, a fake in :core:testing).

// Logging
public enum class LogLevel { Verbose, Debug, Info, Warn, Error }
public fun interface LogSink { public fun write(level: LogLevel, tag: String, message: String, throwable: Throwable?) }
public object Log {
    /** Defaults to Warn (release); app shells lower it for debug builds. */
    public var minLevel: LogLevel
    public var sink: LogSink                  // platform default: android.util.Log / stderr
    public fun d(tag: String, message: () -> String)
    public fun i(tag: String, message: () -> String)
    public fun w(tag: String, throwable: Throwable? = null, message: () -> String)
    public fun e(tag: String, throwable: Throwable? = null, message: () -> String)
}

// Redaction (used by Log and by the network logger; every message passes through it)
public object Redactor {
    public const val MASK: String = "[REDACTED]"
    /** Masks secrets in free text: auth/cookie headers, sensitive query params, JSON fields, bearer tokens. */
    public fun redact(text: String): String
    public fun isSensitiveHeader(name: String): Boolean
}

// jvmCommonMain (added by crash-reporting): public entry point to the redaction Log applies to throwables. Returns a
// copy (stack traces, cause chain and suppressed kept, cycles cut) whose messages are redacted; each copy's
// toString() is "<original class name>" or "<original class name>: <redacted message>". Used by CrashSanitizer.
public fun Redactor.redact(throwable: Throwable): Throwable
```

// Desktop only (desktopMain): per-OS location of non-secret app data (settings, database).
public object AppDirectories {
    /** Not created by this call. macOS ~/Library/Application Support/Telvy, Windows %APPDATA%\Telvy,
     *  Linux/other ${XDG_CONFIG_HOME:-~/.config}/telvy (a relative XDG_CONFIG_HOME is ignored, per the XDG spec). */
    public val dataDir: java.nio.file.Path
    /** Not created by this call. macOS ~/Library/Caches/Telvy, Windows %LOCALAPPDATA%\Telvy\Cache (relative ignored),
     *  Linux/other ${XDG_CACHE_HOME:-~/.cache}/telvy (a relative XDG_CACHE_HOME is ignored). Added by
     *  features-public PR-A for the image disk cache: disposable data must not live next to settings/database. */
    public val cacheDir: java.nio.file.Path
    /** Added by crash-reporting; not created by this call. macOS ~/Library/Logs/Telvy, Windows
     *  %LOCALAPPDATA%\Telvy\logs (fallback ~/AppData/Local/Telvy/logs; relative ignored), Linux/other
     *  ${XDG_STATE_HOME:-~/.local/state}/telvy/logs (a relative XDG_STATE_HOME is ignored). */
    public val logDir: java.nio.file.Path
}
```

A throwable passed to `Log.w`/`Log.e` reaches the sink as a copy whose message, cause chain and suppressed exceptions
are redacted (original class name and stack trace preserved), because exception messages often carry URLs.

Redacted items: headers `Authorization`, `Proxy-Authorization`, `Cookie`, `Set-Cookie`, `X-Goog-Visitor-Id`;
query parameters and JSON/form fields `access_token`, `refresh_token`, `id_token`, `client_secret`, `device_code`,
`code`, `sig`, `signature`, `lsig`, `pot`, `key`; `Bearer <token>` anywhere in text. Parameters are also found
after the encoded separators YouTube and nested URLs use (`\u0026`, `%26`, `\u003F`, `%3F`, with `=` as `%3D` or
`\u003d`); JSON fields are masked when the closing quote is missing (truncated excerpts), inside escaped nested JSON
(`{\"refresh_token\":\"…\"}`), and for the sensitive header names used as JSON keys (`{"Cookie": "…"}`).

### 3.2 `:core:model`

```kotlin
package tv.telvy.core.model

@JvmInline public value class VideoId(public val value: String)      // validated: [A-Za-z0-9_-]{11}
@JvmInline public value class ChannelId(public val value: String)    // validated: UC[A-Za-z0-9_-]{22}
@JvmInline public value class PlaylistId(public val value: String)   // validated: [A-Za-z0-9_-]{2,64}

public data class Thumbnail(val url: String, val width: Int, val height: Int)
public data class Video(
    val id: VideoId, val title: String, val channel: ChannelRef, val duration: Duration?,
    val viewCount: Long?, val publishedAt: Instant?, val thumbnails: List<Thumbnail>, val isLive: Boolean,
)
public data class ChannelRef(val id: ChannelId, val name: String)
public data class Channel(val id: ChannelId, val name: String, val avatar: List<Thumbnail>, val subscriberCount: Long?)
public data class Playlist(
    val id: PlaylistId, val title: String, val owner: ChannelRef?, val videoCount: Int?,
    val thumbnails: List<Thumbnail> = emptyList(),   // youtube-newpipe §3.1
)
public enum class VideoCodec { AV1, VP9, H264 }
public data class VideoStream(
    val url: String, val codec: VideoCodec, val width: Int, val height: Int,
    val fps: Int,                                   // integer metadata (M6); precise rate comes from the engine
    val bitrate: Long, val isHdr: Boolean,
    val mimeType: String,                           // M2
    val itag: Int? = null, val initRange: LongRange? = null, val indexRange: LongRange? = null,
    val contentLength: Long? = null,                // M2
)
public enum class AudioTrackType { Original, Dubbed, Descriptive, Secondary }   // youtube-newpipe §3.1
public data class AudioStream(
    val url: String, val codecName: String, val bitrate: Long, val language: String?, val isDefault: Boolean,
    val mimeType: String,                           // M2
    val trackId: String? = null, val displayName: String? = null,               // M1
    val itag: Int? = null, val initRange: LongRange? = null, val indexRange: LongRange? = null,
    val contentLength: Long? = null,                // M2
    val trackType: AudioTrackType? = null,          // youtube-newpipe §3.1
)
/** [url] points to WebVTT (`fmt=vtt`) (M4). */
public data class SubtitleTrack(val url: String, val language: String, val isAutoGenerated: Boolean)
/** Data-class semantics (equals/hashCode/copy/toString, no componentN); lists and the map are defensive copies. */
public class StreamInfo(
    val videoId: VideoId, val video: List<VideoStream>, val audio: List<AudioStream>,
    val subtitles: List<SubtitleTrack>, val hlsUrl: String?, val dashUrl: String?,
    val expiresAt: Instant? = null,                 // M3
    val requestHeaders: Map<String, String> = emptyMap(),   // youtube-newpipe §3.1 / §7 decision 13
    val isLive: Boolean = false, val duration: Duration? = null,   // youtube-newpipe §3.1
)
public enum class SegmentCategory { Sponsor, SelfPromo, Interaction, Intro, Outro, Preview, MusicOfftopic, Filler }
public data class Segment(val start: Duration, val end: Duration, val category: SegmentCategory)
/** No tokens here: credentials live only in SecureStorage, keyed by [id]. */
public data class Account(val id: String, val displayName: String, val email: String?, val avatar: List<Thumbnail>)
```

`Duration`/`Instant` are `kotlin.time`. ID constructors throw `IllegalArgumentException` on invalid input;
`VideoId.parseOrNull(String)` (and equivalents) return `null` instead.

Stream-model additions M1–M6 come from [`player-api.md`](player-api.md) §6.2 (adopted verbatim by
[`youtube-newpipe.md`](youtube-newpipe.md) §3.1) and were added by the `player-api` implementation PR, together with
`StreamInfo.requestHeaders` and the `AppError.Unavailable`/`AppError.Parsing` variants from youtube-newpipe §3.1:

- `toString()` of `VideoStream`/`AudioStream`/`SubtitleTrack`/`StreamInfo` prints `[URL]` instead of `url`/`hlsUrl`/
  `dashUrl` (M5) and only the header names of `requestHeaders`, because stream URLs carry `sig`/`n`/`pot`/`ip`.
- `StreamInfo.requestHeaders`: keys limited to `User-Agent`, `Referer`, `Origin` (case-insensitive), values without
  CR/LF; any other key (`Authorization`, `Cookie`, …) makes the constructor throw `IllegalArgumentException`.
  `StreamInfo` is a regular class with data-class semantics (`equals`/`hashCode`/`copy`, redacting `toString`; no
  `componentN`) because it stores defensive copies of `video`/`audio`/`subtitles`/`requestHeaders`: a data class
  would keep the caller's (possibly mutable) collections, so validated headers could be changed afterwards. Player
  engines send them only to the host of the stream URL they belong to (player-api spec AC-38).
- `mimeType` (M2) has no default because every stream must be describable in a DASH manifest; the other M1–M3 fields
  default to `null` so call sites stay additive.
- The other youtube-newpipe §3.1 additions (`AudioTrackType`, `AudioStream.trackType`, `StreamInfo.isLive`/`duration`,
  `Playlist.thumbnails`) were added by the `youtube-newpipe` implementation PR, all defaulted. `StreamInfo.isLive` and
  `duration` are constructor parameters after `requestHeaders` (so existing positional calls compile) and take part
  in the hand-written `equals`/`hashCode`/`copy`/`toString`.

### 3.3 `:core:network`

```kotlin
package tv.telvy.core.network

public data class NetworkConfig(
    val userAgent: String,
    val connectTimeout: Duration = 15.seconds,
    val requestTimeout: Duration = 30.seconds,
    val socketTimeout: Duration = 30.seconds,
    val maxRetries: Int = 2,                       // see "Retries" below

    val logLevel: HttpLogLevel = HttpLogLevel.None,
)
public enum class HttpLogLevel { None, Info, Headers }   // bodies are never logged

/** Production client: OkHttp engine on Android and Desktop. */
public fun createHttpClient(config: NetworkConfig, block: HttpClientConfig<*>.() -> Unit = {}): HttpClient
/** Same plugins on a supplied engine (tests use MockEngine). */
public fun createHttpClient(engine: HttpClientEngine, config: NetworkConfig, block: HttpClientConfig<*>.() -> Unit = {}): HttpClient

/** Ktor plugin installed by both factories; rejects any request (incl. redirects) whose scheme is not https. */
public val HttpsOnly: ClientPlugin<Unit>
public class CleartextRequestException(url: String) : IOException   // message contains the redacted URL

/** Marks a non-idempotent request (e.g. a read-only InnerTube POST /browse) as safe to retry automatically. */
public fun HttpRequestBuilder.retryNonIdempotent()

// jvmCommonMain — added by player-media3 (its spec §3.6, §7 decision 2); OkHttp is an `api` dependency there.
/** OkHttp client for player engines: the same TLS/redirect/retry policy as the engine client, nothing else. */
public fun createMediaOkHttpClient(): okhttp3.OkHttpClient
```

Engine configuration (both platforms): `connectionSpecs = [ConnectionSpec.RESTRICTED_TLS or MODERN_TLS limited to
TLS 1.2/1.3]` (no `CLEARTEXT`), system default `SSLSocketFactory`/`TrustManager`/`HostnameVerifier` (never
overridden), OkHttp `retryOnConnectionFailure(false)` (applied after Ktor's default engine `config`, which turns it
on; otherwise OkHttp would silently replay POSTs and bypass the retry policy below), OkHttp redirect following disabled (Ktor `HttpRedirect` with `allowHttpsDowngrade = false`).
`createMediaOkHttpClient()` is built from the same private `applyTelvyPolicy()` (connection specs, no OkHttp
redirects, no connection-failure retries) and additionally sets `Authenticator.NONE` (also for the proxy),
`CookieJar.NO_COOKIES` and no cache, with no interceptors; it has no Ktor plugins, so its caller must follow and
re-validate redirects itself (player-media3 `StreamDataSource`, https-only per hop).
Retries: on `IOException` (incl. timeouts) and 5xx, up to `maxRetries`, exponential backoff — only for idempotent
methods (GET, HEAD, OPTIONS, PUT, DELETE, TRACE) or requests marked with `retryNonIdempotent()`, so likes, subscribe
and OAuth token/device-code polling are never repeated implicitly. `CleartextRequestException` is never retried.
`NetworkConfig` rejects negative `maxRetries` and non-positive timeouts.

Installed plugins: `HttpsOnly`, `UserAgent` (`NetworkConfig.userAgent`), `HttpTimeout`, `HttpRequestRetry`, `HttpRedirect`, `ContentNegotiation`
(kotlinx.serialization JSON, `ignoreUnknownKeys = true`), `Logging` (via `Redactor` + `Log`, sensitive headers
sanitized). No `Authorization` header is ever added by `core:network`.

### 3.4 `:core:security`

```kotlin
package tv.telvy.core.security

public interface SecureStorage {
    /** All methods throw SecureStorageUnavailableException if no secure backend exists — never a plaintext fallback. */
    public suspend fun put(key: String, value: ByteArray)
    public suspend fun get(key: String): ByteArray?
    public suspend fun remove(key: String)
    public suspend fun isAvailable(): Boolean
}
public suspend fun SecureStorage.putString(key: String, value: String)
public suspend fun SecureStorage.getString(key: String): String?
public class SecureStorageUnavailableException(message: String, cause: Throwable? = null) : Exception
public class SecureStorageCorruptedException(message: String, cause: Throwable? = null) : Exception

/** Platform implementation; constructors differ per platform. */
public expect class PlatformSecureStorage : SecureStorage
// androidMain: public actual class PlatformSecureStorage(context: Context) : SecureStorage
// desktopMain: public actual class PlatformSecureStorage(serviceName: String = "tv.telvy.desktop") : SecureStorage

public object Crypto {
    public const val AES_KEY_BYTES: Int = 32
    public fun randomBytes(size: Int): ByteArray                       // SecureRandom
    /** Returns version(1) || iv(12) || ciphertext+tag(16). Fresh random IV per call. */
    public fun aesGcmEncrypt(key: ByteArray, plaintext: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray
    /** Throws CryptoException on wrong key, tampered data, wrong AAD or malformed input. */
    public fun aesGcmDecrypt(key: ByteArray, data: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray
    /** RFC 8032 Ed25519; returns false (never throws) for bad lengths, non-canonical or invalid signatures. */
    public fun ed25519Verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean
    public fun sha256(data: ByteArray): ByteArray
    /** Added by settings-feature §3.2: Argon2id (BouncyCastle, v0x13) within Argon2Params.isAllowed, else throws. */
    public fun argon2id(password: CharArray, salt: ByteArray, params: Argon2Params, outputBytes: Int = 32): ByteArray
}
public class CryptoException(message: String, cause: Throwable? = null) : Exception

/** Wrapper for secret strings: toString() is "[REDACTED]", so it cannot leak via logs/string templates. */
@JvmInline public value class Secret(public val value: String) { override fun toString(): String = "[REDACTED]" }
```

Implementation:
- **Android**: AES-256-GCM key in `AndroidKeyStore` (`setIsStrongBoxBacked(true)` when
  `FEATURE_STRONGBOX_KEYSTORE`, falling back to TEE on `StrongBoxUnavailableException`), non-exportable,
  `setRandomizedEncryptionRequired(true)`. One encrypted file per key in `Context.noBackupFilesDir/secure_storage/`
  (file name = hex SHA-256 of the key; AAD = key name; atomic write via temp file + `fsync` + rename). Keystore
  failure — key provider errors, any `GeneralSecurityException`, `ProviderException` or `IllegalStateException` from
  the cipher — → `SecureStorageUnavailableException`; only a failed GCM tag check (`AEADBadTagException`) or a
  malformed file → `SecureStorageCorruptedException`, so a transient Keystore error is never mistaken for tampering.
- **Desktop**: `java-keyring` (macOS Keychain, Windows Credential Manager, Linux Secret Service); value stored
  Base64-encoded under (`serviceName`, key). `BackendNotSupportedException` or any backend error →
  `SecureStorageUnavailableException`. Nothing is written to disk by Telvy. Windows Credential Manager limits a
  blob to 2560 bytes (UTF-16), so the encoded value is split into entries of at most 1200 Base64 characters: the
  head entry `key` holds `v1:<slot>:<count>:<chunk0>`, further chunks live under `key#<slot>#<i>` with two fixed
  slots `a`/`b`. A write fills the inactive slot, switches the head (the commit point), then best-effort deletes the
  other slot's chunks — a cleanup failure is logged and never fails a committed `put`. Entry names are deterministic,
  so `remove` deletes the head and every possible chunk of both slots, and throws
  `SecureStorageUnavailableException` if any of them could not be deleted (erase is never silently partial). The same layout is used on every OS. Values above 16 KiB are rejected with `IllegalArgumentException`;
  a missing chunk or malformed head → `SecureStorageCorruptedException`. java-keyring reports "not found" only via
  exception messages; the adapter recognises the exact messages of 1.0.4 and treats anything else as a failure.
- **Crypto**: `javax.crypto` AES/GCM/NoPadding; Ed25519 via BouncyCastle lightweight API
  (`org.bouncycastle.math.ec.rfc8032.Ed25519`) on both platforms, because Android < 33 has no platform Ed25519.
  JVM code shared by Android and Desktop lives in a `jvmCommon` intermediate source set.

### 3.5 `:core:settings`

```kotlin
package tv.telvy.core.settings

public sealed class SettingKey<T>(public val name: String, public val default: T) {
    public class BooleanKey(name: String, default: Boolean) : SettingKey<Boolean>
    public class IntKey(name: String, default: Int) : SettingKey<Int>
    public class FloatKey(name: String, default: Float) : SettingKey<Float>
    public class StringKey(name: String, default: String) : SettingKey<String>
}
// Constructors throw IllegalArgumentException for blank names and names that look secret: containing token, secret,
// password, cookie or credential, or having an `auth`/`oauth` word segment (case-insensitive; segments split on
// non-alphanumerics, camelCase and letter/digit boundaries) — so `authState`/`oauth_code`/`oauth2_state` are
// rejected but `show_author` is allowed.

public interface Settings {
    public fun <T> observe(key: SettingKey<T>): Flow<T>
    public suspend fun <T> get(key: SettingKey<T>): T
    public suspend fun <T> set(key: SettingKey<T>, value: T)
    public suspend fun reset(key: SettingKey<*>)
    /** Added by settings-feature §3.1: all changes in one atomic write (DataStoreSettings: one DataStore edit). */
    public suspend fun edit(block: SettingsEditor.() -> Unit)
}
public class DataStoreSettings(dataStore: DataStore<Preferences>) : Settings
public fun createSettingsDataStore(path: okio.Path, scope: CoroutineScope): DataStore<Preferences>

public object AppSettings {       // initial known keys; features add more
    // third-party §3.7 (defaults decided in third-party §7 decision 1):
    public val SponsorBlockEnabled: SettingKey.BooleanKey       // "sponsorblock_enabled", true
    public val SponsorBlockSendViews: SettingKey.BooleanKey     // "sponsorblock_send_views", false
    public val ReturnDislikeEnabled: SettingKey.BooleanKey      // "return_dislike_enabled", false
    public val DeArrowEnabled: SettingKey.BooleanKey            // "dearrow_enabled", false
    public val DeArrowThumbnailsEnabled: SettingKey.BooleanKey  // "dearrow_thumbnails_enabled", false
    public val PlaybackSpeed: SettingKey.FloatKey
    public val PreferredCodec: SettingKey.StringKey
    // features-public §3.3:
    public val SearchSuggestionsEnabled: SettingKey.BooleanKey  // "search_suggestions_enabled", true
    public val SearchHistoryEnabled: SettingKey.BooleanKey      // "search_history_enabled", true
    public val PreferredMaxHeight: SettingKey.IntKey            // "preferred_max_height", 0 (= no cap)
    public val PreferredAudioLanguage: SettingKey.StringKey     // "preferred_audio_language", "" (= track default)
    public val SubtitleLanguage: SettingKey.StringKey           // "subtitle_language", "" (= off)
    public val AfrEnabled: SettingKey.BooleanKey                // "afr_enabled", false
    public val AfrPauseMs: SettingKey.IntKey                    // "afr_pause_ms", 0
    public val AutoplayNext: SettingKey.BooleanKey              // "autoplay_next", true
    // library §3.2 (the settings screen only renders the toggle):
    public val RecordWatchHistory: SettingKey.BooleanKey        // "record_watch_history", true
}
```

File location: Android `filesDir/datastore/telvy.preferences_pb`; Desktop the per-OS app data dir
(`~/Library/Application Support/Telvy`, `%APPDATA%\Telvy`, `${XDG_CONFIG_HOME:-~/.config}/telvy`) from
`core:common` `desktopMain` `AppDirectories`.

### 3.6 `:core:database`

```kotlin
package tv.telvy.core.database

// Generated by SQLDelight: TelvyDatabase with queries for
//   watch_history(owner, video_id, title, channel_id, channel_name, position_ms, duration_ms, updated_at_ms,
//                 PK(owner, video_id))                 -- schema 2, library §3.3; owner = "guest" or a hashed account
//   watch_history_owner_updated index on (owner, updated_at_ms)
//   search_history(query PK, searched_at_ms)            -- bounded to the latest 100 entries
//   queue_item(position PK, video_id, title, channel_name)
//   sponsorblock_category(category PK, action)          -- action: skip | ask | show | off
public expect class DatabaseDriverFactory { public fun create(): SqlDriver }
// androidMain: actual class DatabaseDriverFactory(context: Context)   -> AndroidSqliteDriver("telvy.db")
// desktopMain: actual class DatabaseDriverFactory(file: java.io.File) -> JdbcSqliteDriver
public fun createDatabase(driver: SqlDriver): TelvyDatabase
```

Schema migrations use SQLDelight `.sqm` files with `verifyMigrations = true` starting from version 1. Only
non-secret data is stored (no tokens/cookies). Version 2 (`migrations/1.sqm`, library §3.3) drops and recreates the
never-used `watch_history` table keyed by owner; the other tables keep their rows.

### 3.7 `:core:testing`

```kotlin
package tv.telvy.core.testing

public class TestDispatcherProvider(val dispatcher: TestDispatcher = StandardTestDispatcher()) : DispatcherProvider
public class FakeClock(var now: Instant = Instant.fromEpochMilliseconds(0)) : Clock { fun advanceBy(d: Duration) }
public class InMemorySecureStorage : SecureStorage                 // test only
public class UnavailableSecureStorage : SecureStorage             // always refuses
public class RecordingLogSink : LogSink { val entries: List<Entry> }
public object Fixtures { val video: Video; val channel: Channel; val playlist: Playlist; val account: Account }
```

Exposes `kotlin-test`, `kotlinx-coroutines-test` and Turbine as `api`. Never used from production source sets.

## 4. Acceptance criteria

Each AC maps to at least one test named/annotated with its ID. "Both platforms" = `desktopTest` + Android host test
(or `commonTest`, which runs on both).

**common**
- AC-1 `appResultOf` returns `Success` for a value, `Failure` for an exception, and rethrows `CancellationException`.
- AC-2 `Log` drops messages below `minLevel` without evaluating the message lambda; default `minLevel` is `Warn`.
- AC-3 Every message written through `Log` is passed through `Redactor` (a sink never receives a raw secret).
- AC-4 `Redactor.redact` masks: `Authorization: Bearer x`, `Cookie`/`Set-Cookie` values, query params
  `access_token`, `refresh_token`, `sig`, `signature`, `pot`, `key`, JSON fields `"access_token"`/`"refresh_token"`,
  form body `client_secret=…`; parameters behind `\u0026`/`%26` separators and `%3D`; truncated and escaped nested
  JSON; quoted header keys; and leaves non-sensitive text (e.g. `?v=dQw4w9WgXcQ&t=10`) unchanged.

**model**
- AC-5 `VideoId`/`ChannelId`/`PlaylistId` accept valid IDs and reject invalid ones (`parseOrNull` returns null).

**network**
- AC-6 A request to an `http://` URL fails with `CleartextRequestException` and never reaches the engine.
- AC-7 An `https://` response redirecting to `http://` fails and the `http://` URL is never requested.
- AC-8 The production OkHttp client has no `CLEARTEXT` connection spec, allows only TLS 1.2/1.3, and uses the
  default `HostnameVerifier` and system trust (no custom `TrustManager`).
- AC-9 With `logLevel = Headers`, logged output contains no `Authorization`/`Cookie` values, no `access_token`
  query value and no request/response body.
- AC-10 Idempotent requests are retried up to `maxRetries` on 5xx and `IOException` and not retried on 4xx;
  non-idempotent requests (POST) are not retried unless marked with `retryNonIdempotent()`;
  `CleartextRequestException` is never retried; timeouts from `NetworkConfig` are applied.
- AC-11 `core:network` adds no `Authorization` header to any request.

**security**
- AC-12 `Crypto.aesGcmEncrypt`/`aesGcmDecrypt` round-trip; two encryptions of the same plaintext differ (fresh IV).
- AC-13 `aesGcmDecrypt` throws `CryptoException` for a flipped ciphertext bit, wrong key, wrong AAD, truncated input.
- AC-14 `ed25519Verify` returns true for RFC 8032 §7.1 test vectors 1–3.
- AC-15 `ed25519Verify` returns false for: modified message, modified signature, wrong public key, wrong lengths,
  non-canonical `S` (S + L).
- AC-16 `sha256` matches the NIST test vectors for `""` and `"abc"`.
- AC-17 Android storage (with a test key provider): stored file does not contain the plaintext; get returns the
  value; a tampered file raises `SecureStorageCorruptedException`; a blob copied to another key name fails (AAD).
- AC-18 Android storage: when the key provider fails (Keystore unavailable), `put`/`get` throw
  `SecureStorageUnavailableException` and no file is written; a `ProviderException` or a non-authentication
  `GeneralSecurityException` from the cipher is also `SecureStorageUnavailableException`, not Corrupted.
- AC-19 Desktop storage (with a fake keyring backend): round-trip works; `remove` deletes.
- AC-20 Desktop storage: when the keyring backend is unsupported or throws, `put`/`get` throw
  `SecureStorageUnavailableException`, `isAvailable()` is false, and no file is created in the app data dir.
- AC-21 `Secret.toString()` and string templates containing a `Secret` render `[REDACTED]`.

**settings**
- AC-22 `get` returns the default for an unset key; `set` then `get` returns the value; `observe` emits the default
  then each update (Turbine); `reset` restores the default.
- AC-23 Values persist across a new `DataStore` instance on the same file.
- AC-24 Creating a `SettingKey` whose name contains `token`/`secret`/`password`/`cookie`/`credential` or has an
  `auth`/`oauth` word segment (incl. `oauth2_…`) throws; names that merely contain `auth` inside a word
  (`show_author`) are allowed.

**database**
- AC-25 Schema creates on an in-memory driver; `verifyMigrations` passes.
- AC-26 Watch history upsert keeps one row per video with the latest position; ordering by `updated_at_ms` desc.
- AC-27 Search history keeps only the latest 100 distinct queries; re-searching moves a query to the top.
- AC-28 Queue and SponsorBlock category queries round-trip.

**testing**
- AC-29 `InMemorySecureStorage`, `UnavailableSecureStorage`, `FakeClock` and `TestDispatcherProvider` behave as
  documented (used by AC tests above).

**detekt rule (PR #1 finding)**
- AC-30 Custom rule `ForbiddenSecurityApi` (rule set `telvy-security`) reports explicit, aliased and star imports
  of `javax.net.ssl.*` / `android.webkit.*` forbidden members, and star imports of those packages.
- AC-31 It reports fully-qualified usages without imports: supertypes (`object : javax.net.ssl.X509TrustManager`),
  type references, annotations (`@android.webkit.JavascriptInterface`), class literals and qualified calls.
- AC-32 It reports `hostnameVerifier { … }`, `sslSocketFactory(…)`, `setDefaultHostnameVerifier(…)`,
  `setDefaultSSLSocketFactory(…)`, `hostnameVerifier = …` assignments, `addJavascriptInterface(…)` and overrides of
  `onReceivedSslError`/`checkServerTrusted`, even when SAM lambdas need no import.
- AC-33 It does not report allowed APIs (`javax.net.ssl.SSLContext`, `TrustManagerFactory`, `HttpsURLConnection`
  without verifier/factory changes, `android.webkit.WebView`), and it runs as part of `./gradlew check`
  (the rule is wired into the detekt convention plugin for every module).
  The per-source-set detekt tasks (`detektMetadataCommonMain`, `detektMetadataJvmCommonMain`, `detektAndroidMain`,
  `detektDesktopMain`, test source sets, `detektMain`/`detektTest` for JVM modules) are also part of `check`, so
  rules that need type resolution gate every module; generated code under `build/generated` is excluded. (detekt
  1.23 resolves types only for platform source sets — `androidMain`, `desktopMain`, JVM `main` and the test sets;
  `commonMain`/`jvmCommonMain` are analysed without type resolution by the metadata tasks.) Root `prePr` depends on
  every project's `check`, not only the root project's.

**build**
- AC-34 `./gradlew prePr` passes with dependency verification metadata updated for every new artifact.

**Added in the implementation PR (spec-review notes)**
- AC-35 `AppDirectories.dataDir` resolves to the documented per-OS directory (macOS, Windows with/without
  `APPDATA`, Linux with absolute/relative/unset `XDG_CONFIG_HOME`).
- AC-36 Desktop storage splits values so every keyring entry fits the Windows Credential Manager blob limit,
  round-trips them, deletes stale chunks on overwrite/remove, rejects values above 16 KiB with a clear
  `IllegalArgumentException`, and reports a missing chunk or malformed head as `SecureStorageCorruptedException`.
  A failed write keeps the previous value; `remove` erases chunks left by a failed write; a cleanup failure does not
  fail a committed `put`, while an incomplete `remove` throws and a retry completes it.
- AC-10 (engine) The Ktor OkHttp engine's effective client has `retryOnConnectionFailure = false`.

**Added by the player-api implementation PR (stream models)**
- AC-37 (M5) `toString()` of `StreamInfo`/`VideoStream`/`AudioStream`/`SubtitleTrack` contains no `://`, no `sig`/
  `pot`/`ip` value and no `requestHeaders` value.
- AC-38 `StreamInfo` accepts `User-Agent`/`Referer`/`Origin` request headers in any case and throws
  `IllegalArgumentException` for `Authorization`, `Cookie`, `Proxy-Authorization`, any other name, and values
  containing CR/LF; mutating the caller's map/lists after construction does not change the `StreamInfo`.

**Added by the youtube-newpipe implementation PR**
- AC-39 `StreamInfo.isLive`/`duration` default to `false`/`null` and take part in `equals`/`hashCode`/`copy`/
  `toString`; `AudioStream.trackType` defaults to `null` and `Playlist.thumbnails` to an empty list.

**Added by the player-media3 implementation PR (media client)**
- AC-40 `createMediaOkHttpClient()` has the same `connectionSpecs` as the engine client (TLS 1.3/1.2 `MODERN_TLS`
  only, no `CLEARTEXT`), the platform default hostname verifier/`SSLSocketFactory`/trust manager, `followRedirects`,
  `followSslRedirects` and `retryOnConnectionFailure` all `false`, no interceptors/network interceptors,
  `Authenticator.NONE` as authenticator and proxy authenticator, `CookieJar.NO_COOKIES` and no cache
  (= player-media3 AC-9).

## 5. Plan §3 security checklist

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | Yes | `HttpsOnly` plugin + OkHttp without `CLEARTEXT`, TLS 1.2/1.3, system trust store/hostname verifier (AC-6…8); detekt `ForbiddenSecurityApi` blocks custom TrustManager/HostnameVerifier/SSL error overrides in any form (AC-30…33). App-level `cleartextTrafficPermitted=false` already exists in `app/android`. |
| 3.2 Tokens | Yes | `SecureStorage`: Android Keystore AES-GCM (StrongBox if present) in `noBackupFilesDir`; Desktop OS keyring via java-keyring; explicit refusal otherwise, never plaintext (AC-17…20). `Account` model has no token fields. |
| 3.3 Auth header isolation | Partially | `core:network` never adds `Authorization` (AC-11); the allow-list plugin is built in `auth`/`innertube`. |
| 3.4 Backups | Partially | Secrets in `noBackupFilesDir` / OS keyring; settings guard rejects secret-looking keys (AC-24). Encrypted export is out of scope. |
| 3.5 Android components | No | Library modules declare no components. |
| 3.6 Updates | Primitives | `Crypto.ed25519Verify`/`sha256` with RFC 8032/NIST vectors and rejection cases (AC-14…16). |
| 3.7 Remote JS | Partially | detekt rule forbids `@JavascriptInterface`, `addJavascriptInterface`, `onReceivedSslError` (AC-30…32). |
| 3.8 Logs | Yes | `Log` always redacts, default `Warn` (AC-2…4); network logging never logs bodies and sanitizes headers (AC-9); `Secret` wrapper (AC-21). |
| 3.9 Privacy | Partially | Per-service toggles exist in `AppSettings` (SponsorBlock, RYD, DeArrow). |
| 3.10 Supply chain | Yes | New dependencies pinned in the version catalog and recorded in `verification-metadata.xml` (AC-34). |
| 3.11 R8/debuggable | No | App-level; unchanged. |
| 3.12 DIAL/cast | No | Future; will use `SecureStorage` for the pairing token. |

## 6. Dependencies and impact on other modules

New catalog entries (latest stable at time of writing; final versions recorded in the implementation PR):
Ktor 3.6.x (`client-core`, `client-okhttp`, `client-content-negotiation`, `client-logging`, `client-mock` for tests,
`serialization-kotlinx-json`), OkHttp 5.5.x, kotlinx-serialization-json 1.13.x, SQLDelight 2.4.x (plugin,
`android-driver`, `sqlite-driver`, `coroutines-extensions`), AndroidX DataStore Preferences Core 1.3.x, Okio 3.18.x,
java-keyring 1.0.4 (pulls JNA, jkeychain, secret-service/dbus-java), BouncyCastle `bcprov-jdk18on` 1.87,
kotlinx-coroutines-test, Turbine 1.2.x, detekt-api/detekt-test 1.23.8 (rule module only).

Shared-file changes (kept minimal to merge with the parallel `designsystem` work):
- `settings.gradle.kts`: add `:core:model`, `:core:network`, `:core:security`, `:core:settings`, `:core:database`,
  `:core:testing`, `:tools:detekt-rules`.
- `gradle/libs.versions.toml`: append-only entries listed above + `sqldelight` plugin.
- `gradle/verification-metadata.xml`: regenerated (additive).
- `build-logic`: `KmpLibraryConventionPlugin` gains a `jvmCommon` intermediate source set (androidMain + desktopMain);
  `DetektConventionPlugin` adds `detektPlugins(project(":tools:detekt-rules"))` to every project except the rule
  module itself (no circular dependency), makes `check` depend on every per-source-set detekt task and excludes
  `build/generated` from them.
- `:tools:detekt-rules`: plain Kotlin/JVM module compiled with `languageVersion`/`apiVersion = 2.0` and the Kotlin
  2.0.21 stdlib (`coreLibrariesVersion`), because it runs inside detekt 1.23.8. Besides the forms in AC-30…32 it
  also reports `setHostnameVerifier`/`setSSLSocketFactory` calls, `defaultHostnameVerifier`/`defaultSSLSocketFactory`
  assignments and `checkClientTrusted` overrides.
- `KmpLibraryConventionPlugin` applies `com.android.lint`, so Android lint (`lintAnalyzeAndroidMain`, `lint`) runs for
  every KMP library module as part of `check` — previously it ran only through `:app:android` `checkDependencies`.
- Root `build.gradle.kts`: `prePr` depended on `"check"`, which selects only the root project's task, so module
  detekt, lint and tests were not part of `prePr`; it now depends on every project's `check`.
- Android test seams stay `internal`: `PlatformSecureStorage(directory, ioDispatcher, keyProvider)` with an internal
  `SecretKeyProvider`; Desktop `PlatformSecureStorage(serviceName, ioDispatcher, backendFactory)` with an internal
  `KeyringBackend`.
- `config/detekt/detekt.yml`: the `ForbiddenImport` TLS/WebView entries are replaced by `telvy-security:
  ForbiddenSecurityApi`.
- `:core:common`: the `Platform` placeholder from #1 is kept (still used by `app/*`).

Module dependency graph (all `implementation` unless noted):

```
common ← model
common ← network
common ← security
common ← settings
common ← database
common, model, security (api) ← testing      (test source sets only)
```

Consumers: `auth` (SecureStorage, network), `youtube-*`/`sponsorblock`/`ryd`/`dearrow` (network, model, database),
`updater` (Crypto), `player/*` and `feature/*` (model, settings, common), `app-shells` (constructs
`PlatformSecureStorage`, `DatabaseDriverFactory`, settings DataStore, sets `Log.minLevel` for debug builds).

## 7. Resolved decisions

All proposals below were accepted by the user during review of this spec.

1. **Ed25519 on Desktop**: BouncyCastle lightweight API (`org.bouncycastle.math.ec.rfc8032.Ed25519`) on **both**
   platforms — one tested code path; the extra Desktop size is accepted. The JDK `Ed25519` provider is not used.
2. **`jvmCommon` source set**: defined once in `KmpLibraryConventionPlugin` as an intermediate source set shared by
   `androidMain` and `desktopMain`, available to every KMP module (also needed by `youtube-newpipe`, plan §2).
3. **Linux without Secret Service** (headless or no keyring daemon): Desktop refuses to store tokens
   (`SecureStorageUnavailableException`), so the user cannot stay signed in. Accepted for MVP; `feature/auth` must
   show a clear error. A passphrase-protected encrypted file is not part of this task and may be considered later.
4. **Desktop HTTP engine**: OkHttp on both Android and Desktop, so the TLS configuration and its test (AC-8) are
   shared.
5. **Time API**: use `kotlin.time.Clock`/`Instant` directly (no kotlinx-datetime). Decided fallback: if they still
   require an opt-in on the project's Kotlin version (2.4.x), `core:common` defines a small
   `public fun interface Clock { public fun now(): Instant }` (with `Clock.System`-equivalent default) and
   `FakeClock` implements it instead; no opt-in annotations are spread across modules. The implementation PR states
   which variant was used.
   *Implementation:* `kotlin.time.Clock`/`Instant` need no opt-in on Kotlin 2.4.21, so they are used directly and the
   fallback interface was not added.
6. **History defaults**: search history is capped at the latest **100** distinct queries (AC-27); watch history is
   stored locally even when signed in (it backs resume positions and works offline/signed out).
