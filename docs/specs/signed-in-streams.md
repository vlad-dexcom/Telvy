# Spec: signed-in-streams

Task `signed-in-streams` (user request, 2026-12-05, after release 0.1.1): play **age-restricted** videos for a
signed-in user by resolving them through the account's YouTube TV (`TVHTML5`) `player` response when the anonymous
NewPipe extraction is age-gated. Reported case: `eEJ0fZ11P9c` ("WMP | 10 СЕЗОН | ГРАНД-ФИНАЛ") fails in Telvy.
NewPipeExtractor v0.27.1 asks only the anonymous visionOS client, and YouTube answers `LOGIN_REQUIRED` "Sign in to
confirm your age". PR #119 (0.1.1) maps that to `Unavailable(AgeRestricted)` instead of "not found". This task
builds on `youtube-newpipe` ([spec](youtube-newpipe.md): `YouTubeSource`, Rhino sandbox §3.4, error mapping, AC-20),
`innertube` ([spec](innertube.md): TV client, `player` call in `startWatchSession`, call lifecycle §3.3, §7 decision 9),
`potoken` ([spec](potoken.md): isolated BotGuard runner, §2 and §7 decision 11), `auth` ([spec](auth.md)) and
`player-api` ([spec](player-api.md): `StreamInfo` M1–M4, `SourceExpired` refresh).

Status: **accepted, implementation blocked on two gates** (§4.0: G1 upstream `n` fix, G2 TV PoToken spike). The user
decided Q1, Q3 and Q4 (2026-12-06); decisions are in §7. The live check (§8) answered the original open
questions: the signed-in TV response carries direct stream URLs (no SABR), but those URLs **need a TV PoToken** and
**a working `n` deobfuscator**. Telvy has neither today. The implementation PRs start only after both gates pass
(§4.0). They must reference the `AC-n` IDs below in test names or KDoc and in their descriptions.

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
| `:data:youtube-api` | `AgeGatedPlayback` result type, `StreamDeobfuscator` contract, `AuthenticatedYouTube.ageGatedPlayback`, `PoTokenClient.Tv` (§3.1). |
| `:data:youtube-innertube` | Authenticated TV `player` with `signatureTimestamp`, `visitorData`, `tvAppInfo.livingRoomPoTokenId`; parse `streamingData` and `videoDetails`; validate, deobfuscate and add `pot` to URLs; map to `StreamInfo` + `VideoDetails` (§3.2). |
| `:data:youtube-newpipe` | `NewPipeStreamDeobfuscator`: NewPipe's `YoutubeJavaScriptPlayerManager` in the existing Rhino sandbox, strings only (§3.3). |
| `:data:potoken` | TV token: TV BotGuard challenge, token bound to the `/tv` page's `livingRoomPoTokenId` (separate spec amendment, §3.4, §6). |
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
- Fixing the `n` deobfuscation in Telvy: no Telvy-maintained `n` extractor and no other JS engine (decision Q1). The
  fix comes from an upstream NewPipeExtractor release (G1).
- Persisting anything: the fallback result lives in memory only.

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
 * Deobfuscates YouTube stream URLs with the current player JS. Implementations run the JS only in the plan §3.7
 * sandbox and receive nothing but these strings: no headers, tokens or account data.
 */
public interface StreamDeobfuscator {
    /** `signatureTimestamp` of the player JS that [deobfuscate] uses for [video]; sent with the `player` call. */
    public suspend fun signatureTimestamp(video: VideoId): AppResult<Int>

    /**
     * For each entry: applies the `s` signature (if any) as parameter `sp` (default `signature`), then replaces `n`.
     * Returns the URLs in input order. Failure if any `n` or `s` cannot be transformed. Never logs inputs or outputs.
     */
    public suspend fun deobfuscate(video: VideoId, urls: List<CipheredUrl>): AppResult<List<String>>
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

`PoTokenClient` gets `Tv` (potoken amendment, §3.4). `PoTokenResult` gets an optional
`bindingId: String? = null`: the `livingRoomPoTokenId` the TV token is bound to. It is redacted in `toString()` like
the other fields.

### 3.2 `:data:youtube-innertube` — `ageGatedPlayback`

One call, in the existing call lifecycle (innertube §3.3: account snapshot, `AuthAccountKey`, post-response account
check, `KeyedMutex` keyed by `("ageGated", account, video)`):

1. Guest: `Failure(AuthRequired(NotSignedIn))` with no request (AC-2).
2. `deobfuscator.signatureTimestamp(video)`, then `poTokens.poToken(video, PoTokenClient.Tv)`. Either failure returns
   that failure with no `player` request (AC-9).
3. `POST /youtubei/v1/player` with the existing `player = true` body (`tv_samsung` identity,
   [`TvClient.Player`](../../data/youtube-innertube/src/commonMain/kotlin/tv/telvy/data/youtube/innertube/TvClient.kt)),
   plus:
   - `context.client.visitorData` = `PoTokenResult.visitorData`;
   - `context.client.tvAppInfo.livingRoomPoTokenId` = `PoTokenResult.bindingId`;
   - `playbackContext.contentPlaybackContext.signatureTimestamp` = the value from step 2 (not the day number, decision Q3);
   - `contentCheckOk = true`, `racyCheckOk = true`.
   The Cobalt identity isn't used: it answers `UNPLAYABLE` "The page needs to be reloaded" (§8).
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
   - Every kept URL goes through `deobfuscator.deobfuscate` in one batch, then gets `pot=<streamingDataPoToken>`.
   - Mapping to `VideoStream`/`AudioStream` follows the NewPipe mapper's rules for `mimeType`/codecs, `width`,
     `height`, `fps`, `bitrate`, HDR (`colorInfo`), `audioTrack`, `initRange`/`indexRange`, `contentLength`, `itag`,
     so the player's track selection behaves the same.
   - `expiresAt` = response time + `streamingData.expiresInSeconds` (M3). `requestHeaders` = `User-Agent` of
     `TvClient.Player` only. `duration` from `videoDetails.lengthSeconds`. `isLive` from
     `videoDetails.isLiveContent` && `isLive`. `subtitles`, `storyboard` empty.
6. Details from `videoDetails`: `title`, `author` + `channelId` → `ChannelRef`, `lengthSeconds`, `viewCount`,
   `shortDescription` (plain text), `thumbnail.thumbnails`, `keywords` → `tags`, `isLiveContent`. `likeCount`,
   `channel`, `category` are null; `chapters` empty; `isUpcoming = false`. A missing `videoId`/`title`, or a
   `videoId` other than the requested one, is `Parsing` (AC-8).
7. The response is never logged and never kept beyond building the result. `playbackTracking` is ignored here:
   `startWatchSession` keeps making its own call, unchanged.

### 3.3 `:data:youtube-newpipe` — `NewPipeStreamDeobfuscator`

`public class NewPipeStreamDeobfuscator internal constructor(...) : StreamDeobfuscator`. Exposed by
`NewPipeYouTubeSourceFactory.create` next to the source, sharing its downloader, its Rhino `ContextFactory` and
NewPipe's external interpreter (youtube-newpipe §3.4, AC-32…34).

- `signatureTimestamp` → `YoutubeJavaScriptPlayerManager.getSignatureTimestamp(videoId)`.
- `deobfuscate` → `deobfuscateSignature` and `getUrlWithThrottlingParameterDeobfuscated` on the extractor's IO
  thread, under the existing extraction concurrency limit.
- Exceptions map through `ErrorMapper` with the URL removed from the message (AC-4).
- Inputs are only URL strings and `s` values. The class has no reference to the authenticated client, tokens or
  account (AC-3).

### 3.4 `:data:potoken` — TV token (amendment, own spec PR)

The TV token differs from today's web tokens (§8, SmartTube `TvPoTokenProvider`):

- Its source is the `https://www.youtube.com/tv` page config, fetched by the isolated pipeline's cookie-less client
  with the TV user agent: `visitorData`, `livingRoomPoTokenId`, the TV BotGuard `challengeRequestKey` and, if
  present, the challenge.
- BotGuard runs in the existing isolated runner (plan §3.7) with the TV request key. One token is minted for
  `livingRoomPoTokenId` and serves both as `playerRequestPoToken` and `streamingDataPoToken`.
- `PoTokenResult(visitorData, token, token, expiresAt, bindingId = livingRoomPoTokenId)`. It's cached until
  `expiresAt`, and `invalidate()` drops it with the others.
- This supersedes potoken §2 "Tokens for signed-in sessions … not needed in MVP" **only** for this TV token. The
  token is anonymous (bound to the `/tv` page's visitor, not to `dataSyncId`), and it's sent with the authenticated
  `player` request. Whether YouTube accepts that combination is gate G2 (§4.0).

The details (host allow-list additions, challenge parsing, ACs) belong in the `potoken` amendment. This spec only
fixes the contract above.

### 3.5 `:data:youtube-testing`

- `FakeAuthenticatedYouTube.ageGatedPlayback` returns a configured result and counts calls.
- `FakeStreamDeobfuscator` is identity-like: it appends `&n=done`, applies `sp`, and fails on demand.
- `FakePoTokenProvider` supports `PoTokenClient.Tv` with a `bindingId`.
- Synthetic `player` fixtures:
  - `age-gated-ok-url`: direct `url`s, `sig` present.
  - `age-gated-ok-cipher`: `signatureCipher` only.
  - `age-gated-sabr-only`.
  - `age-gated-verify`: `LOGIN_REQUIRED` for an account that isn't age-verified.
  - `age-gated-bot-check`.
  - `age-gated-foreign-host`: a non-googlevideo URL.
  The fixtures are generated like the `innertube` ones: no real tokens, URLs, account or personal data.

### 3.6 `:app:shared` — `SignedInFallbackYouTubeSource`

`internal class SignedInFallbackYouTubeSource(anonymous: YouTubeSource, authenticated: AuthenticatedYouTube,
deobfuscator: StreamDeobfuscator, auth: AuthRepository, poTokens: PoTokenProvider, clock: Clock) : YouTubeSource`
(identity = `auth.activeAccount`). It is bound in Koin in
place of the `LazyYouTubeSource` it wraps. All methods except `videoDetails` and `streams` delegate unchanged.

`videoDetails(id)` and `streams(id, refresh)`:

1. Call `anonymous`. Return its result unless it is `Failure(Unavailable(AgeRestricted))`.
2. No active account: return `Failure(Unavailable(AgeRestrictedSignedOut))` with the anonymous message (AC-2).
3. Otherwise, `authenticated.ageGatedPlayback(id, deobfuscator)` runs **once** per (account, video). The player
   calls `videoDetails` and `streams` concurrently, so both share one in-flight call: single-flight by
   `(accountId, id)`.
4. The result is cached in memory per `(accountId, id)` until `streams.expiresAt` (max 32 entries, LRU). The cache
   is dropped when the active account changes (AC-7).
5. `streams(id, refresh = true)` evicts the entry, calls `poTokens.invalidate()` if the cached streams carried a
   `pot`, and resolves again. It doesn't re-ask `anonymous` for an id already known to be age-gated in this session
   (AC-5).
6. Fallback failure: return it. `AuthRequired` and `Unavailable(AgeVerificationRequired|BotCheck|Unsupported)` pass
   through, and anything else (network, parsing, deobfuscation) is returned as is. **Never** `NotFound` (AC-5).
   Each fallback failure logs one line: `Age-gated fallback failed: <ErrorClass>` (AC-4).

### 3.7 Strings and errors (decision Q4)

Two additive `UnavailableReason` values (`:core:common`), mapped in `core/ui` `Errors.kt`:

| Reason | When | en | ru |
|---|---|---|---|
| `AgeVerificationRequired` | the signed-in fallback is refused for an account YouTube hasn't age-verified (§3.2 step 4) | "Confirm your age in your Google account to watch this video." | «Подтвердите возраст в аккаунте Google, чтобы смотреть это видео.» |
| `AgeRestrictedSignedOut` | a guest gets the anonymous age gate (§3.6 step 2) | "This content is age-restricted. Sign in to watch it." | «У этого контента возрастные ограничения. Войдите в аккаунт, чтобы смотреть его.» |

These are text only: no new button. `AgeRestricted` keeps "This content is age-restricted." for a signed-in user
whose fallback fails for another reason (§3.2 step 4), where signing in wouldn't help. The guest hint ships only
with the fallback (PR-S3). Before that, signing in wouldn't make the video play, so `:data:youtube-newpipe` keeps
returning `AgeRestricted` as PR #119 does.

## 4. Acceptance criteria

### 4.0 Gates and implementation PRs

- **G1 (`n` deobfuscation):** NewPipeExtractor's `getUrlWithThrottlingParameterDeobfuscated` works on the live player
  JS inside Telvy's Rhino sandbox. Today it fails with `TypeError: Cannot find function set` (§8;
  TeamNewPipe/NewPipeExtractor#1339 is open). The gate passes only with a NewPipe release that fixes it
  (decision Q1); the upgrade follows youtube-newpipe AC-37.
- **G2 (TV PoToken):** a manual spike with a signed-in, age-verified account shows Range GETs that return `206`. It
  uses a TV token minted per §3.4, an `n` solved per G1, and a request ≤ 1080p plus audio of `eEJ0fZ11P9c`. The
  result goes in the potoken amendment PR (Q2).
- PR-S1: `:data:youtube-api`, `:data:youtube-innertube`, `:data:youtube-newpipe`, `:data:youtube-testing` (AC-1…AC-11
  data parts). PR-S2: `potoken` TV token (own spec amendment). PR-S3: `:app:shared` wiring, `:core:*` reason and
  strings (AC-1, AC-2, AC-5, AC-7, AC-12, AC-13). PR-S3 needs PR-S1 and PR-S2.

### 4.1 Behaviour

- **AC-1** Fallback plays. With `FakeYouTubeSource` failing `Unavailable(AgeRestricted)` for both calls and a
  signed-in fake account, `videoDetails` and `streams` succeed from **exactly one** `ageGatedPlayback` call, even
  when both are called concurrently. Manual (PR-S3): `eEJ0fZ11P9c` plays on the TV emulator and on Desktop with an
  age-verified account, video ≤ 1080p and audio, including a seek past the middle.
- **AC-2** Guest. The same anonymous failure without an account returns `Unavailable(AgeRestrictedSignedOut)`
  (player text per §3.7, en/ru resource test), with zero
  `ageGatedPlayback`, `poToken` and deobfuscator calls. `ageGatedPlayback` called directly as a guest returns
  `AuthRequired(NotSignedIn)` with no HTTP request.
- **AC-3** No auth on streams. In PR-S1 tests, no request issued through the NewPipe downloader, and no URL or header
  in the resulting `StreamInfo`, carries `Authorization` or `Cookie`. `StreamInfo.requestHeaders` contains only
  `User-Agent`. The deobfuscator receives only `CipheredUrl` strings (verified by a recording fake). Manual (PR-S3):
  a proxy capture of `*.googlevideo.com` traffic during AC-1 shows neither header.
- **AC-4** Logs. With `RecordingLogSink`, a successful and a failing fallback log no stream URL, `n`/`s`/`sig`/`pot`
  value, `visitorData`, `livingRoomPoTokenId`, token or response body. The token values come from the fixtures,
  scanned as in innertube AC-30. `toString()` of `AgeGatedPlayback`, `CipheredUrl` and `PoTokenResult` is redacted.
- **AC-5** Errors. Fallback failures come back as in §3.6 step 6, never `Unavailable(NotFound)`. `refresh = true` on
  a cached age-gated id re-runs only the fallback and invalidates the PoToken cache when the old streams carried a
  `pot`.
- **AC-6** URL validation. Formats whose URL isn't `https` on `*.googlevideo.com` are dropped
  (`age-gated-foreign-host`). Cipher fixtures produce `sp`-named signature params. Every kept URL ends with exactly
  one `pot`.
- **AC-7** Account isolation. A result cached for account A is never returned after switching to B or signing out:
  the cache is cleared and the next call is pinned to B. An `ageGatedPlayback` whose account changes mid-call is
  discarded (innertube post-response check). `AgeGatedPlayback.accountId` matches the account that made the call.
- **AC-8** Parsing. A response whose `videoDetails.videoId` differs from the requested id, or whose `title` is
  missing, is `Parsing`. Mapping of the `age-gated-ok-*` fixtures matches expected `VideoStream`/`AudioStream` lists
  (codec, size, fps, HDR, ranges, `itag`, track type) and `expiresAt` = now + `expiresInSeconds`.
- **AC-9** Prerequisites. If `signatureTimestamp` or `poToken(…, Tv)` fails, no `player` request is made and the
  failure is returned. The `player` body carries the deobfuscator's `signatureTimestamp`, `visitorData` and
  `tvAppInfo.livingRoomPoTokenId` from the same `PoTokenResult`.
- **AC-10** Status mapping per the §3.2 step 4 table, one test per row (`age-gated-bot-check`, `UNPLAYABLE`, `ERROR`,
  missing status).
- **AC-11** SABR only. `age-gated-sabr-only` → `Unavailable(Unsupported)`. No URL of it reaches `StreamInfo`.
- **AC-12** Not age-verified. `age-gated-verify` → `Unavailable(AgeVerificationRequired)`. The player shows the
  §3.7 text (en/ru resource test). A signed-in fallback that fails with `AgeRestricted` never shows the guest
  "Sign in to watch it." text.
- **AC-13** No regressions. All existing `YouTubeSourceContract` cases pass for `SignedInFallbackYouTubeSource` over
  the fake. Non-age-gated videos make no authenticated request (counted on the fakes). `PlayerViewModel` tests pass
  unchanged.

### 4.2 Manual checks (PR-S3 description; need the user's own age-verified account)

1. AC-1 on the TV emulator (`adb -s emulator-…`, never a physical device) and on Desktop.
2. AC-3 proxy capture.
3. Sign out while the video plays. The next open shows the guest error (AC-2).
4. Leave the player for longer than `expiresAt`, then seek. A `SourceExpired` refresh resumes playback (AC-5).

## 5. §3 security checklist

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | Yes | One more call to an existing endpoint (`/youtubei/v1/player`) through the existing InnerTube client. Stream URLs are accepted only as `https` on `*.googlevideo.com` (AC-6). The TV config fetch (`/tv`) belongs to the potoken amendment, through its cookie-less client. |
| 3.2 Tokens | Yes | No new OAuth handling: `GoogleAuth` attaches the active account's token. PoTokens stay redacted `PoToken` values, in memory only (AC-4). |
| 3.3 Auth header isolation | Yes | `Authorization` goes only to `www.youtube.com` through the existing allow-list. The deobfuscator and the NewPipe downloader never see the authenticated client, and stream requests carry no `Authorization`/`Cookie`; `StreamInfo` forbids them by construction (AC-3). Per-account pinning and cache reset (AC-7). |
| 3.4 Backups | Yes | Nothing is written to disk. |
| 3.5 Android components | No | — |
| 3.6 Updates | No | — |
| 3.7 Remote JS | Yes | Player JS runs only in NewPipe's Rhino sandbox (G1, §3.3). BotGuard runs only in the isolated runner (§3.4). No other JS engine and no Telvy-maintained `n` extractor is added (decision Q1). |
| 3.8 Logs | Yes | No stream URLs, `n`/`s`/`sig`/`pot`, `visitorData`, `livingRoomPoTokenId`, tokens or bodies. One error-class line per failure (AC-4). |
| 3.9 Privacy | Yes | The fallback runs only for the signed-in user's own request to play a video that YouTube age-gates. It sends the anonymous `/tv` `visitorData` with the account's request, which links that throw-away visitor to the account at YouTube only. Guests send nothing new (AC-2). |
| 3.10 Supply chain | Yes | No new dependencies in PR-S1/S3. A NewPipe upgrade for G1 follows youtube-newpipe AC-37 (pinned tag, verification metadata). |
| 3.11 R8 | Yes | JSON is parsed with `JsonElement` like the rest of innertube. Release builds are checked in `prePr`. |
| 3.12 DIAL/cast | No | — |

## 6. Dependencies

- **Merged prerequisites**: `youtube-newpipe`, `innertube`, `potoken`, `auth`, `player-api`, and PR #119 (0.1.1
  age-gate mapping).
- **Gates**: G1 (NewPipe `n` fix, TeamNewPipe/NewPipeExtractor#1339) and G2 (TV PoToken spike), §4.0.
- **Spec amendments**: `potoken` §2 and §7 decision 11 (TV token, own PR, §3.4); `youtube-newpipe` §3.4
  (deobfuscator exposed by the factory); `innertube` §3.2 (`ageGatedPlayback`); `core-modules`
  (`UnavailableReason.AgeVerificationRequired`, `AgeRestrictedSignedOut`); `telvy-plan.md` §7 (task row, this PR).
- **Shared files**: `AuthenticatedYouTube.kt`, `PoToken.kt`, `InnerTubeAuthenticatedYouTube.kt`, `TvParser.kt`,
  `NewPipeYouTubeSourceFactory.kt`, `YouTubeModule.kt`, `AppResult.kt`, `Errors.kt`, `strings.xml` (en/ru).
- **Plan §8**: SmartTube is a behavioural reference only (client order, TV token binding); no code is copied.

## 7. Decisions and open questions

The question numbers are kept from the draft so references stay valid.

1. **Q1 — `n` deobfuscation (G1). Decided (user, 2026-12-06):** wait for the upstream NewPipeExtractor fix
   (TeamNewPipe/NewPipeExtractor#1339) and upgrade. Telvy maintains no `n` extractor of its own and adds no other JS
   engine; plan §3.7 is unchanged. NewPipeExtractor v0.27.1 (latest) can't run the current player's `n` function
   (§8). Until a release fixes it, the task stays blocked.
2. **Q2 — TV PoToken (G2). Open.** The §8 checks show that TV-client stream URLs without `pot` return 403 for every
   format ≤ 1080p and for audio. The anonymous `tv_samsung` control returned 206 only for itags 271, 313, 400 and 401.
   It's unverified whether a TV token per §3.4 unlocks the **signed-in** URLs. The spike (G2) answers it. If it
   doesn't, this task stops, and the age-restricted message (PR #119) stays the final behaviour.
3. **Q3 — `signatureTimestamp`. Decided (user, 2026-12-06):** `ageGatedPlayback` sends the `signatureTimestamp` of
   the player JS that NewPipe deobfuscates with (`StreamDeobfuscator.signatureTimestamp`, §3.2 step 3), for this call
   only. `startWatchSession` keeps the UTC day number (innertube §7 decision 9 is unchanged for it). NewPipe already
   fetches the player JS for the anonymous path, so nothing new is fetched for the `sts`.
4. **Q4 — Messages. Decided (user, 2026-12-06):** both proposals are accepted (§3.7).
   - (a) An account YouTube hasn't age-verified gets "Confirm your age in your Google account to watch this video."
   - (b) Guests on an age-restricted video get "This content is age-restricted. Sign in to watch it." (text only, no
     new button, shipped with the fallback).
5. **Q5 — Scope of the composite source. Design choice.** The fallback wraps `YouTubeSource` in `:app:shared`
   (§3.6, option b of the draft). Option (a), a fallback inside `PlayerViewModel`, was rejected: the video screen
   calls `videoDetails` too, and it fails the same way for age-gated videos (PR #119 AC-20).

## 8. Live check (2026-12-05, structural facts only)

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
- The same URLs with `n` solved by yt-dlp's solver for the current web player: **403** at offset 0 and mid-file.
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

Conclusions:

1. The original Q1: the signed-in TV response is usable, with direct/cipher URLs and no SABR.
2. The original Q2: the URLs need a PoToken. Today's `potoken` provider mints web tokens bound to `visitorData` and
   has no TV token, so the existing session token doesn't apply. SmartTube marks `TV` and `TV_SAMSUNG` as
   TV-PoToken-required and mints a token bound to the `/tv` page's `livingRoomPoTokenId`, which §3.4 follows.
