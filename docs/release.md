# Releasing Telvy

The maintainer's checklist for every release (specs [`packaging`](specs/packaging.md) §8 and
[`release-ci`](specs/release-ci.md)). Releases are built, signed, published and verified by the GitHub Actions
workflow [`release.yml`](../.github/workflows/release.yml), started by hand on a pushed `v<x.y.z>` tag. There is still
no CI for pull requests (`./gradlew prePr` stays the local gate). The local procedure on the maintainer's Apple Silicon
Mac is kept as the [fallback](#fallback-local-procedure). Only emulators are used for testing, never a user's device.

What a release contains (`v<x.y.z>` on GitHub Releases, published directly as **latest**):

| Asset | Contents |
|---|---|
| `telvy-<v>.apk` | Android `fullRelease` (`tv.telvy`, R8, self-updater), TV + phone, signed with the release keystore |
| `Telvy-<v>-arm64.dmg` | macOS Apple Silicon app, ad-hoc signed, not notarized, with the verified libmpv natives |
| `telvy-<v>-mapping.txt` | R8 mapping of the APK |
| `SHA256SUMS` | `shasum -a 256 -c` checksums of the three files above |
| `telvy-update.json` | update manifest (APK + DMG) |
| `telvy-update.json.sig` | Ed25519 signature of the manifest |

`SHA256SUMS` is written before the manifest exists; the manifest and its signature authenticate themselves.

Keys: the APK release keystore and the Ed25519 update key were created by the owner following
[`release-keys.ru.md`](release-keys.ru.md). Their offline copies live in `~/Workspace/Keystores` and on the USB
backups; for CI they are also the four secrets of the protected environment `release` (`release-keys.ru.md` §9,
release-ci §5), usable only by the `sign` job after the owner's approval. Only public values are in the
repository: the Ed25519 public key in `UpdateTrust.PUBLIC_KEYS` (`data/updater`) and the SHA-256 of the release
certificate in `tools/release/apk-signer-sha256.txt`. Never print, copy or commit the keystore, the key file or a
password; `checkNoPrivateKeys` (part of `prePr`) refuses tracked keystores and private keys.

## Tools

| Command | Does |
|---|---|
| `tools/release/build.sh <v>` | `release-tool preflight` → clean `--no-daemon` build of `:app:android:assembleFullRelease` and `:app:desktop:packageDmg` → empties and fills `dist/` → `check-apk`, `check-dmg` → `SHA256SUMS` |
| `tools/release/manifest.sh <v>` | `update-signer manifest` for the APK and the DMG, with the pinned certificate → `dist/telvy-update.json` |
| `tools/release/publish.sh [--dry-run] <v>` | refuses unless `update-signer verify --embedded --artifacts dist` and `SHA256SUMS` pass, and if `v<v>` is already published; draft → artifacts → `SHA256SUMS` → manifest → signature (last) → published as latest → `release-tool verify-public` |
| `release-tool` (`./gradlew :tools:release:installDist`, then `tools/release/build/install/release-tool/bin/release-tool`) | `preflight [--ci]`, `check-apk`, `check-dmg`, `checksums`, `verify-public [--repo <owner>/<name>]`; reads only public files |
| `tools/release/manifest.sh --prebuilt <v>` | CI: the same manifest without running Gradle (tools from `RELEASE_TOOL`/`UPDATE_SIGNER`) |
| `tools/release/ci/check-gradle-wrapper.sh` | CI: `gradle-wrapper.jar` against the official SHA-256 of the pinned Gradle version and the repository's `gradle/wrapper/gradle-wrapper.jar.sha256` (update it with a Gradle bump) |
| `tools/release/ci/verify-inputs.sh <file> <sha256> …` | CI: the `sign`/`publish` jobs refuse any input artifact whose hash differs from the producing job's output |
| `update-signer sign --passphrase-stdin` | CI only: the passphrase from a piped, non-terminal stdin (release-ci §3.3); locally it is always typed |

## Procedure (GitHub Actions)

`release.yml` runs `preflight` (ref, wrapper, `release-tool preflight --ci`) → `android` (unsigned APK) and `macos`
(arm64 DMG, `check-dmg`) → `sign` (environment `release`: `apksigner`, `check-apk` against the pin, `SHA256SUMS`,
manifest, `update-signer sign`, `verify --embedded`) → `publish` (`publish.sh`) → `verify-public` (no credentials).
A dry run (`dry_run=true`, the default) stops after `sign` with `publish.sh --dry-run` and uploads nothing signed.

1. **Freeze and release PR**: steps 1–3 of the [fallback](#fallback-local-procedure) (Baseline Profile on a TV
   emulator, `telvy.version`, notes, `prePr`), merged into `main`.
2. **Tag** the merged commit (the `v*` tag ruleset lets only the admin create it):

   ```sh
   git switch main && git pull --ff-only
   git tag -a v<v> -m "Telvy <v>" && git push origin v<v>
   ```

3. **Dry run** and approval:

   ```sh
   gh workflow run release.yml --repo vlad-dexcom/Telvy --ref v<v> -f dry_run=true
   gh run watch --repo vlad-dexcom/Telvy "$(gh run list --repo vlad-dexcom/Telvy --workflow release.yml --limit 1 --json databaseId --jq '.[0].databaseId')"
   ```

   When `sign` waits for the `release` environment: open the run, check that it is on tag `v<v>` and the expected
   commit and that `preflight`, `android` and `macos` are green (the `preflight` log prints the embedded key
   fingerprint and the Baseline Profile commit; a stale-profile warning needs a reason), then **Review deployments →
   Approve**. In the `sign` log compare the certificate SHA-256 with `tools/release/apk-signer-sha256.txt`, the update
   key fingerprint with the paper record, and read the planned `gh` commands of `publish.sh --dry-run`.
4. **Release**: the same with `-f dry_run=false`, approve again. `publish` uploads into a draft (artifacts →
   `SHA256SUMS` → manifest → signature), publishes it as latest and runs `verify-public`; the `verify-public` job
   repeats it on a fresh runner without any token.
5. **Verify public** from your shell without credentials (step 10 of the fallback) and run the **end-to-end** check
   (step 11 of the fallback: a local `0.0.9` build on emulators; for the first CI release also the Gatekeeper path
   of the CI-built DMG on the Mac, release-ci AC-14).
6. **Log** the run URL, the runner images, JDK and SDK versions from the logs in the [release log](#release-log).

Rules for `release.yml`:

- **Never** re-run it with "Enable debug logging" and never set `ACTIONS_STEP_DEBUG`/`ACTIONS_RUNNER_DEBUG`: the logs
  of a public repository are public (release-ci decision 7; `checkWorkflows` refuses the variables).
- A re-run is fine (`publish.sh` continues a draft); a re-run of `sign` asks for approval again. A published version
  is refused: release a new patch version.
- If something looks wrong while `sign` waits: **Reject**. Nothing was signed.

**Rollback (CI)**: as step 12 of the fallback (manifest and signature first), then delete the run's artifacts (they
are public on a public repository and expire after 1 day anyway):

```sh
gh release delete-asset v<v> telvy-update.json --repo vlad-dexcom/Telvy --yes
gh release delete-asset v<v> telvy-update.json.sig --repo vlad-dexcom/Telvy --yes
gh api repos/vlad-dexcom/Telvy/actions/runs/<run-id>/artifacts --jq '.artifacts[] | "\(.id) \(.name)"'
gh api -X DELETE repos/vlad-dexcom/Telvy/actions/artifacts/<artifact-id>
```

**Suspected compromise** of a key, a secret or the account: delete the four environment secrets at once
(`release-keys.ru.md` §9, step 7) and follow release-ci §4.5 (a local fallback release that rotates the key).

## Fallback: local procedure

Used only when GitHub Actions is unavailable or after a key compromise (release-ci §3.3, §4.5). It needs the offline
copies of the keys.

1. **Freeze.** All feature PRs of the release are merged into `main`:

   ```sh
   git switch main && git pull --ff-only
   ```

2. **Release PR.** On a TV emulator (never a device), regenerate the Baseline Profile, set the version and write the
   notes (plain text, no markup, at most 4000 characters each):

   ```sh
   ANDROID_SERIAL=emulator-<port> ./gradlew :app:android:generateBaselineProfile
   # gradle.properties: telvy.version=<v>
   # tools/release/notes/<v>.en.txt and tools/release/notes/<v>.ru.txt
   ./gradlew prePr
   ```

   Open the release PR with the regenerated profiles, the version and the notes; merge it.
3. **Keys present.** First release only: `release-keys.ru.md` is done and the public key + certificate pin are
   merged (check `UpdateTrust.PUBLIC_KEYS` and `tools/release/apk-signer-sha256.txt`).
4. **Tag** the merged `origin/main` commit:

   ```sh
   git switch main && git pull --ff-only
   git tag -a v<v> -m "Telvy <v>" && git push origin v<v>
   ```

5. **Build** with the keystore values injected inline from the Keychain (`release-keys.ru.md` §6; never exported in
   the shell profile):

   ```sh
   TELVY_RELEASE_STORE_FILE="$HOME/Workspace/Keystores/telvy-release.p12" \
   TELVY_RELEASE_KEY_ALIAS=telvy \
   TELVY_RELEASE_STORE_PASSWORD="$(security find-generic-password -a "$USER" -s telvy-release-keystore -w)" \
   TELVY_RELEASE_KEY_PASSWORD="$(security find-generic-password -a "$USER" -s telvy-release-keystore -w)" \
   tools/release/build.sh <v>
   ```

   `preflight` must pass (clean tree, `HEAD == origin/main == v<v>`, version, embedded key, pin, notes) and
   `check-apk`/`check-dmg` must print OK. Compare the printed certificate SHA-256 with
   `tools/release/apk-signer-sha256.txt` and the embedded key fingerprint with the paper record.
6. **Manifest.**

   ```sh
   tools/release/manifest.sh <v>
   ```

   Read `dist/telvy-update.json`: version, the two file names, `versionCode`, the certificate hash.
7. **Sign** (passphrase typed, never stored):

   ```sh
   tools/update-signer/build/install/update-signer/bin/update-signer sign \
     --key ~/Workspace/Keystores/telvy-update.key --manifest dist/telvy-update.json
   ```

   Compare the printed public-key fingerprint with the paper record.
8. **Verify locally** against the key the app embeds:

   ```sh
   tools/update-signer/build/install/update-signer/bin/update-signer verify --embedded \
     --manifest dist/telvy-update.json --sig dist/telvy-update.json.sig --artifacts dist
   ```

9. **Publish.** Review the planned `gh` commands first, then publish:

   ```sh
   tools/release/publish.sh --dry-run <v>
   tools/release/publish.sh <v>
   ```

10. **Verify public** (also run by `publish.sh`), from a shell without GitHub credentials:

    ```sh
    env -u GH_TOKEN -u GITHUB_TOKEN tools/release/build/install/release-tool/bin/release-tool \
      verify-public --version <v> --dist dist
    for f in telvy-<v>.apk Telvy-<v>-arm64.dmg telvy-<v>-mapping.txt SHA256SUMS telvy-update.json telvy-update.json.sig; do
      curl -fsSL -o /dev/null "https://github.com/vlad-dexcom/Telvy/releases/download/v<v>/$f" && echo "OK $f"
    done
    ```

11. **End to end** against the live release; record the results in the release PR (log below):
    - Android (spec AC-15), on a TV emulator (API 34) and an API 28 emulator: build a local `0.0.9` with the same
      keystore variables as step 5, **never upload it**:

      ```sh
      ./gradlew --no-daemon -Ptelvy.version=0.0.9 :app:android:assembleFullRelease
      adb -s emulator-<port> install app/android/build/outputs/apk/full/release/android-full-release.apk
      ```

      Settings › Check for updates shows `<v>`, downloads, verifies and installs it through the system dialog; the
      app restarts as the new `versionCode` with its data kept. A `fullDebug` build (debug certificate) on another
      emulator must end in `CertificateMismatch` without reaching the installer.
    - macOS (spec AC-16): `./gradlew --no-daemon -Ptelvy.version=0.0.9 :app:desktop:packageDmg`, install that app,
      check for updates: it downloads and verifies the `<v>` DMG (the "not verified by the OS" note is expected) and
      opens it; the installed app reports `<v>` in Settings › About and is up to date on a manual check.
    - A browser download of the DMG shows the Gatekeeper block; "Open Anyway" (`release-keys.ru.md` §8) launches it
      and a VOD video plays.
12. **Rollback** (any failure after step 9): delete the manifest and its signature from the release **first** —
    apps then fail closed and keep their version:

    ```sh
    gh release delete-asset v<v> telvy-update.json --repo vlad-dexcom/Telvy --yes
    gh release delete-asset v<v> telvy-update.json.sig --repo vlad-dexcom/Telvy --yes
    ```

    Fix the problem and release a **new patch version** from step 2 (its own `telvy.version`, notes and tag;
    `preflight` refuses anything else). Never re-use a version whose manifest was public: the rollback guard and
    installed `versionCode`s depend on it.
13. **Archive.** Copy `dist/` (including the mapping) next to the key backups; delete the local `0.0.9` test builds.

## Rehearsal with throw-away keys

**CI rehearsal** (release-ci §3.5, done for the implementation PR): a throw-away **public** repository (for example
`vlad-dexcom/telvy-release-rehearsal`) gets a snapshot of the tree with a throw-away update public key in
`UpdateTrust.PUBLIC_KEYS` and the throw-away certificate pin, a `release` environment and four throw-away secrets
(the same commands as `release-keys.ru.md` §9 with throw-away files), and a `v<v>` tag. Then:

- runs on a branch and on tags `v1.2`, `v1.2.3-rc1`, `x1.2.3` fail in `preflight` before any build (AC-3);
- a dry run is green after the approval, with no signed artifact (AC-7), and its logs hold none of the secret
  values (AC-10: search `gh run view <id> --log` for each value and its Base64);
- a real run there (`dry_run=false`) publishes into that repository: `publish.sh` and `verify-public` take it from
  `TELVY_RELEASE_REPO`, which the workflow sets to the repository it runs in. In `vlad-dexcom/Telvy` any other value
  is refused. The manifest's artifact URLs still point to `vlad-dexcom/Telvy` (`UpdateEndpoints`), so
  `verify-public` there also needs that constant changed in the snapshot.

Delete the throw-away repository afterwards (`gh repo delete <owner>/<name>`, needs the `delete_repo` scope, or
Settings → Delete this repository).

**Local rehearsal**: the whole local pipeline can be run without the real keys and without touching GitHub (done for
0.1.0 on `main`, all green). In a temp directory, never in `~/Workspace/Keystores`:

1. `git clone --bare` the checkout as a fake `origin` (set `GIT_CONFIG_COUNT=1 GIT_CONFIG_KEY_0=safe.bareRepository
   GIT_CONFIG_VALUE_0=all` if git refuses the bare repository) and clone it again as the working copy.
2. Create a throw-away PKCS12 keystore with `keytool -genkeypair -storetype PKCS12 -alias telvy …`, and a throw-away
   update key with `update-signer keygen` (the passphrase prompt needs a terminal; `expect` works).
3. In the working copy, commit the throw-away public key to `UpdateTrust.PUBLIC_KEYS` and the certificate's
   SHA-256 to `apk-signer-sha256.txt`, then push `main` and an annotated `v<v>` tag to the fake `origin` only.
4. Run steps 5–9 with the throw-away values. `publish.sh --dry-run` only reads GitHub (`gh release view`).
   `verify-public` must fail with 404 because nothing is published.
5. Delete the temp directory (keys, clone and `dist/`).

## Release log

From the first CI release on, add the run URL and the runner images (`ubuntu-24.04`/`macos-15` versions from the
"Set up job" log) to the notes.

| Version | Commit | JDK / Android SDK | Notes |
|---|---|---|---|
