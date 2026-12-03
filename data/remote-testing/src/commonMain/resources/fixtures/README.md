# remote-control fixtures (spec §3.10)

All identifiers are synthetic (`*SYNTH*`, `synthscreen…`); no real screen ID, lounge token, `SID`, `gsessionid`,
device ID, pairing code or `ctt` is committed. Reviewed for secrets before commit.

## Recorded (2026-11-30, screen side only, macOS, `www.youtube.com/api/lounge`)

Recorded from a throw-away screen identity (generated for the recording and then discarded) with identifiers
replaced and chunk lengths recomputed:

| File | Request | What it confirms |
|---|---|---|
| `lounge/bind-open.txt` | `POST bc/bind?…&RID=1&CVER=1` (`count=0`) | One chunk `<byte length>\n<array>\n`; the length counts the **bytes** after the length line, including the trailing `\n`; entries `c` (SID), `S` (gsessionid), `loungeStatus` (`devices` is a JSON string; the screen itself is listed with `type` `LOUNGE_SCREEN`), `getNowPlaying`, `getDiscoveryDeviceId` |
| `lounge/poll-noop.txt` | `GET bc/bind?…&RID=rpc&AID=4&CI=0&TYPE=xmlhttp` | Chunked `text/plain` stream, a `noop` about every 25–30 s, array IDs continue after `AID` |
| `lounge/get_lounge_token_batch.json` | `POST pairing/get_lounge_token_batch` | `screens[0].{screenId, loungeToken, expiration}`; token ≈ 119 printable ASCII chars |

Also observed (not stored as files): `generate_screen_id` returns 26 `[a-z0-9]` characters as `text/plain`;
`get_pairing_code?ctx=pair` returns exactly 12 digits as `text/plain`; `register_pairing_code` answers `200` with an
empty body even for an unknown code; a poll with an unknown `SID` answers `410`; a bind with an invalid
`loungeIdToken` answers `401` with an HTML body **that echoes the token** (so response bodies are never kept or
logged); an outgoing `POST bc/bind` answers `8\n[0,-1,0]`. The server adds `que,mus` to the capabilities it lists for
the screen, so Telvy sends only `capabilities=dsp` (no `mic`, no `dpa`: voice and D-pad commands are not supported).

## Recorded (2026-11-30, relay check, macOS; PR-R2, spec §7 decision 16)

A throw-away screen identity and a scripted sender (`device=REMOTE_CONTROL`, `app=youtube-desktop`, linked with a
link code through `pairing/get_screen`); identifiers replaced, chunk lengths recomputed:

| File | What it confirms |
|---|---|
| `lounge/relayed-by-sender.txt` | Screen-side long poll: the Lounge's own `remoteConnected` for the sender (fields `app`, `pairingType`, `capabilities`, `ui`, `clientName`, `name`, `id`, `type`, `device`, `receiverIdentityMatchStatus`), then the sender's forged `remoteDisconnected` (its own ID), `remoteConnected` (invented ID) and `loungeStatus` (`devices=[]` plus `queueId`, `connectionEventDetails`) — relayed verbatim, with no sender attribution |

Also observed: messages relayed while the screen had no poll open were not in the next bind-open response; the
bind-open `loungeStatus` listed the real members, including the sender (with a `localChannelEncryptionKey`, which is
not stored). A sender sees every member in `loungeStatus`: its bind-open response listed each device with `id` and `name` (here the screen, with its
lounge `device_id`, and the sender itself). A sender that stops polling is dropped by the
Lounge after about 40 s (its next request gets `400 Unknown SID`), followed by a server `loungeStatus` without it and
`remoteDisconnected`.

## Synthetic (not yet recorded from a phone)

The phone side (Android/iOS YouTube app: `remoteConnected`, `loungeStatus` with remotes, `setPlaylist`, DIAL
`M-SEARCH`/`POST /apps/YouTube` and its `Origin` header) needs a phone on the same network and could not be recorded
without the user. These files follow the publicly known message shapes and are marked `.synthetic`:

| File | Content |
|---|---|
| `lounge/remote-connected-set-playlist.synthetic.txt` | `remoteConnected` (`id`, `name`, `type`, `app`, `pairingType`, `deviceInfo`) and a `setPlaylist` with `ctt`, `params`, `playerParams` |
| `dial/m-search.synthetic.txt` | DIAL `M-SEARCH` |
| `dial/launch-body.synthetic.txt` | `POST /apps/YouTube` body (`pairingCode`, `theme`, `v`, `t`, `dialLaunch`) |

**PENDING** (spec §4.8; PR-R2 merged without it by user decision), the open item for the manual checks: record the phone side, document which device fields lounge members see
in `loungeStatus`, and confirm the DIAL `Origin` allow-list (§7 decision 5). The pairing policy (§3.4) assumes the
worst case (IDs and names visible to every member) and does not depend on the answer.

## Sender side (remote-sender PR-S1, recorded 2026-12-02, macOS, `www.youtube.com/api/lounge`)

Recorded with `./gradlew :data:remote:recordSenderFixtures` (developer-only, never part of `check`): a throw-away
Telvy Desktop screen identity (a real `DefaultRemoteControl`, discarded afterwards) and the PR-S1 `DefaultRemoteSender`,
both on the real Lounge. Steps: link code on the screen, `connectWithCode` on the sender, Allow on the screen,
`PlayQueue`/`Pause`/`SeekTo`/`SetVolume`/`Stop`, disconnect. Every screen ID, token, device ID, `SID`, `gsessionid`,
`queueId`, `localChannelEncryptionKey` and `cachedSessionState` is replaced by `<name>SYNTH<n>`; chunk lengths are
recomputed. Reviewed for secrets before commit.

| File | Request | What it confirms |
|---|---|---|
| `lounge/sender-get-screen.json` | `POST pairing/get_screen` (`pairing_code`) | `screen.{screenId, loungeToken, name, expiration, deviceId, …}`; `expiration` (and `loungeTokenRefreshIntervalMs`) are JSON **strings** |
| `lounge/sender-bind-open.txt` | `POST bc/bind?RID=…&VER=8&CVER=1&auth_failure_option=send_error&device=REMOTE_CONTROL&…` (`count=0`) | `c`, `S`, `loungeStatus` (the screen with `type` `LOUNGE_SCREEN`, and the sender itself), `playlistModified`, `onAutoplayModeChanged`, `onPlaylistModeChanged` |
| `lounge/sender-poll.txt` | `GET bc/bind?…&RID=rpc&CI=0&TYPE=xmlhttp` | The screen's `nowPlaying` reaches the remote after Allow; the Lounge adds `listId` = the lounge `queueId` (not a playlist) |
| `lounge/sender-seen-by-screen.txt` | Screen-side poll of the same session | `remoteConnected` for the sender (`app=youtube-desktop`, `name=Telvy (Android)`), the Lounge's own `getSubtitlesTrack`/`getPartyGamesMode` queries, and the sender's commands as the screen receives them: the Lounge rewrites `setPlaylist` (adds `listId`, `eventDetails`, `sourceDeviceType`, and sends `currentTime` as an integer) |

Note on `sender-seen-by-screen.txt`: `eventDetails` and `sourceDeviceType` in the screen's `setPlaylist` are added by
the Lounge when it relays the command; Telvy's sender never sends them (its `setPlaylist` carries exactly the fields of
remote-sender §3.5, see `sender-bind-open.txt` requests and `SenderCommandTest`).

Request constants confirmed by the recording (`LoungeRemoteApi`): `device=REMOTE_CONTROL`, `app=youtube-desktop`,
`mdx-version=3`, `capabilities=que,mus`, `theme=cl`, `VER=8`, `v=2`, all bind parameters in the **query** (the form
carries only `count`/`ofs`/`req<N>_*`, or `TYPE=terminate`). The screen's prompt showed "Telvy (Android)" (kind Desktop,
from `app`). No `deviceContext`, `magnaKey`, `ctt`, `os_name`, cookie or `Authorization` was sent.

Observed timing (relevant to the §3.3 approval inference): a Telvy screen posts one `nowPlaying` when its own bind
session becomes unblocked. A phone that joins within that moment (about 1 s after the screen connected) receives it
and is inferred `Active` while the TV prompt is still open; the TV still drops every command until Allow. With 3 s
between the link code appearing and pairing, two recordings stayed `WaitingForTv` until Allow.
