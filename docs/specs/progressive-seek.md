# Spec: progressive-seek

Task `progressive-seek` (user request, 2026-12-01): "еще нужно добавить прогрессивную перемотку для длинных видео".
In English: add progressive (accelerating) seeking for long videos.
It changes the seek input of `:feature:player-ui` defined by features-public ([spec](features-public.md) §3.7.4,
AC-32, decision 16) and player-overlay-restyle ([spec](player-overlay-restyle.md) §3.4, §3.8), keeps the
performance rules of tv-performance ([spec](tv-performance.md) F3/F4, AC-20/AC-21; player-overlay-restyle §3.9.1),
and the recording rules of library ([spec](library.md) §3.7, AC-30) and innertube ([spec](innertube.md) watch
session pings).
Status: **accepted**. The user decided every open question (2026-12-01); decisions are in §7. The implementation PRs must reference the `AC-n`
IDs below in test names or KDoc (for example `progressiveSeekAc4HoldCommitsOnce`) and in their descriptions.

## 0. What exists today

- **One fixed step.** `PlayerViewModel.SeekStep = 10.seconds` (features-public decision 16). Every seek input calls
  `seekBy(±SeekStep)` at once:
  - overlay hidden: Left/Right (`PlayerKeyHandler.onKeyDown` → `PlayerActions.seekHidden`), plus `SEEK_FLASH`;
  - overlay visible: Left/Right on the focused `SEEK_BAR` (`SeekBar.onKeyEvent`, every `KeyDown`);
  - any state except a menu: Media Fast-forward/Rewind and `L`/`J`;
  - the Replay10/Forward10 buttons, and the Phone double-tap on the left/right third.
- **A held key seeks on every auto-repeat.** Android TV remotes repeat a held D-pad key about every 50 ms after
  ≈ 400 ms (Desktop: the OS key repeat). Each repeat is a real `seekBy(±10 s)`: ≈ 20 player seeks per second, each
  with a decoder flush and rebuffer on a weak TV, and each one forwarded to `PlaybackRecording.onSeek`, which sends
  an immediate watch-time seek ping when signed in (innertube watch session). Holding moves at ≈ 200 s per second;
  reaching the middle of a 2 h video takes ≈ 18 s of holding or ≈ 360 presses.
- **Seek feedback.** Overlay hidden: `SEEK_FLASH` (thin bar + time, 1.5 s). Overlay visible: the bar and `TIME`.
  Neither shows how far a seek went. TV key hints show "◀ ▶ Seek 10 s" while `SEEK_BAR` is focused.
- **Progress** is `PlayerViewModel.progress`, outside `PlayerUiState`; the overlay and `SEEK_FLASH` stay composed
  (tv-performance AC-20/AC-21).
- **Remote control** sends absolute `SeekTo(position)` only (remote-control §3.3); it does not use steps.
- **Storyboards.** NewPipeExtractor v0.27.1 exposes `StreamInfo.getPreviewFrames(): List<Frameset>` (sprite sheet
  URLs on `i.ytimg.com`, frame size, grid, `durationPerFrame`, `getFrameBoundsAt(ms)`). Telvy's `StreamInfo`
  (`:core:model`) does not map them, so no seek thumbnails exist.

References:

- **SmartTube** (`PlaybackTransportRowPresenter`): a held key moves a preview position and commits on release
  (`onSeekFinished`); the increment starts at the user's seek interval (setting: 1, 2, 3, 5, 7, 10, 15, 20, 30 or
  60 s, default 10 s) and is multiplied by 1.5 after every second held, with no cap and no dependence on the video
  length. Storyboard thumbnails above the bar (sprite crop). No "+N" indicator.
- **YouTube on TV**: Left/Right with the controls hidden seek 10 s; holding scrubs with storyboard thumbnails and
  accelerates; playback jumps once to the chosen position.

## 1. Goal

A held seek key on a long video reaches any position in a few seconds, with exactly **one** player seek and one
history seek per gesture, and the user sees where it will land before it lands:

| Input | Today | After this task |
|---|---|---|
| Tap (press and release before 400 ms) | `seekBy(±10 s)` on `KeyDown` | `seekBy(±10 s)` on `KeyUp` (one command, as today) |
| Hold | `seekBy(±10 s)` on every auto-repeat (≈ 20 seeks/s, ≈ 200 s per second) | a **scrub**: a preview position moves on its own clock with an accelerating step, capped by the video length; one `seekTo(preview)` on release |
| Feedback | bar + time | bar, thumb and time follow the preview, plus a `SEEK_DELTA` pill ("» +4:30 · 1 min") above the preview point |
| History / watch session | one `onSeek` per repeat | one `onSeek` per gesture |
| Thumbnails | none | storyboard frame above the preview point (PR-2, §3.9) |

## 2. Out of scope

- Phone: double-tap seeking stays `seekBy(∓10 s)` per double-tap; no drag-to-scrub on the video or the bar (§7 decision 5).
- Touch/mouse on the seek bar: tap/click-to-seek is unchanged; no drag scrubbing.
- Replay10/Forward10 buttons: unchanged (one `seekBy(∓10 s)` per activation).
- Remote-control protocol: no new commands; the phone app's absolute `SeekTo` is unchanged (§3.6).
- User settings for steps or acceleration (§7 decision 4). The constants live in `ProgressiveSeek` (§3.1).
- Chapter snapping and chapter jumps (§7 decision 3; player-overlay-restyle decision 9 stays).
- Playback speed changes while scrubbing (YouTube Phone "hold for 2×"): not this task.
- Pausing playback while scrubbing: playback state is never changed by a scrub (§3.3).

## 3. Public interfaces

All of PR-1 is in `:feature:player-ui` (`commonMain`); `:core:ui` and `:core:resources` get additive icons and
strings. Names are normative; helper shapes may change if this spec is updated in the same PR.

### 3.1 Step model (pure, `commonMain`)

```kotlin
internal object ProgressiveSeek {
    val TapStep: Duration = PlayerViewModel.SeekStep   // 10 s
    val HoldDelay: Duration = 400.milliseconds         // key still down after this → hold
    val Tick: Duration = 250.milliseconds              // preview advances once per tick while holding
    val LevelUp: Duration = 1.seconds                  // one ladder level per second held
    val Ladder: List<Duration> = listOf(10.seconds, 30.seconds, 1.minutes, 2.minutes, 5.minutes, 10.minutes)
    const val CapFraction: Double = 0.02               // a step never exceeds 2 % of the duration…
    val EndMargin: Duration = 5.seconds                // a hold never moves the preview past duration − 5 s

    /** Step for a hold that has lasted [held] (measured from hold start), for an item of [duration]. */
    fun step(held: Duration, duration: Duration): Duration
}
```

- `level = min(floor(held / LevelUp), Ladder.lastIndex)`; `cap = max(TapStep, duration × CapFraction)`;
  `step = min(Ladder[level], cap)`. The step is never below `TapStep` and never above 10 min.
- Speed while holding is `step × 4` per second (one step per `Tick`). At the cap the preview moves 8 % of the
  video per second, so any video is crossed in ≈ 12.5 s plus the ramp; videos up to 8:20 never go faster than
  40 s per second.

| Duration | Cap | Steps by second held (0 s, 1 s, 2 s, 3 s, 4 s, ≥ 5 s) | Hold time to cross the whole video |
|---|---|---|---|
| 3 min | 10 s | 10 s throughout | 4.5 s |
| 10 min | 12 s | 10, 12, 12 … | ≈ 13 s |
| 30 min | 36 s | 10, 30, 36, 36 … | ≈ 14 s |
| 2 h | 2:24 | 10 s, 30 s, 1 min, 2 min, 2:24 … | ≈ 15 s |
| 10 h | 10 min | 10 s, 30 s, 1, 2, 5, 10 min | ≈ 20 s |

### 3.2 View model (`PlayerViewModel`, additive)

```kotlin
/** A seek gesture in progress (overlay hidden or visible). Not part of PlayerUiState (tv-performance F3). */
public data class SeekScrub(
    val origin: Duration,      // playback position when the gesture started
    val target: Duration,      // preview position; the commit seeks here
    val forward: Boolean,      // direction of the latest key
    val step: Duration,        // current step (TapStep until the hold starts)
    val holding: Boolean,      // true once HoldDelay passed with the key still down
) { val delta: Duration get() = target - origin }

public val scrub: StateFlow<SeekScrub?>

public fun seekPress(forward: Boolean)  // a seek key went down (not an auto-repeat)
public fun seekRelease()                // the gesture's key went up: commit
public fun cancelScrub()                // drop the preview without seeking
```

- `seekPress` on a live item, with an unknown duration, or while `released` falls back to today's behaviour
  (`seekBy(±TapStep)` at once) and starts no scrub (§3.5).
- The timer (hold start after `HoldDelay`, then one step per `Tick`) runs in `viewModelScope`, so tests use
  virtual time and the remote's repeat rate does not matter. Auto-repeat `KeyDown`s are ignored by the key handlers.
- `seekBy`, `seekTo`, `startOver`, `skipSegment` and the remote target's commands first cancel an active scrub.

### 3.3 Gesture rules

1. **Press** (`KeyDown`, not a repeat): `scrub = SeekScrub(origin = position, target = clamp(position ± TapStep),
   step = TapStep, holding = false)`. Nothing is sent to the controller.
2. **Hold**: if the key is still down `HoldDelay` after the press, `holding = true` and the hold clock starts; then
   on every `Tick` `target += ±step(held, duration)`, clamped to `[0, duration − EndMargin]` (to `[0, duration]` when
   `duration ≤ EndMargin`). `origin` stays fixed while playback goes on, so `delta` is "how far from where I started".
3. **Release** (`KeyUp` of the gesture's latest key):
   - not holding (a tap): `seekBy(±TapStep)` — the same single command as today (AC-32 unchanged);
   - holding: `seekTo(target)` — one command; with `target == origin` nothing is sent.
   Then `scrub = null`. Each path records exactly one `onSeek` through the existing `recordSeek`.
4. **Direction change**: a press of the opposite key while a gesture is active continues it from `target` with the
   other direction, `step = TapStep` and the hold clock restarted (the step resets). Only the latest key's release
   commits; the earlier key's `KeyUp` is consumed and ignored.
5. **Other input during a gesture**: Back/`Esc` cancels the scrub (no seek) and does nothing else (its `KeyUp` is
   consumed). The same holds for a platform Back that does not arrive as a key event (Android 16+, API 36:
   `OnBackPressedDispatcher`, features-public §3.7.4): `PlayerKeyHandler.hasBackStep` is true while
   `scrub != null`, so the player's `ScreenBackHandler` is enabled even with the overlay hidden, and
   `PlayerKeyHandler.onBack` cancels the scrub first and does nothing else (no menu/overlay/fullscreen step, no pop).
   When API 36 delivers one Back both as `KeyDown`/`KeyUp` and through the dispatcher, the existing
   `BackPressTracker` de-duplication (`:app:shared` `PlatformBack.kt`) makes it one Back: it cancels the scrub
   only, and the second delivery is dropped (it must not hide the overlay or leave the player). If the window loses
   focus between that Back's `KeyDown` and `KeyUp` (PR-2, #87 follow-up), `PlayerKeyHandler.onWindowFocusLost`
   forgets the press, so the next Back acts normally instead of being swallowed. Any other key in the §3.7.4 table (Center/Enter, Up/Down, Media Play/Pause, Next, `F`) first commits
   the scrub as on release, then acts as usual. A remote command (`Play`/`Pause`/`SeekTo`/`Stop`) cancels the scrub,
   then is applied (the remote's absolute target wins).
6. **Interruptions**: the scrub is **committed** when the window loses focus (Desktop: a `KeyUp` may never arrive)
   or the player root loses focus to another element of the player, and **cancelled** when a modal takes focus
   during a hold (`LocalModalOpen.isOpen` becomes true: the remote-control pairing prompt, any `TelvyDialog`/
   `TelvySheet`; the user did not choose a target), when the route stops (`LifecycleStartEffect`), the item changes
   (autoplay, refresh, `SourceExpired` reload), an error is shown or the item ends.
7. **Playback is not changed**: a playing video keeps playing and a paused one stays paused, before and after the
   commit (seeking while paused stays paused, as today).

### 3.4 Inputs (amends features-public §3.7.4)

| Input | Overlay hidden | Overlay visible (no menu) | Menu open |
|---|---|---|---|
| Left / Right | gesture (§3.3); `SEEK_FLASH` shown | move focus; on the focused `SEEK_BAR`: gesture | move focus |
| Media Fast-forward / Rewind, `L` / `J` | gesture | gesture | ignored |
| Replay10 / Forward10 buttons, Phone double-tap | unchanged: `seekBy(∓10 s)` | same | — |

- Overlay hidden: a gesture does not show the overlay (as today, `PlayerPerformanceTest`); `SEEK_FLASH` is shown
  from the press and hides `SeekFlashDuration` after the commit or cancel.
- Overlay visible: the auto-hide timer is held while a gesture is active and restarts on commit (user activity).
  Focus does not move.
- Desktop: arrows and `J`/`L` behave as on TV through the OS key repeat; the window-focus rule of §3.3 (6) covers a
  lost `KeyUp`.

### 3.5 Live, chapters, SponsorBlock

- **Live** (`isLive`) and **unknown duration**: no scrub and no acceleration; each press seeks `±TapStep` at once as
  today (the controller limits it to the seekable window, player-api §3.6) and auto-repeats are ignored, so a held
  key seeks once.
- **Chapters**: no snapping. `CHAPTER_TITLE` shows the chapter at `target` while a gesture is active (in the
  overlay), so the user sees which chapter they will land in.
- **SponsorBlock**: the commit is a `SeekReason.User` seek, so the existing rules apply (player-api AC-31: landing
  inside a segment suppresses its skip until the position leaves it). Segment ranges stay drawn on the bar.

### 3.6 History, watch session and remote control

- One gesture → one `PlaybackRecording.onSeek(from, to)` (library §3.7), forwarded before the command, with
  `from` = the playback position at commit time and `to` = the committed target. A cancelled gesture records nothing.
  The innertube watch session therefore sends one seek ping per gesture.
- `RemotePlaybackStatus` reports the real playback position, never the preview.

### 3.7 Indicator and drawing (amends player-overlay-restyle §3.4)

- While `scrub != null`, the bar (overlay `SEEK_BAR` and `SEEK_FLASH`) draws the played range and the thumb at
  `target`, and `TIME` shows `target`. A faint marker (2 dp, `onScrim` at 60 %) stays at the real position while
  `holding`.
- **`SEEK_DELTA`**: a pill (`shapes.pill`, `colors.scrim` fill, `labelLarge` `onScrim`, tabular numbers) centred
  above the preview point, clamped inside the bar's horizontal bounds, `spacing.s` above the bar. Content:
  `TelvyIcon.FastForward` / `FastRewind`, the signed delta ("+4:30", "−0:10", `TelvyFormat.duration`), and while
  `holding` the step after a dot ("· 1 min"). Shown from the press to the commit/cancel; not focusable; one merged
  `contentDescription` ("Seek forward 4:30"); no live region (it changes four times a second).
- Placement is pure: `internal fun seekDeltaX(barWidthPx, pillWidthPx, fraction): Float` in `commonMain`.
- **Preview cluster** (PR-2, #87 follow-up: the pill covered `CHAPTER_TITLE` near the start of the bar and `TIME`
  near its end). The pill is the bottom of a column centred above the preview point and clamped inside the bar by
  `seekDeltaX` (with the column's width): `SEEK_THUMBNAIL` (§3.9, while holding), then in the overlay only
  `SEEK_PREVIEW_TIME` (`labelLarge` tabular, `onScrim` on a `colors.scrim` `shapes.small` chip: "chapter · m:ss"
  at `target`, or just the time without chapters; decorative, no semantics), then `SEEK_DELTA`; `spacing.s` between
  them and above the bar. While `scrub != null` the overlay's chapter/time line (`TIME_LINE`) is hidden on TV and
  Desktop with a draw-phase `graphicsLayer` alpha of 0 (its semantics stay, so `CHAPTER_TITLE` and `TIME` still
  report the preview); the cluster floats over it and the controls row, as on YouTube. `SEEK_FLASH` keeps its
  layout (thumbnail and pill directly above its bar; its time stays at the bar's end).

### 3.8 Performance (tv-performance F3/F4)

- `scrub` is a separate `StateFlow`; `PlayerUiState` gets no field, so a gesture recomposes no `PlayerUiState`
  reader. The bar reads it in the draw phase; `TIME`, `CHAPTER_TITLE` and `SEEK_DELTA` read derived values and
  recompose at most once per `Tick`.
- `SEEK_DELTA` is a leaf in the bar's container in both the overlay and `SEEK_FLASH`, kept composed and hidden with the
  `HiddenOverlay` rule when `scrub == null`.
- `SEEK_FLASH`'s frozen-progress rule stays: its progress updates only while it is shown.

### 3.9 PR-2: storyboard thumbnails (§7 decision 2)

- `:core:model` (additive): `StreamInfo.storyboard: Storyboard?` with
  `Storyboard(levels: List<StoryboardLevel>)`, `StoryboardLevel(urls: List<String>, frameWidth, frameHeight,
  columns, rows, frameCount, frameDuration: Duration)` and `fun StoryboardLevel.frameAt(position): StoryboardFrame`
  (`url`, `x`, `y`, `width`, `height` in the sprite), plus the allocation-free `frameIndexAt(position): Int` and
  `framesPerSheet` for the draw phase. Frame `i` covers `[i × frameDuration, (i + 1) × frameDuration)`; a negative
  position maps to the first frame and a position past the end to the last (NewPipe's `getFrameBoundsAt` is not
  used: it returns the first frame past the end and computes the column with the row count). The constructor
  requires every URL to pass `YouTubeImagePolicy`, a positive grid and timing, and enough sheets for `frameCount`,
  so `frameAt` can only return checked URLs. `toString` prints no URL.
- `ImageUrlPolicy` and `YouTubeImagePolicy` move from `:core:ui` to `:core:model` (same behaviour) so the data
  mapper can use the policy; `:core:ui` keeps the loader, its interceptor and `DeArrowThumbnailPolicy`.
- `:data:youtube-newpipe` maps `getPreviewFrames()`. The URLs are checked **after** any template is filled in
  (sheet index `$M`, signature parameters): every final sprite URL must be HTTPS and pass `YouTubeImagePolicy`
  (`*.ytimg.com`), otherwise the level is dropped; `frameAt` returns only such checked URLs and builds no URL of
  its own. The innertube `player` response is not used.
- `:feature:player-ui`: while `holding`, a `SEEK_THUMBNAIL` (16:9, 160 dp wide; 200 dp on TV, `shapes.medium`,
  `telvyElevation(Level3)`) above `SEEK_DELTA` shows the frame at `target` of the smallest level whose frame width
  ≥ the thumbnail's pixel width (else the largest). Sprites load through the app `ImageLoader` (memory + disk cache,
  allow-list); the crop is drawn, not decoded per frame. While a sprite is loading the previous frame stays; on
  failure there is no thumbnail. Not shown for taps, live items or without a storyboard.
  - `PlayerViewModel.storyboard: StateFlow<Storyboard?>` (outside `PlayerUiState`, like `scrub`): the item's
    storyboard, null while resolving, for live items or without one; replaced on refresh.
  - Only the sheet index is derived in composition (it recomposes when the sheet changes or the hold starts/ends);
    the frame and its crop are computed and drawn in the draw phase without allocations.
  - One sheet request at a time, cancelled when the preview moves to another sheet; the request is sized to the
    sheet downsampled so a frame is about the thumbnail's pixel width (never upscaled), and Coil decodes it off the
    main thread. Only the current sheet's painter is held; the level's sheets are removed from the memory cache
    when the storyboard changes or the player leaves composition (the disk cache keeps its 128 MiB cap).

### 3.10 Test tags, icons, strings

```kotlin
const val SEEK_DELTA = "player_seek_delta"
const val SEEK_THUMBNAIL = "player_seek_thumbnail"   // PR-2
const val SEEK_PREVIEW_TIME = "player_seek_preview_time"   // PR-2, §3.7 preview cluster
```

`:core:ui`: `TelvyIcon.FastForward`, `TelvyIcon.FastRewind` (Material Symbols `fast_forward`, `fast_rewind`).

| Key | en | ru |
|---|---|---|
| `player_seek_delta_forward` | Seek forward %1$s | Перемотка вперёд на %1$s |
| `player_seek_delta_back` | Seek back %1$s | Перемотка назад на %1$s |
| `player_hint_seek_hold` | Seek, hold to speed up | Перемотка, удерживайте для ускорения |
| `player_seek_step_seconds` | %1$d s | %1$d с |
| `player_seek_step_minutes` | %1$d min | %1$d мин |

`player_hint_seek` ("Seek %1$d s") is replaced in the seek-bar hint by `player_hint_seek_hold` (the string stays
for the hidden-overlay/Phone docs and can be removed in PR-1 if unused).

The step after the dot uses `player_seek_step_seconds` below a minute, `player_seek_step_minutes` for whole minutes
and `TelvyFormat.duration` otherwise (a capped step such as "2:24"). PR-1 removed the unused `player_hint_seek`.

## 4. Acceptance criteria

### 4.1 PR-1: gestures (`:feature:player-ui`)

- **AC-1** Step model (`commonTest`): `ProgressiveSeek.step` returns the §3.1 table values for 3 min, 10 min,
  30 min, 2 h and 10 h at held = 0, 1, 2, 3, 4, 5 and 60 s; never below 10 s or above 10 min; `duration = 0` → 10 s.
- **AC-2** Preserved taps: the existing `ac32*`, `ac33PhoneTouch`, `PlayerPerformanceTest` and `PlayerHistoryTest`
  tests pass with their bodies unchanged. A tap (KeyDown + KeyUp within 400 ms) of Left/Right (overlay hidden or
  `SEEK_BAR` focused), Fast-forward/Rewind or `J`/`L` sends exactly one `seekBy(±10s)` and no `seekTo`.
- **AC-3** Hold (VM, virtual time, 2 h item at 10 min, playing): `seekPress(true)`, advance 3 s, `seekRelease()`.
  Before the release the controller received no seek command and `scrub.target` grew by the §3.1 steps (one per
  250 ms after 400 ms); after it the controller received exactly one `seekTo(target)`, `scrub` is null and
  playback is still playing (no `pause`/`play` command).
- **AC-4** One recording per gesture: in AC-3 the `FakePlaybackHistory` gets exactly one `Seek(from, target)`; a
  tap gets one `Seek`; a cancelled gesture none (library AC-30 extended).
- **AC-5** Clamping: holding Right on a 3 min item stops at `duration − 5 s`; holding Left stops at 0; a hold that
  returns to `origin` sends nothing on release.
- **AC-6** Direction change: hold Right 2 s, press Left while Right is down, hold 1 s, release Left, release Right →
  the step after the change starts again at 10 s, one `seekTo` is sent on the Left release, and the Right `KeyUp`
  sends nothing.
- **AC-7** Interruptions: Back during a hold cancels (no seek, the overlay state and the route are unchanged),
  both as a key event and, on Android (Robolectric in `androidHostTest`, as `ModalBackDispatcherTest.android16Back`),
  as an API 36 Back delivered as `KeyDown`/`KeyUp` **and** through `OnBackPressedDispatcher` with the overlay
  hidden: no seek command, `scrub` is null, the overlay stays hidden and the back stack still has the player route
  on top; a second, separate Back afterwards leaves the player as today. A modal opened during a hold (fake pairing
  prompt) cancels the scrub (no seek). Media
  Play/Pause during a hold commits once and then toggles; a remote `SeekTo(30 s)` during a hold cancels the scrub and
  sends `seekTo(30s)` only; root focus loss commits; `setRemoteTargetActive(false)`/route stop, `ItemEnded` and an
  error cancel.
- **AC-8** Live and unknown duration: a held Right (10 repeats over 1 s) on a live item sends exactly one
  `seekBy(10s)`, `scrub` stays null and `SEEK_DELTA` never exists.
- **AC-9** Overlay rules (UI, TV): with the overlay hidden a hold shows `SEEK_FLASH` and `SEEK_DELTA`, never
  `OVERLAY`, and `SEEK_FLASH` hides 1.5 s after the commit. With the overlay visible and `SEEK_BAR` focused a 6 s hold
  (longer than `OverlayTimeout`) keeps the overlay visible and focus on `SEEK_BAR`; with focus on a control,
  Left/Right still move focus and do not scrub (AC-32 unchanged).
- **AC-10** Indicator: 3.5 s after pressing Right (held 3.1 s) on a 2 h item from 10:00, `SEEK_DELTA` shows "+" and the delta
  formatted by `TelvyFormat.duration` and "· 2 min" (the step), `TIME` shows the target, and the pill's bounds are
  inside the bar's horizontal bounds at fractions 0, 0.5 and 1 (`seekDeltaX` unit test + one UI check). Its content
  description is the localized `player_seek_delta_forward`; it has no focusable node and no live region.
- **AC-11** Chapters: with chapters at 0, 60 and 120 s and a hold from 50 s to past 60 s, `CHAPTER_TITLE` shows the
  second chapter before the release.
- **AC-12** Performance (`PlayerPerformanceTest`, `LocalPlayerProbe`): during a 3 s hold on TV with the overlay
  visible, `OVERLAY` and the controls row recompose 0 times and `SEEK_DELTA` + `TIME` at most once per tick
  (≤ 11); with the overlay hidden the overlay recomposes 0 times. `PlayerUiState` has no scrub field.
- **AC-13** Key hints: with `SEEK_BAR` focused on TV the hint reads "Seek, hold to speed up" (ru: "Перемотка,
  удерживайте для ускорения").
- **AC-14** Strings: every §3.10 key exists in en and ru (`:core:resources` string test).
- **AC-15** `./gradlew prePr` passes.

### 4.2 PR-2: storyboard thumbnails

- **AC-16** Mapping (`:data:youtube-newpipe`, fixture with preview frames): levels, grid, frame size and frame
  duration are mapped; a level with a non-HTTPS or non-allow-listed URL (checked on the final URL after the template is filled in,
  including a template whose filled-in host differs) is dropped; no `previewFrames` → `null`.
- **AC-17** `frameAt` (`commonTest`): position 0, mid-sheet, the last frame of a sheet, the first frame of the next
  sheet, past the end (last frame) and a negative position (first frame) map to the right sprite URL and rectangle.
- **AC-18** UI: while holding with a storyboard, `SEEK_THUMBNAIL` exists above `SEEK_DELTA` and draws the cropped
  frame (fake image loader); a tap, a live item or `storyboard = null` show none; a sprite failure shows none and
  logs no URL.
- **AC-19** Sprites are fetched only through the app `ImageLoader` (no other HTTP client) and at most one new sprite
  request is in flight per tick.
- **AC-20** `./gradlew prePr` passes.

### 4.3 Manual checks (PR descriptions)

TV emulator (and a low-end TV when available): hold Right on a 2 h video with the overlay hidden and on the focused
seek bar, then release — one rebuffer only, the landing position equals the preview; taps feel as before; Back
during a hold; a live stream; ru locale; Desktop arrows held; PR-2: thumbnails follow the preview without stalls.

## 5. §3 security checklist

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | PR-2 only | Sprites are fetched through the existing Coil client with the fail-closed `YouTubeImagePolicy`; URLs failing it are dropped at mapping (AC-16, AC-19). PR-1 has no network code. |
| 3.2 Tokens | No | No access to auth or `SecureStorage`. |
| 3.3 Auth-header isolation | No | Sprites use the plain image client (no auth plugin, no cookies). |
| 3.4 Backups | No | Nothing is stored; no new settings keys. |
| 3.5 Android components | No | No manifest changes. |
| 3.6 Updates | No | — |
| 3.7 Remote JS / content | Yes (negative) | Sprites are bitmaps decoded by Coil's bitmap decoders only; no markup is parsed. |
| 3.8 Logs | Yes | No new log statements with URLs; a sprite failure logs nothing identifying (AC-18). `SeekScrub` holds durations only. |
| 3.9 Privacy | Yes | Fewer watch-time seek pings than today (one per gesture). Sprite requests go to `i.ytimg.com`, the same host as thumbnails. |
| 3.10 Supply chain | No | No new dependencies; icons are in-repo Material Symbols path data. |
| 3.11 R8 / debuggable | Yes | Release R8 builds run in `prePr`. No reflection. |
| 3.12 DIAL / cast | Yes (negative) | Remote `SeekTo` is unchanged and cancels a local scrub (AC-7). |

## 6. Dependencies

- **Upstream**: none open. Builds on merged player-overlay-restyle, tv-performance PR 2 (#80), library PR-L2 and
  remote-control PR-R2.
- **Amended specs** (this PR): features-public §3.7.4 and AC-32, player-overlay-restyle §3.4, §3.8 and §3.11,
  tv-performance §4.2, library §3.7, remote-control §3.7 — each with a note linking here.
- **Implementation PRs** (after this spec is merged):
  1. `progressive-seek PR-1: scrub gestures and indicator (AC-1…AC-15)`.
  2. `progressive-seek PR-2: storyboard thumbnails (AC-16…AC-20)`, after PR-1.

## 7. Resolved decisions (user, 2026-12-01)

1. **Tap step**: always 10 s, also for short videos. It matches YouTube and every existing test; short videos still
   benefit from the hold (40 s per second, capped at 10 s steps).
2. **Storyboard thumbnails**: PR-2 of this spec (§3.9), landed after PR-1 so the gesture ships first. NewPipe
   already provides the frames.
3. **Chapters**: no snapping while holding; `CHAPTER_TITLE` follows the preview (AC-11). Snapping fights the
   acceleration on videos with many short chapters; a chapter jump can be a later task.
4. **Settings**: none. The duration cap makes one model fit short and long videos (SmartTube needs an interval
   setting because it has no cap). Revisit if users ask.
5. **Phone**: out of scope (no double-tap acceleration, no drag-to-scrub); Phone keeps tap-to-seek on the bar.
6. **Tap seeks on `KeyUp`**: accepted. A tap seeks ≈ 50–150 ms later, so a hold never sends a first real seek;
   `SEEK_FLASH`/`SEEK_DELTA` appear on `KeyDown`, so feedback stays immediate.
7. **Playback while scrubbing**: continues (§3.3 rule 7); nothing changes the playback state behind the user's back.
