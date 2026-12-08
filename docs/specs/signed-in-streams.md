# Spec: signed-in-streams

Task `signed-in-streams` (user request, 2026-12-05, after release 0.1.1): play **age-restricted** videos for a
signed-in user by resolving them through the account's YouTube TV (`TVHTML5`) `player` response when the anonymous
NewPipe extraction is age-gated. Reported case: `eEJ0fZ11P9c` ("WMP | 10 СЕЗОН | ГРАНД-ФИНАЛ") fails in Telvy.
NewPipeExtractor v0.27.1 asks only the anonymous visionOS client, and YouTube answers `LOGIN_REQUIRED` "Sign in to
confirm your age". PR #119 (0.1.1) maps that to `Unavailable(AgeRestricted)` instead of "not found". This task
builds on `youtube-newpipe` ([spec](youtube-newpipe.md): `YouTubeSource`, Rhino sandbox §3.4, error mapping, AC-20),
`innertube` ([spec](innertube.md): TV client, `player` call in `startWatchSession`, call lifecycle §3.3, §7 decision 9),
`auth` ([spec](auth.md)) and `player-api` ([spec](player-api.md): `StreamInfo` M1–M4, `SourceExpired` refresh).

Status: **accepted, unblocked by this amendment** (2026-12-06). The user changed Q1: Telvy maintains its own `n`/sig
extractor that runs in the existing Rhino sandbox instead of waiting for an upstream NewPipe fix. Both gates are
resolved by spikes (§8.2):

- G1: Telvy's own extractor (§3.3) deobfuscates the current player and 8 recent ones in Rhino. Its results match
  yt-dlp's solver on all of them.
- G2: the TV PoToken can be minted and works, but the signed-in `tv_samsung` URLs **don't need it**. With `n` solved
  for the right player and that player's `signatureTimestamp`, every format ≤ 1080p and the audio return `206`, with
  or without `pot`. The §8.1 `403`s most likely came from a mismatched `n` solution (§8.2).

So this task needs **no PoToken** and no `:data:potoken` work (§2, decision Q2). Decisions are in §7. The
implementation PRs (§4.0) must reference the `AC-n` IDs below in test names or KDoc and in their descriptions.

## 1. Goal

When the user is signed in and the anonymous source reports `Unavailable(AgeRestricted)` for a video, Telvy resolves
the video's details and streams **once** through the active account's authenticated TV `player` response and plays
it. Signed-out users keep today's behaviour, with no authenticated request.

| Identity | Anonymous result | What Telvy does |
|---|---|---|
| Guest | `Unavailable(AgeRestricted)` | Shows "This content is age-restricted. Sign in to watch it." (§3.7, decision Q4b). No authenticated request (AC-2). |
| Signed-in account, age-verified on YouTube | `Unavailable(AgeRestricted)` | One authenticated TV `player` call. Details and streams are built from it and playback starts (AC-1). |
| Signed-in account, not age-verified | `Unavailable(AgeRestricted)` | One authenticated call. YouTube still refuses, and Telvy shows "Confirm your age in your Google account…" (decision Q4a, AC-12). |
| Any identity | anything else (success, `NotFound`, `Private`, `GeoRestricted`, …) | Unchanged: no fallback (§2). |

| Module | Change |
|---|---|
| `:data:youtube-api` | `AgeGatedPlayback`, `StreamDeobfuscator`/`DeobfuscatingPlayer`, `CipheredUrl`, `AuthenticatedYouTube.ageGatedPlayback` (§3.1). |
| `:data:youtube-newpipe` | `PlayerJsDeobfuscator`: Telvy's own `n`/sig extractor. A Kotlin preprocessor plus the existing Rhino sandbox, with player JS fetched by the existing cookie-less downloader (§3.3). |
| `:data:youtube-innertube` | Authenticated TV `player` with the player's `signatureTimestamp`; parse `streamingData` and `videoDetails`; validate, deobfuscate and verify URLs; map to `StreamInfo` + `VideoDetails` (§3.2). |
| `:data:youtube-testing` | Fakes and synthetic fixtures (§3.5). |
| `:app:shared` | `SignedInFallbackYouTubeSource` wraps the NewPipe source (§3.6). |
| `:core:common`, `:core:ui`, `:core:resources` | `UnavailableReason.AgeVerificationRequired` and `AgeRestrictedSignedOut` with en/ru strings (decision Q4, §3.7). |

`PlayerViewModel`, the video screen and the player engines don't change. They keep calling `YouTubeSource`.

## 2. Out of scope

- A general client rotation like SmartTube's 11-client `FormatInfoWrapper.CLIENT_LIST`. Only one fallback client
  exists: the authenticated TV (`tv_samsung` identity) `player`.
- Retrying any other `Unavailable` reason (geo, private, paid, bot check, …) or any non-`Unavailable` failure.
- Bypassing age verification: no embedded/`racyCheckOk` tricks for guests, and nothing for accounts YouTube hasn't
  age-verified.
- SABR (`serverAbrStreamingUrl`) playback. If YouTube moves this response to SABR only, the fallback fails closed
  (AC-11).
- Signed-in fallback for `related()`, `channel*`, `playlist*`, search. Related items of an age-restricted video stay
  empty when NewPipe fails, as today.
- **PoTokens.** The signed-in TV URLs play without `pot` (§8.2), so this task adds no TV token, no `PoTokenClient.Tv`
  and no `:data:potoken` code. If YouTube starts requiring `pot` here, the stream check fails with a clear error
  (AC-15), and a follow-up task adds the TV token (decision Q2).
- **Replacing NewPipe's deobfuscation on the anonymous path.** The anonymous visionOS URLs carry no `n` and no
  cipher (§8.1), so NewPipe's broken `n` function (TeamNewPipe/NewPipeExtractor#1339) isn't on the path that plays.
  Switching would add a ~2.6 MB player evaluation to anonymous playback for no gain, and NewPipe has no hook for an
  external extractor. If anonymous URLs start carrying `n`, that's a new task (decision Q7).
- Player variants other than `tv-player-ias` (ES5): the ES6 and `*-tcl` builds aren't fetched or supported (§3.3).
- Downloading solver code at runtime (as yt-dlp's `ejs` can) and any JS engine other than Rhino (V8/J2V8 as in
  SmartTube, QuickJS, WebView). Only the player JS itself is fetched and evaluated.
- Persisting anything: the fallback result and the prepared player live in memory only.

## 3. Public interfaces

### 3.1 `:data:youtube-api` (additive, package `tv.telvy.data.youtube.api`)

```kotlin
/** Details and streams of one age-gated video, resolved for the account active at the call (§3.2). */
public class AgeGatedPlayback(
    public val details: VideoDetails,
    public val streams: StreamInfo,
    /** The account the result belongs to; never used across accounts (AC-7). */
    public val accountId: String,
) {
    override fun toString(): String = "AgeGatedPlayback(video=${streams.videoId}, account=[REDACTED])"
}

/**
 * Telvy's own `n`/signature deobfuscation (signed-in-streams §3.3). Implementations run the player JS only in the
 * plan §3.7 Rhino sandbox and receive nothing but URL strings: no headers, tokens or account data.
 */
public interface StreamDeobfuscator {
    /** The current player, prepared once per player version and reused (AC-19). */
    public suspend fun player(): AppResult<DeobfuscatingPlayer>

    /**
     * Checks one deobfuscated stream URL with a single `Range: bytes=0-0` GET that carries no `Authorization` or
     * `Cookie` and reads at most 1 KiB of the body (AC-15). Success on `200`/`206`. `403`:
     * Failure(Unavailable(Unsupported, "streams rejected: 403")). Any other status: Failure(Http(status, …)).
     */
    public suspend fun verify(url: String): AppResult<Unit>
}

/** One prepared player version. [signatureTimestamp] and [deobfuscate] always belong to the same player JS. */
public interface DeobfuscatingPlayer {
    /** Player version id (8 hex digits, e.g. `05692067`). Not sensitive; may be logged. */
    public val playerId: String

    /** `signatureTimestamp` of this player JS; sent with the `player` call (decision Q3). */
    public val signatureTimestamp: Int

    /**
     * For each entry: applies the `s` signature (if any) as parameter `sp` (default `signature`), then replaces `n`
     * (if present). Returns the URLs in input order. Failure if any `n` or `s` can't be transformed (§3.3 table).
     * Never logs inputs or outputs.
     */
    public suspend fun deobfuscate(urls: List<CipheredUrl>): AppResult<List<String>>
}

/** A stream URL from `streamingData`: plain [url], or a `signatureCipher` split into its parts. */
public class CipheredUrl(public val url: String, public val s: String?, public val sp: String?) {
    override fun toString(): String = "CipheredUrl([REDACTED])"
}
```

`AuthenticatedYouTube` gets one additive method:

```kotlin
/**
 * Resolves an age-gated [video] for the active account through the TV `player` response (signed-in-streams §3.2).
 * Failure(AuthRequired(NotSignedIn)) for a guest, before any request.
 */
public suspend fun ageGatedPlayback(video: VideoId, deobfuscator: StreamDeobfuscator): AppResult<AgeGatedPlayback>
```

`PoTokenClient` and `PoTokenResult` are unchanged.

### 3.2 `:data:youtube-innertube` — `ageGatedPlayback`

One call, in the existing call lifecycle (innertube §3.3: account snapshot, `AuthAccountKey`, post-response account
check, `KeyedMutex` keyed by `("ageGated", account, video)`):

1. Guest: `Failure(AuthRequired(NotSignedIn))` with no request (AC-2).
2. `deobfuscator.player()`. A failure is returned with no `player` request (AC-9).
3. `POST /youtubei/v1/player` with the existing `player = true` body (`tv_samsung` identity,
   [`TvClient.Player`](../../data/youtube-innertube/src/commonMain/kotlin/tv/telvy/data/youtube/innertube/TvClient.kt)),
   plus:
   - `playbackContext.contentPlaybackContext.signatureTimestamp` = `player.signatureTimestamp` from step 2 (not the
     day number, decision Q3);
   - `contentCheckOk = true`, `racyCheckOk = true`.

   No `visitorData`, `tvAppInfo` or `serviceIntegrityDimensions`: they don't change the result (§8.2). The Cobalt
   identity isn't used: it answers `UNPLAYABLE` "The page needs to be reloaded" (§8.1).
4. Map `playabilityStatus` (AC-10, AC-12):

   | `status` | Result |
   |---|---|
   | `OK` with `streamingData` | continue |
   | `LOGIN_REQUIRED` with bot-check reason (`TvParser.isBotCheck`) | `Unavailable(BotCheck)` |
   | `LOGIN_REQUIRED`, `AGE_CHECK_REQUIRED`, `AGE_VERIFICATION_REQUIRED` | `Unavailable(AgeVerificationRequired)` (decision Q4a) |
   | `UNPLAYABLE`, `ERROR`, missing | `Unavailable(AgeRestricted)` (keeps the anonymous meaning; never `NotFound`) |
   | HTTP 401 / auth failures | as the innertube lifecycle maps them today (`AuthRequired`) |

5. Streams. These come from `formats` + `adaptiveFormats` only (`hlsManifestUrl`/`dashManifestUrl` are taken if
   present, but weren't in §8):
   - A format is kept only if its URL (after `signatureCipher` split) is `https` on a host ending in
     `.googlevideo.com`. Others are dropped silently (AC-6).
   - `serverAbrStreamingUrl` is ignored. No kept format → `Unavailable(Unsupported, "player: no direct formats")` (AC-11).
   - Every kept URL goes through `player.deobfuscate` (the handle from step 2) in one batch. No `pot` is added.
   - `deobfuscator.verify` runs on two URLs: the first kept audio format and the kept video format with the largest
     height ≤ 1080 (one of them if the other kind is missing). The first failure is returned (AC-15). Other
     formats aren't checked: they share the `n`/sig transform and the request, so a rejection of only some itags
     still ends in the player's `SourceExpired` path. This turns a wrong `n` or a new YouTube requirement into a clear error before
     playback, instead of `403`s in the player that look like an expired link.
   - Mapping to `VideoStream`/`AudioStream` follows the NewPipe mapper's rules for `mimeType`/codecs, `width`,
     `height`, `fps`, `bitrate`, HDR (`colorInfo`), `audioTrack`, `initRange`/`indexRange`, `contentLength`, `itag`,
     so the player's track selection behaves the same.
   - `expiresAt` = response time + `streamingData.expiresInSeconds` (M3). `requestHeaders` = `User-Agent` of
     `TvClient.Player` only. `duration` from `videoDetails.lengthSeconds`. `isLive` from
     `videoDetails.isLiveContent` && `isLive`. `subtitles`, `storyboard` empty.
6. Details from `videoDetails`: `title`, `author` + `channelId` → `ChannelRef`, `lengthSeconds`, `viewCount`,
   `shortDescription` (plain text), `thumbnail.thumbnails`, `keywords` → `tags`, `isLiveContent` && `isLive` → `isLive` (a finished stream keeps
   `isLiveContent` and is VOD, as NewPipe's `POST_LIVE_STREAM`). `likeCount`,
   `channel`, `category` are null; `chapters` empty; `isUpcoming = false`. A missing `videoId`/`title`, or a
   `videoId` other than the requested one, is `Parsing` (AC-8).

   Amendment (implementation, 2026-12-06, §8.3): the signed-in `tv_samsung` response's `videoDetails` has **no**
   `title`, `author`, `viewCount`, `shortDescription` or `keywords` (only `videoId`, `lengthSeconds`, `channelId`,
   `thumbnail`, `isLiveContent` and flags). When `title` is missing, one more call of the same account and lifecycle
   is made after a playable `player` response: `POST /youtubei/v1/next` with the `videoId` (the request `videoState`
   already sends). Its `videoMetadataRenderer` gives the title and the owner's name (and `channelId` if absent); a
   `videoMetadataRenderer.videoId` other than the requested one, or no title in either response, is `Parsing`. A
   failed `next` is returned as the innertube lifecycle maps it. `next` writes no history.
7. The response is never logged and never kept beyond building the result. `playbackTracking` is ignored here:
   `startWatchSession` keeps making its own call, unchanged.

### 3.3 `:data:youtube-newpipe` — `PlayerJsDeobfuscator` (Telvy's own extractor)

`public class PlayerJsDeobfuscator internal constructor(...) : StreamDeobfuscator`. The factory creates it next to
the source and exposes it as `NewPipeYouTubeSource.streamDeobfuscator`. It shares the source's `KtorDownloader`
(host allow-list, `maxResponseBytes`, no `Authorization`, no cookie jar) and the installed `TelvyRhinoContextFactory`
(youtube-newpipe §3.4, AC-32…34). It works only on the age-gated path: the anonymous path never prepares a player.

The design follows the concepts of yt-dlp's `ejs` solver and SmartTube, which bundles it. Current players merge
`n` and the signature into one URL-builder function, and that function depends on globals elsewhere in the player.
That's why extracting the function alone fails (NewPipe's `TypeError: Cannot find function set`). So Telvy keeps the
player's declarations, drops its top-level side effects, and evaluates the rest in the sandbox. Telvy uses no
`ejs` code: `ejs` needs a JS parser (meriyah) running in V8, while Telvy's preprocessor is Kotlin and never runs JS.

**Pipeline**

1. **Player id.** `GET https://www.youtube.com/iframe_api`, then the regex `player\\?/([0-9a-f]{8})\\?/`. This is
   the source NewPipe uses, so both paths see the same version. The id is cached in memory for `playerIdTtl`
   (`NewPipeConfig`, default 1 h).
2. **Player JS.** `GET https://www.youtube.com/s/player/<id>/tv-player-ias.vflset/tv-player-ias.js`: the ES5 build
   of the TV player for that version. The id is validated (`[0-9a-f]{8}`) before it goes into the URL. The size is
   capped by `maxPlayerJsBytes` (`NewPipeConfig`, default 6 MiB, below `maxResponseBytes`; amendment from the PR-S1
   review): the current player is ~2.6 MB, and Rhino's compile time and transient heap grow with the input. The JS is never written to disk, and the source string is dropped after step 4.
3. **Preprocess** (`PlayerJsPreprocessor`, pure Kotlin, linear time, no backtracking regex over the whole file):
   1. A lexer that knows strings, template literals, comments, regex literals (regex vs. division by the previous
      significant token) and bracket depth.
   2. The outer wrapper must be `var _yt_player={};(function(g){…})(_yt_player);` or `(function(){…}).call(this);`,
      starting within the first 200 characters. Otherwise: `Structure`.
   3. The wrapper body is split into top-level statements. **Kept:** declarations (`var`/`let`/`const`/`function`),
      control statements, string-literal statements, and assignments whose target is an identifier or member chain
      (`a.b[c[0]]=…`). Calls are kept only if they call a *prototype helper*: a top-level function whose body
      assigns `….prototype`. **Dropped:** every other top-level expression statement (DOM access, timers, event
      registration and other side effects).
   4. `signatureTimestamp:(\d+)` gives the `signatureTimestamp`. It must be within 18000…99999, otherwise `Structure`.
   5. Solver candidates are top-level functions that set `alr=yes` on a URL object:
      - *direct*: the body has a statement `x.y("alr","yes")`;
      - *pooled*: one of the first 40 statements defines a string pool (`p='…'.split(';')` or an array literal with
        ≥ 500 elements) that contains `set`, `alr` and `yes`. The function contains `new X(…, true|!0)` and a call
        `a[p[k1]](p[k2],p[k3])` whose indices match the pool positions of `set`/`alr`/`yes` (directly or xor-masked).
        A masked function gets its two leading selector arguments from a call site `name(a0,a1,…)` where
        `a0^a1`, `a0+a1` or `a0-a1` equals the key.

      No candidate: `NoSolver`.
   6. The prepared script is assembled from fixed stubs (plain objects for `location`, `document`, `navigator`;
      `window`/`self` = the global object; `XMLHttpRequest = {prototype:{}}`), the wrapper with the kept statements,
      and an appended export `_telvy.solvers = [function(sig, n){…}, …]` with one function per candidate. Each
      function builds the URL object through its candidate from a fixed dummy URL with `s` = `sig`, sets `n`, calls
      the first prototype method other than `constructor`/`set`/`get`/`clone`, and returns `[s, n]`.
4. **Evaluate** (`PlayerJsRuntime`): one `TelvyRhinoContextFactory` context with `initSafeStandardObjects()`. The
   script is evaluated once (one top-level call under `scriptTimeout`), and `_telvy.solvers` is read back. The scope
   is kept for this player id.
5. **Self-check** right after evaluation: a fixed sample `n` and a fixed sample `s` are solved. Each must succeed,
   match the output rules (step 6) and differ from its input. Otherwise: `SelfCheck`, and the player isn't cached.
6. **Solve.** Each input goes through every candidate. At least one must succeed, and all successes must agree
   (otherwise `Solve`). Outputs must be JS strings: `n` matching `[A-Za-z0-9_-]{1,128}`, the signature matching
   `[A-Za-z0-9_=.-]{1,512}`. Otherwise: `InvalidOutput`. Outputs are URL-encoded into the query.
7. **`verify`.** It uses the `HttpClient` that backs the source's `KtorDownloader` (same cookie-less client, same
   `HostAllowList`, `https` only), not `KtorDownloader` itself, which reads whole bodies. The request is a streaming
   `GET` with `Range: bytes=0-0` and the `TvClient.Player` `User-Agent`. The status is read, at most 1 KiB of the
   body is consumed, and the connection is closed, so a server that ignores `Range` and answers `200` with the full
   stream costs no more than that.
8. **Concurrency and memory.** Preparation is single-flight per player id. At most one prepared player is kept, and
   a new id replaces it. All Rhino work (evaluation and solves) is serialized by one mutex on the extractor's IO
   dispatcher.

Inputs are only URL strings and `s` values. The class has no reference to the authenticated client, tokens or
account (AC-3).

**Budgets** (unchanged, youtube-newpipe §3.4): `scriptTimeout` (default 5 s) for the evaluation and for each solve,
the factory's stack-depth limit, and `maxResponseBytes` for both downloads. Measured in §8.2: preparation ~0.2 s and
evaluation ~0.65 s on the JVM, and 0.37 s plus 0.75 s on the TV emulator. The kept scope retains ~18 MB. The
transient peak during evaluation needs a 128–192 MB heap on the JVM; the emulator run passed with a 128 MB heap.

**Failures.** Messages are safe to log. They never contain a URL, `n`, `s` or an output (AC-4, AC-17).

| Kind | When | `AppError` |
|---|---|---|
| fetch | `iframe_api` or player JS: transport failure, size cap, host/cleartext rule | as `ErrorMapper` maps these downloader exceptions today (`Network`/`Security`) |
| fetch status | `iframe_api` or player JS answers other than `200` (the downloader returns it as a response) | `Http(status, "player js <id>: fetch")`, classified before preprocessing |
| `Size` | player JS above `maxPlayerJsBytes` | `Unavailable(Unsupported, "player js <id>: size")` |
| `Structure` | no wrapper, unbalanced lexer, no or implausible `signatureTimestamp` | `Unavailable(Unsupported, "player js <id>: structure")` |
| `NoSolver` | no candidate | `Unavailable(Unsupported, "player js <id>: no solver")` |
| `Evaluation` | the prepared script throws | `Unavailable(Unsupported, "player js <id>: evaluation")` |
| `SelfCheck` | the step 5 check fails | `Unavailable(Unsupported, "player js <id>: self-check")` |
| `Solve` | all candidates throw, or successes disagree | `Unavailable(Unsupported, "player js <id>: solve")` |
| `InvalidOutput` | an output breaks the step 6 rules | `Unavailable(Unsupported, "player js <id>: output")` |
| timeout | `ScriptTimeoutError` | `Security` (as youtube-newpipe AC-33/34 map it today) |
| `StreamRejected` | `verify` gets `403` | `Unavailable(Unsupported, "streams rejected: 403")` |
| stream status | `verify` gets any status other than `200`/`206`/`403` | `Http(status, "streams check")` |

Only a successful preparation is kept as the prepared player. Failures are handled by kind:

- fetch and fetch-status failures aren't remembered: the next call tries again.
- `Size`, `Structure`, `NoSolver`, `Evaluation` and `SelfCheck` failures are remembered for that player id until
  `playerIdTtl` ends. During that time, `player()` returns the same failure without fetching or evaluating again, so
  a broken player causes no download loop. A new player id from `iframe_api` clears the record.

### 3.4 Breakage detection

YouTube changes the player JS often (8 versions between sts 20777 and 20790). Breakage has to show up as a clear,
named failure, not as silent `403`s:

1. **Offline fixture tests** (in `prePr`): small synthetic ES5 players in
   `data/youtube-newpipe/src/jvmCommonTest/resources/playerjs/`, written for Telvy. They mirror the structures of
   §3.3 step 3 (AC-14, AC-16, AC-17): direct and pooled solvers, masked selector arguments, prototype helpers, a
   top-level side effect that throws if executed, lexer edge cases (regex literals, strings and comments containing
   brackets), no wrapper, no solver, disagreeing candidates, bad output, and a non-terminating script.
2. **Recorded-player check** (needs network, opt-in, not in `prePr`): `player-fixtures.json` is committed with each
   recorded player's id, variant, SHA-256 of the JS, `signatureTimestamp`, and recorded `n`/sig input → output
   vectors (captured 2026-12-06 and cross-checked against yt-dlp's solver, §8.2). `./gradlew
   :data:youtube-newpipe:playerJsCheck` downloads each pinned player into `build/`, verifies its SHA-256 and asserts
   the vectors. It then prepares the **current** `iframe_api` player and runs the self-check. It's run for PR-S1,
   PR-S2 and each release, and the result is recorded in the PR description (AC-18). The player JS itself isn't
   committed: it's Google's code (this repository is GPL-3.0), and it takes ~0.85 MB gzip per player (decision Q6).
3. **At runtime:** the self-check (§3.3 step 5) and the stream check (`verify`, §3.2 step 5) fail fast with the
   §3.3 table errors. §3.6 logs one line per failure.

### 3.5 `:data:youtube-testing`

- `FakeAuthenticatedYouTube.ageGatedPlayback` returns a configured result and counts calls.
- `FakeStreamDeobfuscator`: `player()` returns a configured `signatureTimestamp`. Its `deobfuscate` appends
  `&n=done` and applies `sp`. `verify` returns a configured result per URL. Both `player()` and `verify` can be set to fail. Calls and inputs are recorded.
- Synthetic `player` fixtures:
  - `age-gated-ok-url`: direct `url`s, `sig` present.
  - `age-gated-ok-cipher`: `signatureCipher` only.
  - `age-gated-sabr-only`.
  - `age-gated-verify`: `LOGIN_REQUIRED` for an account that isn't age-verified.
  - `age-gated-bot-check`.
  - `age-gated-foreign-host`: a non-googlevideo URL.
  The fixtures are generated like the `innertube` ones, by the same script into `:data:youtube-innertube`'s test
  resources (where the replay harness lives): no real tokens, URLs, account or personal data.

### 3.6 `:app:shared` — `SignedInFallbackYouTubeSource`

`internal class SignedInFallbackYouTubeSource(anonymous: YouTubeSource, authenticated: suspend () -> AuthenticatedYouTube,
deobfuscator: suspend () -> StreamDeobfuscator, auth: suspend () -> AuthRepository, clock: Clock, scope: CoroutineScope)
: YouTubeSource` (identity = `auth.activeAccount`). The dependencies are providers resolved on the IO dispatcher only
when the anonymous source reports `AgeRestricted`, so Koin start and other videos create none of them (app-shells
AC-11); `scope` (the app scope) runs the shared in-flight call. It is bound in Koin in place of the `LazyYouTubeSource`
it wraps. All methods except `videoDetails` and `streams` delegate unchanged.

`videoDetails(id)` and `streams(id, refresh)`:

1. Call `anonymous`. Return its result unless it is `Failure(Unavailable(AgeRestricted))`.
2. No active account: return `Failure(Unavailable(AgeRestrictedSignedOut))` with the anonymous message (AC-2).
3. Otherwise, `authenticated.ageGatedPlayback(id, deobfuscator)` runs **once** per (account, video). The player
   calls `videoDetails` and `streams` concurrently, so both share one in-flight call: single-flight by
   `(accountId, id)`.
4. The result is cached in memory per `(accountId, id)` until `streams.expiresAt` (max 32 entries, LRU). The cache
   is dropped when the active account changes (AC-7).
5. `streams(id, refresh = true)` evicts the entry and resolves again. It doesn't re-ask `anonymous` for an id already
   known to be age-gated in this session (AC-5); neither do later `videoDetails`/`streams` calls for that id.
6. Fallback failure: return it. `AuthRequired` and `Unavailable(AgeVerificationRequired|BotCheck|Unsupported)` pass
   through, and anything else (network, parsing, deobfuscation) is returned as is. **Never** `NotFound` (AC-5).
   Each fallback failure logs one line: `Age-gated fallback failed: <ErrorClass>` plus, for deobfuscation failures,
   the §3.3 kind and player id (AC-4).

### 3.7 Strings and errors (decision Q4)

Two additive `UnavailableReason` values (`:core:common`), mapped in `core/ui` `Errors.kt`:

| Reason | When | en | ru |
|---|---|---|---|
| `AgeVerificationRequired` | the signed-in fallback is refused for an account YouTube hasn't age-verified (§3.2 step 4) | "Confirm your age in your Google account to watch this video." | «Подтвердите возраст в аккаунте Google, чтобы смотреть это видео.» |
| `AgeRestrictedSignedOut` | a guest gets the anonymous age gate (§3.6 step 2) | "This content is age-restricted. Sign in to watch it." | «У этого контента возрастные ограничения. Войдите в аккаунт, чтобы смотреть его.» |

These are text only: no new button. `AgeRestricted` keeps "This content is age-restricted." for a signed-in user
whose fallback fails for another reason (§3.2 step 4), where signing in wouldn't help. Deobfuscation and stream-check
failures (§3.3 table) show the existing `Unsupported` text, "This content is not supported.". The guest hint ships
only with the fallback (PR-S3). Before that, signing in wouldn't make the video play, so `:data:youtube-newpipe`
keeps returning `AgeRestricted` as PR #119 does.

## 4. Acceptance criteria

### 4.0 Gates and implementation PRs

- **G1 (`n`/sig deobfuscation): passed** (§8.2). Telvy's own extractor (§3.3) works in Rhino on the current player
  and on 8 recent ones. This replaces the original gate (a NewPipe release fixing #1339, decision Q1).
- **G2 (stream access): passed** (§8.2). Signed-in TV URLs of `eEJ0fZ11P9c` with `n` solved return `206` for video
  ≤ 1080p and audio, without `pot`. The TV PoToken was minted and works, but isn't needed (decision Q2).
- PR-S1: `:data:youtube-api` contract, `:data:youtube-newpipe` `PlayerJsDeobfuscator` and `playerJsCheck`,
  `FakeStreamDeobfuscator` (AC-3 deobfuscator part, AC-4, AC-14…AC-19).
- PR-S2: `:data:youtube-innertube` `ageGatedPlayback` and the `:data:youtube-testing` fakes and fixtures (AC-2 direct
  call, AC-3, AC-4, AC-6, AC-8…AC-11, AC-15 call site). Needs PR-S1.
- PR-S3: `:app:shared` wiring, `:core:*` reasons and strings (AC-1, AC-2, AC-5, AC-7, AC-12, AC-13, manual checks
  §4.3). Needs
  PR-S2.

### 4.1 Behaviour

- **AC-1** Fallback plays. With `FakeYouTubeSource` failing `Unavailable(AgeRestricted)` for both calls and a
  signed-in fake account, `videoDetails` and `streams` succeed from **exactly one** `ageGatedPlayback` call, even
  when both are called concurrently. Manual (PR-S3): `eEJ0fZ11P9c` plays on the TV emulator and on Desktop with an
  age-verified account, video ≤ 1080p and audio, including a seek past the middle.
- **AC-2** Guest. The same anonymous failure without an account returns `Unavailable(AgeRestrictedSignedOut)`
  (player text per §3.7, en/ru resource test), with zero `ageGatedPlayback` and deobfuscator calls.
  `ageGatedPlayback` called directly as a guest returns `AuthRequired(NotSignedIn)` with no HTTP request and no
  `player()` call.
- **AC-3** No auth on streams. In PR-S1/PR-S2 tests, no request issued through the NewPipe downloader (including
  `iframe_api`, the player JS and `verify`), and no URL or header in the resulting `StreamInfo`, carries
  `Authorization` or `Cookie`. `StreamInfo.requestHeaders` contains only `User-Agent`. The deobfuscator receives
  only `CipheredUrl` strings (verified by a recording fake). Manual (PR-S3): a proxy capture of `*.googlevideo.com`
  traffic during AC-1 shows neither header.
- **AC-4** Logs. With `RecordingLogSink`, a successful and a failing fallback, and every §3.3 failure kind, log no
  stream URL, `n`/`s`/`sig` value or output, or response body. The values come from the fixtures and are scanned as
  in innertube AC-30. The player id may appear. `toString()` of `AgeGatedPlayback` and `CipheredUrl` is redacted.
- **AC-5** Errors. Fallback failures come back as in §3.6 step 6, never `Unavailable(NotFound)`. `refresh = true` on
  a cached age-gated id re-runs only the fallback.
- **AC-6** URL validation. Formats whose URL isn't `https` on `*.googlevideo.com` are dropped
  (`age-gated-foreign-host`). Cipher fixtures produce `sp`-named signature params. No kept URL carries `pot`.
- **AC-7** Account isolation. A result cached for account A is never returned after switching to B or signing out:
  the cache is cleared and the next call is pinned to B. An `ageGatedPlayback` whose account changes mid-call is
  discarded (innertube post-response check). `AgeGatedPlayback.accountId` matches the account that made the call.
- **AC-8** Parsing. A response whose `videoDetails.videoId` differs from the requested id, or whose `title` is
  missing, is `Parsing`. Mapping of the `age-gated-ok-*` fixtures matches expected `VideoStream`/`AudioStream` lists
  (codec, size, fps, HDR, ranges, `itag`, track type) and `expiresAt` = now + `expiresInSeconds`.
- **AC-9** Prerequisites. If `deobfuscator.player()` fails, no `player` request is made and the failure is returned.
  The `player` body carries that player's `signatureTimestamp` and no `visitorData`, `tvAppInfo` or
  `serviceIntegrityDimensions`. `deobfuscate` is called on the same `DeobfuscatingPlayer` handle.
- **AC-10** Status mapping per the §3.2 step 4 table, one test per row (`age-gated-bot-check`, `UNPLAYABLE`, `ERROR`,
  missing status).
- **AC-11** SABR only. `age-gated-sabr-only` → `Unavailable(Unsupported)`. No URL of it reaches `StreamInfo`.
- **AC-12** Not age-verified. `age-gated-verify` → `Unavailable(AgeVerificationRequired)`. The player shows the
  §3.7 text (en/ru resource test). A signed-in fallback that fails with `AgeRestricted` never shows the guest
  "Sign in to watch it." text.
- **AC-13** No regressions. All existing `YouTubeSourceContract` cases pass for `SignedInFallbackYouTubeSource` over
  the fake. Non-age-gated videos make no authenticated request and no deobfuscator call (counted on the fakes).
  `PlayerViewModel` tests pass unchanged.

### 4.2 Extractor (PR-S1)

- **AC-14** Preprocessor. On the synthetic players (§3.4 item 1): the direct, pooled and masked solvers are found and
  produce the fixtures' expected `n`/sig. The dropped side-effect statement never runs (it throws if executed).
  Regex literals, strings and comments containing brackets don't break statement splitting. No wrapper →
  `Structure`. No candidate → `NoSolver`. A missing or implausible `signatureTimestamp` → `Structure`. A 10 MB
  synthetic input is processed without `StackOverflowError`, in time linear in its size.
- **AC-15** Stream check. Against a fake HTTP engine: `206` and `200` → `Success`; `403` →
  `Unavailable(Unsupported, "streams rejected: 403")`; `404`, `410`, `429` and `503` → `Http(status, …)`. The request
  is one `GET` with `Range: bytes=0-0` and `User-Agent` only. A `200` with a large `Content-Length`, and one with
  an endless body, consume at most 1 KiB and complete. In PR-S2, `ageGatedPlayback` calls `verify` once for the
  chosen audio URL and once for the chosen video URL (§3.2 step 5) per resolution, and returns the first failure.
- **AC-16** Sandbox. The prepared script runs only in a `TelvyRhinoContextFactory` context. A synthetic player that
  touches `java`, `Packages`, `getClass` or a Java object fails as `Evaluation` and reaches no Java class. A
  non-terminating player is aborted after `scriptTimeout` (+1 s) as `Security`. `fetch` and a usable
  `XMLHttpRequest` don't exist in the scope. Only JS strings are accepted as outputs.
- **AC-17** Solve semantics and error mapping. Disagreeing candidates → `Solve`. An output outside the §3.3 step 6
  alphabet or length → `InvalidOutput`. A failed self-check → `SelfCheck`, and the player isn't cached. One test per
  §3.3 table row. No message contains an input or output value.
- **AC-18** Recorded players (manual, network). `./gradlew :data:youtube-newpipe:playerJsCheck` passes for every
  player in `player-fixtures.json` (at least `05692067` and the 8 players with sts 20777–20790 from §8.2, as
  `tv-player-ias`) and for the live current player. The PR-S1, PR-S2 and release descriptions record the result.
  PR-S1 also records preparation time and heap use on the TV emulator (`Telvy_TV_*`, never a physical device).
  Preparation must take less than `scriptTimeout`.
- **AC-19** Caching (fake clock). Concurrent `player()` calls prepare once (single-flight). A new player id from
  `iframe_api` leads to a new preparation, and the old scope is dropped. The id is re-fetched only after
  `playerIdTtl`. A `Structure`/`NoSolver`/`Evaluation`/`SelfCheck` failure is returned again without any download
  or evaluation until `playerIdTtl` ends, including for concurrent callers. A fetch failure is retried on the next
  call.

### 4.3 Manual checks (PR-S3 description; need the user's own age-verified account)

1. AC-1 on the TV emulator (`adb -s emulator-…`, never a physical device) and on Desktop.
2. AC-3 proxy capture.
3. Sign out while the video plays. The next open shows the guest error (AC-2).
4. Leave the player for longer than `expiresAt`, then seek. A `SourceExpired` refresh resumes playback (AC-5).
5. AC-18 live check on the day of the PR.

## 5. §3 security checklist

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | Yes | One more call to an existing endpoint (`/youtubei/v1/player`) through the existing InnerTube client. Through the existing cookie-less NewPipe downloader and its host allow-list: `GET www.youtube.com/iframe_api` and the player JS (`/s/player/<8 hex>/tv-player-ias…`), both capped by `maxResponseBytes`. Two `Range: bytes=0-0` GETs per resolution to `*.googlevideo.com` (`verify`), through the same cookie-less client and allow-list, reading at most 1 KiB each. Stream URLs are accepted only as `https` on `*.googlevideo.com` (AC-6). No `/tv`, `tv_config`, BotGuard or PoToken requests. |
| 3.2 Tokens | Yes | No new OAuth handling: `GoogleAuth` attaches the active account's token. No PoTokens are involved. |
| 3.3 Auth header isolation | Yes | `Authorization` goes only to `www.youtube.com` through the existing allow-list. The deobfuscator and the NewPipe downloader never see the authenticated client. Player JS, `iframe_api` and stream-check requests carry no `Authorization`/`Cookie`, and `StreamInfo` forbids them by construction (AC-3). Per-account pinning and cache reset (AC-7). |
| 3.4 Backups | Yes | Nothing is written to disk: player JS and the prepared scope stay in memory. |
| 3.5 Android components | No | — |
| 3.6 Updates | No | — |
| 3.7 Remote JS | Yes | Plan §3 item 7 is amended in this PR: YouTube's player JS may also run through Telvy's own extractor, in the same Rhino sandbox. The JS runs only in `TelvyRhinoContextFactory` contexts (deny-all `ClassShutter`, `initSafeStandardObjects`, interpreted mode, stack limit, `scriptTimeout`), with plain-object stubs and no network objects (AC-16). The preprocessor is Kotlin and never executes JS. Only strings go in and out, and outputs are validated (§3.3 step 6). More of the player runs than with NewPipe's single-function extraction (its top-level declarations), under the same sandbox and budgets. No solver code is downloaded, and no other JS engine is added. |
| 3.8 Logs | Yes | No stream URLs, `n`/`s`/`sig` values or outputs, tokens or bodies. One line per failure with the error class, the §3.3 kind and the player id (AC-4). |
| 3.9 Privacy | Yes | The fallback runs only for the signed-in user's own request to play a video that YouTube age-gates. Guests send nothing new (AC-2). `iframe_api`/player JS downloads are anonymous and the same kind NewPipe already makes. |
| 3.10 Supply chain | Yes | No new dependencies. The design follows concepts of yt-dlp `ejs` (Unlicense) and SmartTube (GPL-3.0), but no code is copied (plan §8). Google's player JS isn't committed (decision Q6). |
| 3.11 R8 | Yes | JSON is parsed with `JsonElement` like the rest of innertube. Rhino is already kept for NewPipe. Release builds are checked in `prePr`. |
| 3.12 DIAL/cast | No | — |

## 6. Dependencies

- **Merged prerequisites**: `youtube-newpipe`, `innertube`, `auth`, `player-api`, and PR #119 (0.1.1 age-gate
  mapping). `potoken` isn't needed (§2). Its module isn't implemented either: the app binds
  `UnavailablePoTokenProvider`.
- **Gates**: G1 and G2 passed (§4.0, §8.2).
- **Spec and plan amendments**: in this PR: `telvy-plan.md` §3 item 7 (remote JS), §5 risks (n/sig breakage), and
  §7 (task row). With PR-S1: `youtube-newpipe` §3.4 (the factory exposes `streamDeobfuscator`, new
  `NewPipeConfig.playerIdTtl`). With PR-S2: `innertube` §3.2 (`ageGatedPlayback`). With PR-S3: `core-modules`
  (`UnavailableReason.AgeVerificationRequired`, `AgeRestrictedSignedOut`).
- **Shared files**: `AuthenticatedYouTube.kt`, `InnerTubeAuthenticatedYouTube.kt`, `TvParser.kt`,
  `NewPipeYouTubeSourceFactory.kt`, `NewPipeYouTubeSource.kt`, `NewPipeConfig.kt`, `ErrorMapper.kt`,
  `YouTubeModule.kt`, `AppResult.kt`, `Errors.kt`, `strings.xml` (en/ru).
- **Plan §8**: SmartTube and yt-dlp `ejs` are behavioural and conceptual references only; no code is copied.

## 7. Decisions and open questions

The question numbers are kept from the draft so references stay valid.

1. **Q1 — `n` deobfuscation (G1). Decided (user, 2026-12-06), replacing the earlier decision to wait for upstream:**
   "it looks like waiting for the fix will take long; let's go our own way, like SmartTube." Telvy maintains its own
   `n`/sig extractor (§3.3), run in the existing Rhino sandbox with the existing budgets: no network, no Java access,
   only strings in and out. TeamNewPipe/NewPipeExtractor#1339 is still open, and v0.27.1 is still the latest
   release. The earlier wait-for-upstream decision and its "no Telvy-maintained extractor" rule are withdrawn. No
   other JS engine is added, so plan §3 item 7 keeps Rhino as the only engine for player JS.
2. **Q2 — TV PoToken (G2). Decided (user, 2026-12-06), after the spike (§8.2):** no PoToken in this task.
   The TV token per SmartTube (`/tv` `LIVING_ROOM_PO_TOKEN_ID` + `tv_config` request key + BotGuard) can be minted
   and works: it unlocks the anonymous control's ≥ 360p formats. The signed-in URLs play without it. Building it
   would mean implementing `:data:potoken` (an isolated WebView/JCEF runner) for no current gain. If YouTube starts
   requiring `pot` for signed-in TV URLs, `verify` reports `streams rejected: 403` (AC-15), and a follow-up task
   adds the token along the §8.2 recipe.
3. **Q3 — `signatureTimestamp`. Decided (user, 2026-12-06):** `ageGatedPlayback` sends the `signatureTimestamp` of
   the player JS that deobfuscates its URLs (`DeobfuscatingPlayer.signatureTimestamp`, §3.2 step 3), for this call
   only. `startWatchSession` keeps the UTC day number (innertube §7 decision 9 is unchanged for it). The player JS
   is fetched by `PlayerJsDeobfuscator` (§3.3): NewPipe's own copy isn't reachable (`YoutubeJavaScriptExtractor` is
   package-private).
4. **Q4 — Messages. Decided (user, 2026-12-06):** both proposals are accepted (§3.7).
   - (a) An account YouTube hasn't age-verified gets "Confirm your age in your Google account to watch this video."
   - (b) Guests on an age-restricted video get "This content is age-restricted. Sign in to watch it." (text only, no
     new button, shipped with the fallback).
5. **Q5 — Scope of the composite source. Design choice.** The fallback wraps `YouTubeSource` in `:app:shared`
   (§3.6, option b of the draft). Option (a), a fallback inside `PlayerViewModel`, was rejected: the video screen
   calls `videoDetails` too, and it fails the same way for age-gated videos (PR #119 AC-20).
6. **Q6 — Recorded player fixtures. Decided (user, 2026-12-06):** recorded players are pinned by id and SHA-256
   with recorded vectors, and downloaded on demand by the opt-in `playerJsCheck` (§3.4 item 2). They aren't
   committed: the JS is Google's (not ours to relicense under GPL-3.0) and ~0.85 MB gzip per player. Offline
   regression coverage in `prePr` comes from Telvy-written synthetic players (§3.4 item 1). Committing the recorded
   players, even gzip-compressed as test-only resources, was rejected.
7. **Q7 — Anonymous path. Design choice:** the anonymous path keeps NewPipe's deobfuscation (§2). visionOS URLs
   carry no `n`, so #1339 doesn't affect it (§8.1).

## 8. Live checks (structural facts only)

### 8.1 Live check (2026-12-05)

These requests came from a macOS host with a throw-away TV device-flow sign-in (account age-verified per the user).
The token was kept in memory and revoked afterwards. No token, cookie or URL was printed or stored beyond the run.
`sts` is the UTC day number unless noted.

| Request | `playabilityStatus` | `streamingData` | Notes |
|---|---|---|---|
| `eEJ0fZ11P9c`, `tv_samsung`, signed in | `OK` | `formats` + `adaptiveFormats` + `expiresInSeconds`; 37 formats, all `url`, 0 `signatureCipher`, no `serverAbrStreamingUrl`, no HLS/DASH manifest | URLs on `*.googlevideo.com`, already carry `sig`, need `n`, no `pot`; `playbackTracking` present |
| `eEJ0fZ11P9c`, `tv_samsung`, anonymous | `LOGIN_REQUIRED` "Sign in to confirm your age" | — | |
| `eEJ0fZ11P9c`, Cobalt `TVHTML5`, signed in / anonymous | `UNPLAYABLE` "The page needs to be reloaded." / `LOGIN_REQUIRED` | — | |
| `dQw4w9WgXcQ` (control), `tv_samsung`, signed in / anonymous | `OK` | 27 formats, all `signatureCipher`, no SABR | |

Stream fetches (Range GET, no `Authorization`/`Cookie`):

- Signed-in `eEJ0fZ11P9c` URLs (video and audio), raw `n`: **403**.
- The same URLs with `n` solved by yt-dlp's solver for the current **web** player: **403** at offset 0 and mid-file.
  Signed-in control (cipher solved + `n` solved): **403**.
- Anonymous `tv_samsung` control with yt-dlp's own fully resolved URLs and no `pot`: **403** for all itags ≤ 1080p
  and for audio; **206** only for 271, 313, 400, 401. Using the real player `sts` instead of the day number (they
  differed by 4) changed nothing for the manually resolved URLs.
- NewPipeExtractor v0.27.1 `getUrlWithThrottlingParameterDeobfuscated` on the live player, both with NewPipe's own
  Rhino and with Telvy's `TelvyRhinoContextFactory` + `TelvyJavaScriptInterpreter`: `ParsingException` caused by
  `TypeError: Cannot find function set` (TeamNewPipe/NewPipeExtractor#1339).

- The anonymous path isn't affected (2026-12-06, Telvy's `NewPipeYouTubeSource`, live). For a 3-minute, a
  10-minute and a 10-hour video, the visionOS stream URLs carry no `n` parameter. Range GETs at the start, the
  middle and 90 % of the 1080p, 144p and audio streams all returned 206 at about 2–9 MB/s, and the HLS manifests
  returned 200. So #1339 matters only for this task's TV-client URLs.

Conclusions of 8.1 (the second one is corrected by §8.2):

1. The signed-in TV response is usable, with direct/cipher URLs and no SABR.
2. ~~The URLs need a PoToken.~~ §8.2 shows they don't: with `n` solved by the same player version whose `sts` was
   sent, they play without `pot`. The cause of the 8.1 `403`s isn't proven. The likely one is a wrong `n` solution:
   in 8.1, yt-dlp's resolution was applied by hand, while §8.2 solved `n` with the exact player version of the
   request.

### 8.2 Spikes (2026-12-06)

Both spikes ran outside Telvy's code: a JVM harness (Java + Rhino 1.8.1) and the `Telvy_TV_34` emulator via
`dalvikvm`. No user device was used. Tokens were kept in one process's memory and the grant was revoked afterwards
(revoke `200`). Only structural facts and status codes were recorded.

**G1 — own extractor in Rhino.** The harness implemented §3.3 (Kotlin-style lexer, statement filter, candidate
search, whole-player evaluation) in a context with a deny-all `ClassShutter`, `initSafeStandardObjects`,
interpreted mode and a 2000-frame stack.

| Player | sts | Variants | Result |
|---|---|---|---|
| `05692067` (current) | 20788 | `player_ias`, `tv-player-ias` | `n` and sig equal to yt-dlp `ejs` (run in node as an oracle); direct (`alr`/`yes`) solver; 2 candidates, 1 succeeds |
| `28c28ac0`, `b485e332`, `92eef845`, `509ace55`, `13da8ba2`, `6509f6ab`, `a8a2a618`, `3661b2b3` | 20777–20790 | `player_ias`, `tv-player-ias` | 16/16: `n` equal to yt-dlp's published test vectors, sig equal to the `ejs` oracle |
| same players | | `tv-player-ias-tcl` | not supported (out of scope); the spike's regex-based pool search overflowed the stack, hence §3.3's linear lexer |

Cost (current TV player, 2.6 MB): JVM preparation ~0.2 s, evaluation ~0.65 s, one solve ~10–20 ms, ~18 MB retained
after evaluation, transient peak needs a 128–192 MB heap. TV emulator (API 34, `dalvikvm -Xmx128m`): preparation
0.37 s, evaluation 0.75 s, solve 11 ms, correct results. Of ~13 100 top-level statements, ~760 were dropped as side
effects.

**G2 — stream access.** A node harness: BotGuard in jsdom (bgutils-js) for the token, Telvy's Rhino extractor for
`n`/sig, and the `tv_samsung` body from §3.2 with the current player's sts (20788). The UTC day number was 20793.

- TV token recipe (SmartTube concept): `GET /tv` with a Fire TV Cobalt user agent yields `LIVING_ROOM_PO_TOKEN_ID`
  (12 chars) and `visitorData`. `tv_config` yields a 20-char `challengeRequestKey`. `POST /youtubei/v1/att/get`
  (`TVHTML5`) yields the BotGuard challenge. `GenerateIT` returns `200` with a 43 200 s TTL. The token minted for
  `LIVING_ROOM_PO_TOKEN_ID` is 120 chars. The `/tv` page with the Cobalt UA names the ES6 player, and Telvy takes
  the `tv-player-ias` build of the same id.
- Anonymous control `dQw4w9WgXcQ` (27 `signatureCipher` formats, sig and `n` solved): without `pot`, **403** for
  itags 18, 137, 248, 136, 247, 135, 244 and **206** for 243, 133, 242, 160, 278; with the TV `pot`, **206** for
  all. So the token is valid and bound correctly.
- Signed-in `eEJ0fZ11P9c` (`OK`, 37 `url` formats, 0 cipher, no SABR), `n` solved: **206** at offset 0 and mid-file
  for audio 140 and 249 and video 18, 299, 303, 136, 247, 135, 244, 243, 133, 242, 160, 278 (≤ 1080p, mp4 and webm).
  The result was the same in three variants: with `visitorData` + `tvAppInfo.livingRoomPoTokenId` +
  `serviceIntegrityDimensions.poToken` and `pot` on the URL, without `pot`, and with none of them.

### 8.3 In-app measurements (implementation, 2026-12-06)

`Telvy_TV_34` emulator (API 34, 2 GB RAM, `dalvik.vm.heapgrowthlimit` 192m, no `largeHeap`, no Rhino memory cap),
`fossBenchmarkRelease` (R8, not debuggable, `speed-profile` compiled), signed in with the user's age-verified account,
`eEJ0fZ11P9c`. Only timings and sizes were recorded.

- **Pass criterion (AC-18).** The current player (`05692067`, `tv-player-ias`, 13 849 top-level statements, 915
  dropped as side effects, 2 solver candidates) prepares without `OutOfMemoryError` within the default heap; the Rhino execution, the
  part under `scriptTimeout`, stays below 5 s; the transient heap peak stays below `heapgrowthlimit`; and the video
  plays. **Result: passed.**
- Preparation (fetch + preprocess + compile + execute + self-check): 1.06–1.2 s on a quiet host, 3.6–7.8 s while the
  host was loaded (macOS endpoint-security agents and parallel builds, load average 5–80). Of that: fetch + preprocess
  0.44–1.1 s, Rhino compile 0.35–4.5 s, execution 0.16–2.4 s. The Rhino compile (parsing 2.6 MB) isn't under `scriptTimeout`. So the
  "preparation < `scriptTimeout`" target of AC-18 holds on a quiet host only; on a loaded emulator it doesn't.
  Rhino's parser, compiler and interpreter are added to the app's Baseline Profile so the first preparation after an
  install doesn't run them in ART's interpreter.
- Heap: the app's used heap rises from 17–32 MiB to a peak of 131–138 MiB during evaluation (≈ 105–120 MiB
  transient) and falls back after GC. `NewPipeConfig.playerJsHeapHeadroom` defaults to 128 MiB: with less free heap
  (after one GC) the deobfuscator fails fast with `Unavailable(Unsupported, "player js <id>: heap")` instead of risking
  an OOM.
- A debuggable build is 4–5× slower (22 s for the first preparation, once over `scriptTimeout` → `Security`). Debug
  builds aren't representative for this path.
- End to end: the video screen shows the title from `next` (§3.2 step 6 amendment), playback starts at ≤ 1080p
  with audio, and a seek to 4:56:18 of 9:24:45 keeps playing. The guest sees "This content is age-restricted. Sign in
  to watch it." (AC-2). Related items stay "age-restricted" as before (§2).

