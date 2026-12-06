# Spec: release-ci

Automated releases on GitHub Actions. Extends `packaging` ([spec](packaging.md), #89/#92) and moves its §8 procedure
from the maintainer's Mac into one release workflow; uses `updater` ([spec](updater.md), [`docs/updates.md`](../updates.md))
and `tv-performance` ([spec](tv-performance.md)).
Status: **accepted** (decisions in §9, confirmed by the user on #104). The implementation PR must reference the acceptance-criteria IDs
(`AC-n`) below in test names/KDoc and in its description.

Project rule, unchanged: **there is no CI for pull requests**. `./gradlew prePr` stays the local, mandatory PR check
(README, `telvy-plan.md` §8). This spec adds exactly one workflow, `release.yml`, which never runs on pull requests.
Release CI is allowed; PR CI is still not.

## 1. Goal

A release `v<x.y.z>` is built, signed, published and verified by GitHub Actions. The user only:

1. merges the release PR (version, notes, Baseline Profile; §3.7);
2. pushes the tag `v<x.y.z>` on that `main` commit;
3. starts the workflow on the tag, first as a **dry run** and then for real (§3.1);
4. **approves** the protected `release` environment after reading the build logs (§4.1);
5. runs the end-to-end check (V1–V7) on emulators (§3.8).

The published release must be byte-for-byte what `packaging` §1 defines (same assets, same names, same upload order,
published directly as latest), and every check of `packaging` §3.4 (`preflight`, `check-apk` against the pinned
certificate, `check-dmg`, `SHA256SUMS`, `verify --embedded`, `verify-public`) must still run and block the release.

## 2. Out of scope

- **CI checks on pull requests**: user decision. No `pull_request`/`pull_request_target`/`push`-to-branch workflows.
- **Automated end-to-end V1–V7** (packaging AC-15/AC-16): it stays manual on emulators (§3.8).
- **Baseline Profile generation in CI**: it stays a manual emulator step in the release PR (§3.7).
- **New platforms** (Windows MSI, Linux DEB/RPM, macOS x64), **notarization**, **reproducible builds**, **`foss`
  APK**: unchanged from packaging §2. The workflow is designed so that a platform is one more build job.
- **Release-notes generation**: notes stay hand-written in `tools/release/notes/<v>.{en,ru}.txt`.

## 3. Design

### 3.1 Trigger and inputs

- `.github/workflows/release.yml`, trigger **`workflow_dispatch` only**, with one input `dry_run` (boolean,
  default `true`). It runs on a tag ref:

  ```sh
  gh workflow run release.yml --repo vlad-dexcom/Telvy --ref v<x.y.z> -f dry_run=true   # rehearsal
  gh workflow run release.yml --repo vlad-dexcom/Telvy --ref v<x.y.z> -f dry_run=false  # release
  ```

  Pushing a tag alone starts nothing. That way a dry run can always come before the real run, and an accidentally
  pushed tag publishes nothing (decision 2).
- The version comes **only from the ref**. The first job fails unless `github.ref_type == tag` and `github.ref_name`
  matches `^v(0|[1-9][0-9]?)\.(0|[1-9][0-9]?)\.(0|[1-9][0-9]?)$`. Expressions are never interpolated into `run:`
  scripts: values go through `env:` and are validated in the script (template-injection rule, §4.2).
- `concurrency: { group: release, cancel-in-progress: false }`: one release run at a time, never cancelled midway.
- **Preflight** in CI is `release-tool preflight --version <v> --ci`. The checks are packaging AC-9, with these changes:
  - the tree is clean (a fresh checkout);
  - `HEAD` == the tag commit;
  - the tag commit is **reachable from `origin/main`**. The local rule is `HEAD == origin/main`, which would fail a
    CI run whenever `main` moves between tagging and the run.
  - `gradle.properties` `telvy.version` == the tag version, and the notes, the pin and the embedded keys pass as
    today.

  Locally, `preflight` without `--ci` is unchanged.

### 3.2 Jobs

```mermaid
flowchart LR
  P[preflight<br/>ubuntu, no secrets] --> A[android<br/>ubuntu, unsigned APK]
  P --> M[macos<br/>macos-15 arm64, DMG]
  A --> S[sign<br/>env: release + approval]
  M --> S
  S -->|dry_run=false| U[publish<br/>contents: write]
  U --> V[verify-public<br/>no credentials]
```

All jobs: `runs-on` a pinned image (`ubuntu-24.04`, `macos-15`), `timeout-minutes`, top-level `permissions: {}` with
per-job grants, `actions/checkout` with `persist-credentials: false` and `fetch-depth: 0` (preflight needs the
history), Gradle always with `--no-daemon`, no caches. Only GitHub-owned actions, pinned by full commit SHA (§4.2):
`actions/checkout`, `actions/upload-artifact`, `actions/download-artifact`, and `actions/setup-java` only if the
image's JDK 21 is missing (the images ship one in `JAVA_HOME_21_X64` / `JAVA_HOME_21_arm64`; decision 6).

| Job | Runner | Permissions / environment | Secrets | Does |
|---|---|---|---|---|
| `preflight` | ubuntu-24.04 | `contents: read` | none | Validates the ref (§3.1). Checks `gradle/wrapper/gradle-wrapper.jar` against the official SHA-256 of the pinned Gradle version and against the SHA-256 pinned in `gradle/wrapper/gradle-wrapper.jar.sha256`. Builds `:tools:release:installDist :tools:update-signer:installDist`, runs `release-tool preflight --ci`, prints the commit that last changed the Baseline Profile (§3.7). Outputs `version`, `version_code`. Uploads the two tool distributions as artifact `tools`. |
| `android` | ubuntu-24.04 | `contents: read` | none | Installs the pinned SDK platform and build-tools with `sdkmanager`. Runs `./gradlew --no-daemon :app:android:assembleFullRelease` with **no** `TELVY_RELEASE_*`: the APK is **unsigned** (packaging §3.2 "none set"). Uploads `android-full-release-unsigned.apk` and `mapping.txt` as artifact `android`. Outputs their SHA-256. |
| `macos` | macos-15 (arm64) | `contents: read` | none | Fails unless `uname -m` is `arm64`. Runs `./gradlew --no-daemon :app:desktop:packageDmg` (§3.4), renames to `Telvy-<v>-arm64.dmg`, runs `release-tool check-dmg`, uploads artifact `macos`, outputs the SHA-256. |
| `sign` | ubuntu-24.04 | `contents: read`, **`environment: release`** (required reviewer = the user) | all four (§5) | (1) Downloads `tools`, `android`, `macos` and fails unless every file's SHA-256 equals the producing job's output. (2) Writes the keystore into `$RUNNER_TEMP` (§4.3) and signs the APK with the SDK's `apksigner` (v1 off, v2 + v3 on, `--ks-pass env:…`) into `dist/telvy-<v>.apk`, then deletes the keystore. (3) Copies the DMG and the mapping into `dist/` under their asset names. (4) Runs `release-tool check-apk --expected-cert-file tools/release/apk-signer-sha256.txt`, then `release-tool checksums` (`SHA256SUMS`). (5) Runs `tools/release/manifest.sh --prebuilt <v>`. (6) Writes the update key into `$RUNNER_TEMP` and runs `update-signer sign --passphrase-stdin` (§3.3), then deletes the key. (7) Runs `update-signer verify --embedded --artifacts dist`. (8) **Dry run**: runs `tools/release/publish.sh --dry-run <v>` here with a read-only token and uploads nothing signed. **Release**: uploads `dist/` as artifact `release`, retention 1 day. An `always()` step deletes `$RUNNER_TEMP/keys`. |
| `publish` | ubuntu-24.04 | **`contents: write`** (the only job with it) | none (only `GITHUB_TOKEN`) | Runs only if `dry_run == false`. Downloads `tools` and `release`, then runs `tools/release/publish.sh <v>`, unchanged: it re-runs `verify --embedded` and the `SHA256SUMS` check, refuses an already published version, uploads into a draft (artifacts → `SHA256SUMS` → json → sig), publishes the draft as latest, then runs `verify-public` without credentials. |

Notes:

- **Why the APK is signed with `apksigner` and not by Gradle**: then no Gradle build, no dependency download and no
  third-party build code ever runs in the job that holds the secrets. The job that holds them runs only the JDK, the
  SDK's `apksigner` and our two tool jars built earlier in the same run. The signing parameters are the ones of
  packaging §3.2 (v1 off, v2 + v3 on), and `check-apk` checks the result against the pin as before (AC-8 of
  packaging).
- `verify-public` is part of `publish.sh` (and of the `publish` job). It retries for up to 2 minutes: the
  `releases/latest` redirect can lag.
- Runs are **re-runnable**: `publish.sh` continues an existing draft. A re-run of `sign` asks for approval again. A
  version whose release was already published is refused by `publish.sh` (packaging §8 step 12: a new patch version
  instead).

### 3.3 Tool changes

- **`update-signer sign --passphrase-stdin`** (new, `sign` only). It reads the passphrase from standard input, up to
  the first `\n` or EOF, as a `CharArray`, zeroed after use. It refuses when stdin is a terminal and refuses an empty
  passphrase. `keygen`/`pubkey` stay console-only. Still never from argv or an environment variable *read by the
  tool*. The workflow feeds it with the shell builtin, so the value never appears in a process's argv, and removes the
  variable from the tool's environment:
  `printf '%s' "$TELVY_UPDATE_KEY_PASSPHRASE" | env -u TELVY_UPDATE_KEY_PASSPHRASE update-signer sign --passphrase-stdin …`.
  This is a documented deviation from updater §3.4 (amended in this PR).
- **`release-tool preflight --ci`** (§3.1).
- **`manifest.sh --prebuilt`**: skips the `gradle installDist` step and uses `RELEASE_TOOL`/`UPDATE_SIGNER` as
  given. `build.sh` stays for local releases. CI does not call it because it needs one Apple Silicon machine for
  both artifacts.
- `publish.sh` needs no change: it already takes the tools from `RELEASE_TOOL`/`UPDATE_SIGNER` and uses `gh` with
  `GH_TOKEN`.
- The local procedure (`docs/release.md`) stays valid as the **fallback** (GitHub Actions unavailable, a key
  compromise, §4.5).

### 3.4 macOS runner specifics

- `macos-15` is Apple Silicon (arm64) on the free plan for public repositories. The job checks `uname -m` anyway,
  and `check-dmg` refuses any x86_64 slice (packaging AC-11).
- jpackage comes from the runner's JDK 21 (aarch64, Temurin). Pin the image (`macos-15`, never `macos-latest`) and
  print `java -version` and `sw_vers` into the log; the release log records them instead of the maintainer's Mac.
- Versions as in packaging §3.1: `CFBundleShortVersionString = 1.0.<versionCode>`, and the app reports `<v>` from
  the `telvy-version.properties` resource. `check-dmg --version <v>` checks both.
- The DMG is **ad-hoc signed, not notarized** (no Apple Developer account, packaging §7 decision 3). `hdiutil attach`
  in `check-dmg` gets the license agreement answered as today (`DmgCheck.mountReadOnly`). No Apple credentials exist,
  so none are in CI.
- The libmpv natives are downloaded by `:player:mpv:prepareMpvNatives` from the public `natives-libmpv-*` release
  and verified by its lock (player-mpv). No token is needed.
- The DMG is built on a different macOS than the maintainer's. Hence the first CI release repeats packaging AC-17
  (Gatekeeper override, playback) on the maintainer's Mac (AC-14).

### 3.5 Dry run and rehearsal

- **Dry run** (`dry_run=true`, the default) runs everything up to and including `sign`: the real keys, the real
  `check-apk`/`check-dmg`, manifest, signature and `verify --embedded`. It then runs `publish.sh --dry-run`, which
  only reads GitHub (`gh release view`) and prints the planned `gh` commands. Nothing is uploaded to Releases, and no
  signed file leaves the `sign` job (no artifact). The `publish` job is skipped. A dry run also needs the `release`
  approval, because it uses the secrets.
- **First rehearsal**: the implementation PR is tested in a **throw-away public repository** (for example
  `vlad-dexcom/telvy-release-rehearsal`, deleted afterwards) with **throw-away keys**, exactly like the "Rehearsal
  with throw-away keys" section of `docs/release.md`:
  - commit the throw-away public key and pin, create a `release` environment with throw-away secrets;
  - run a dry run, then a real run against that repository.

  For the real run, `publish.sh`'s `REPO` and `verify-public`'s base URL become overridable through
  `TELVY_RELEASE_REPO`, default `vlad-dexcom/Telvy`, and only the default is ever used in `vlad-dexcom/Telvy`. Then
  the rehearsal ends with a dry run on the real repository and the real keys for the next version.

### 3.6 Rollback

As packaging §8 step 12, with CI specifics:

1. If the run is still waiting for approval: **reject** it in the UI. Nothing was signed.
2. After `publish`: delete the manifest and signature **first** (apps fail closed and keep their version):
   `gh release delete-asset v<v> telvy-update.json --yes` and `… telvy-update.json.sig --yes`. Then delete the run's
   artifacts: `gh run view <id>` lists them, and `gh api -X DELETE repos/vlad-dexcom/Telvy/actions/artifacts/<id>`
   deletes one. They are public on a public repository and expire after 1 day anyway.
3. Fix the problem and release a **new patch version** (new notes, new tag, new run). Never re-use a version whose
   manifest was public.

### 3.7 Baseline Profile (recommendation)

It stays **manual** in the release PR (packaging §8 step 2, tv-performance §3.2):
`ANDROID_SERIAL=emulator-<port> ./gradlew :app:android:generateBaselineProfile` on a TV emulator. The output must be
committed to `main` before tagging. A CI job could only produce it as an artifact, and would need an emulator
(KVM) plus either a third-party emulator action or a long `sdkmanager`/`avdmanager` script, for a profile that is
reviewed in a PR anyway. `preflight` prints the commit that last changed
`app/android/src/main/generated/baselineProfiles/baseline-prof.txt` and **warns** (does not fail) when it is older
than the previous release tag. Revisit if releases become frequent.

### 3.8 End-to-end check (recommendation)

V1–V7 (packaging AC-15/AC-16/AC-17) stays **manual**: a local `0.0.9` build on TV and API 28 **emulators** against the
live manifest, and on the maintainer's Mac for the DMG, recorded in the release log. Automating it would put a
release-signed test APK into CI or require an emulator job. That is not worth it before releases are frequent. A
`fullDebug` APK (debug certificate) must still fail with `CertificateMismatch`.

### 3.9 Workflow static checks (`prePr`)

There is no PR CI, so the workflow is checked locally by `prePr`, through a new root task `checkWorkflows`:

- **Structural rules** (Kotlin, unit-tested, always run), on every file in `.github/workflows/`:
  - triggers ⊆ {`workflow_dispatch`}: no `pull_request`, `pull_request_target`, `push`, `workflow_run`, `schedule`;
  - top-level `permissions: {}`;
  - `contents: write` only in the job named `publish`;
  - `secrets.*` only in jobs with `environment: release`, and `environment: release` only in `sign`;
  - every `uses:` is `actions/<name>@<40-hex>` (GitHub-owned, SHA-pinned);
  - every checkout has `persist-credentials: false`;
  - no `${{ … }}` inside `run:` (only in `env:`/`with:`/`if:`);
  - no `actions/cache`, no `cache:` input, no `ACTIONS_STEP_DEBUG`/`ACTIONS_RUNNER_DEBUG`;
  - `retention-days: 1` on every upload.

  The YAML is parsed with SnakeYAML, already in `gradle/verification-metadata.xml`. If it turns out to be only a
  transitive build-tool dependency, the rules use line-based parsing instead. Either way, no new unverified
  dependency.
- **`actionlint` and `zizmor --offline`** on `.github/workflows/`, versions documented in the README. Decision
  (decision 5): mandatory, so the task fails with an install hint when a binary is missing.

### 3.10 Documentation changes

- This PR:
  - this spec;
  - `packaging.md` §2/§3.4/§8 point here;
  - `docs/updates.md` §2 gets the CI-held key variant and §6 the rotation in CI;
  - `updater.md` §3.4 gets the `--passphrase-stdin` exception.
- Implementation PR:
  - `docs/release.md` becomes the CI procedure, with the local one kept as the fallback;
  - `docs/release-keys.ru.md` gets §9 (secrets, appendix A of this spec);
  - README ("There is no CI" → "no CI for PRs; releases are built by `release.yml`");
  - `telvy-plan.md` §8 items 10/209 (release workflow allowed; PR CI still not used);
  - `.github/dependabot.yml` (`github-actions` ecosystem).

## 4. Security hardening

**The central change**: today the Ed25519 update key and the APK keystore are offline, and a compromise of the
GitHub account or of GitHub cannot push an update that installed apps accept (`docs/updates.md` §1). With keys in CI,
**anyone who can run `release.yml` with the `release` environment can sign an update that every installed app
accepts**. On Android the APK certificate check does not help either, because the keystore is in the same
environment. The GitHub account `vlad-dexcom`, and every token with `repo`/`workflow` scope, becomes the root of
trust for updates. Every rule below narrows that.

### 4.1 Environment `release`

- The four secrets (§5) exist **only** as environment secrets of `release`. There are no repository or organization
  secrets: `gh secret list --repo vlad-dexcom/Telvy` is empty.
- **Required reviewers** = `vlad-dexcom`. "Prevent self-review" is off: the user both starts and approves.
  "Allow administrators to bypass" is **off**. Wait timer 0.
- **Deployment branches and tags** = "Selected branches and tags", only the tag pattern `v*`. A run on a branch, a
  PR merge ref or any other ref cannot enter the environment.
- Only the `sign` job uses `environment: release`, and only the steps that need a secret get it in their step-level
  `env:`. No job-level secrets.
- The approval screen is the review point: before approving, the user checks that the run is on the expected tag
  and commit and that the `android`/`macos`/`preflight` logs are green.

### 4.2 Workflow and repository hardening

- Only `workflow_dispatch` (§3.1). No `pull_request*`, so no workflow ever runs code from a fork or a PR, with or
  without secrets.
- **Actions**:
  - only GitHub-owned actions, the minimum set of §3.2, each pinned by full commit SHA with the version in a comment;
  - `gh`, `apksigner`, `sdkmanager` from the runner image instead of marketplace actions;
  - no `gradle/actions` (no setup or cache action): the wrapper is checked by its pinned SHA-256 (§3.2), and the
    distribution by `distributionSha256Sum` in `gradle-wrapper.properties`.
- Repository settings (Appendix A):
  - Actions policy "Allow actions created by GitHub" only, plus "Require actions to be pinned to a full-length commit
    SHA";
  - default `GITHUB_TOKEN` permissions read-only;
  - "Allow GitHub Actions to create and approve pull requests" off;
  - fork PR workflows "Require approval for all external contributors";
  - a **tag ruleset** on `refs/tags/v*` restricting creation, update and deletion to the repository admin.
- **Permissions**: `permissions: {}` at the top, then per job:
  - `contents: read` everywhere;
  - `contents: write` only in `publish`;
  - nothing else (no `id-token`, `actions`, `packages`).
- **No secret output**:
  - no `set -x`;
  - no `ACTIONS_STEP_DEBUG`/`ACTIONS_RUNNER_DEBUG` (and the user never enables debug re-runs for this workflow);
  - secrets are never in `with:` of an action and never in `run:` text, only in step `env:`;
  - logs and artifacts of a public repository are **public**, so nothing derived from a secret is printed (GitHub's
    masking is a last resort, not the mechanism).
- **No caches**: no `actions/cache`, no `setup-java` cache, no Gradle cache, so a poisoned cache cannot reach the
  release. Gradle dependency verification (`verification-metadata.xml`) runs as in `prePr`.
- **Artifacts between jobs**: `tools`, `android` (unsigned APK + mapping) and `macos` (unsigned-by-us, ad-hoc DMG)
  carry no secret. The only signed artifact, `release`, exists only for a real run, holds the files that become
  public minutes later, and has `retention-days: 1` like all others. `sign` checks the SHA-256 of every input
  artifact against the producing job's outputs, which cannot be changed through the artifact store. `publish`
  re-checks `SHA256SUMS` and `verify --embedded` before uploading.
- **Pinned toolchain**: runner images by name (`ubuntu-24.04`, `macos-15`), SDK platform/build-tools by version,
  Gradle by wrapper checksum. The log records JDK, SDK and macOS versions.
- **Dependabot** gets the `github-actions` ecosystem (weekly). It updates SHAs with their version comments, and every
  update is a normal PR reviewed by the user (with `checkWorkflows` in `prePr`).

### 4.3 Secret handling in the `sign` job

- Files: `umask 077; mkdir -m 700 "$RUNNER_TEMP/keys"`, then
  `printf '%s' "$TELVY_RELEASE_KEYSTORE_B64" | base64 -d > "$RUNNER_TEMP/keys/release.p12"` (the same for the update
  key). `printf` is a builtin, so the value never appears in argv. The update key file is `0600`, which
  `update-signer sign` requires.
- Passwords only via environment variables of the one consuming process: `apksigner --ks-pass
  env:TELVY_RELEASE_STORE_PASSWORD --key-pass env:TELVY_RELEASE_STORE_PASSWORD` (PKCS#12, a single password,
  `release-keys.ru.md` §2), and `--passphrase-stdin` (§3.3). Never on a command line.
- The keystore is deleted right after `apksigner`, the update key right after `sign`, and an `if: always()` step
  removes `$RUNNER_TEMP/keys` even when a step fails. GitHub-hosted runners are ephemeral VMs; the deletion protects
  against later steps of the same job.
- `sign` checks, before signing the manifest:
  - the input artifacts' hashes (§4.2);
  - the APK certificate == `tools/release/apk-signer-sha256.txt` (`check-apk`);
  - `SHA256SUMS` matches `dist/`.

  After signing, it runs `verify --embedded`: only a key embedded in the app at this commit can pass.
- The update key file stays **encrypted** (Argon2id + AES-GCM), and the passphrase is a separate secret. Inside one
  environment that only adds defence in depth (a leak of one value alone is useless), and it lets the same key file
  format and tool be used offline.

### 4.4 Residual risk (accepted by choosing "everything in CI")

- **GitHub account or token compromise** = ability to sign and publish an update for all users (Android and macOS).
  Mitigations:
  - a passkey/security-key 2FA on `vlad-dexcom`;
  - no long-lived PAT with `repo`/`workflow` scope (`gh auth` tokens are reviewed in Settings → Applications);
  - the approval gate (an attacker with the account can approve too, so it protects against tokens/collaborators
    without the account, not against the account);
  - the tag ruleset.
- **No offline recovery key** (decision 1, option A). The existing update key moves into CI, and no key that CI
  cannot reach stays embedded. A compromise of the key therefore lasts until a release, signed with that same key,
  ships a new key (§4.5). Until users have that release, an attacker holding the key can still sign. The user's
  offline backups of the key file (`release-keys.ru.md` §4) cover only **loss** (for example, GitHub access is lost
  or the secrets are deleted), not compromise.
- **GitHub platform or runner compromise** (a malicious action release, a compromised runner image, GitHub-side
  secret exposure). Mitigated by GitHub-owned actions only, SHA pins, no caches, and keys present for a few seconds of
  one job.
- **Withholding** (packaging/updater) is unchanged.
- If any of this is suspected: §4.5.

### 4.5 Key rotation and compromise response

- **Setup (decision 1, option A)**: the **existing** update key (`telvy-update.key`, the one embedded in
  `UpdateTrust.PUBLIC_KEYS` since 0.1.0) and its passphrase become environment secrets (Appendix A). No transition
  release is needed: the first CI release is the next version. The user keeps the two offline encrypted backups of
  the key file (`release-keys.ru.md` §4) and the paper fingerprint for recovery. The rule that the passphrase is
  "only on paper" ends: it is now also a GitHub secret.
- **Routine rotation** (`docs/updates.md` §6, the same in CI):
  1. Create a new key locally.
  2. Release N, signed in CI with the **old** key, embeds {old, new} in `UpdateTrust.PUBLIC_KEYS`.
  3. Replace the two update-key secrets with the new key. From N+1 on, CI signs with the new key.
  4. Remove the old public key two releases later.
- **Suspected compromise** of the update key, the secrets or the account (`docs/updates.md` §7):
  1. **Delete the four environment secrets** (`gh secret delete … --env release`). CI can no longer sign.
  2. Secure the account: passkey, revoke tokens, check collaborators and the environment's deployment history.
  3. Create a new key. Then build one release **locally** (`docs/release.md` fallback) that embeds **only the new
     key** and is signed one last time with the old key, from the offline backup. That is the only way installed
     apps can reach it, and it adds no risk because the attacker may hold the old key anyway.
  4. Put the new key into the secrets and continue with CI. Announce the incident. Until users have that release, a
     forged manifest is possible. Android is **not** protected by the certificate check in this setup, because the
     keystore lives in the same environment.
- **APK keystore compromise**: the certificate cannot be rotated for installed apps (a new certificate breaks
  updates; APK v3 key rotation is out of scope), the same as today (`release-keys.ru.md`). Because both keys share
  the environment, treat it as a compromise of the update key too and follow the steps above.
- Afterwards, as `docs/updates.md` §7 step 4:
  - review account access, revoke tokens;
  - audit releases, runs and environment deployment history (Settings → Environments → release).

## 5. Secrets

| Secret (environment `release`) | Value | Used by |
|---|---|---|
| `TELVY_RELEASE_KEYSTORE_B64` | Base64 (one line) of `telvy-release.p12` | `sign`: decoded to `$RUNNER_TEMP/keys/release.p12` |
| `TELVY_RELEASE_STORE_PASSWORD` | keystore password (= key password for PKCS#12) | `sign`: `apksigner --ks-pass/--key-pass env:` |
| `TELVY_UPDATE_KEY_B64` | Base64 (one line) of the existing update key file `telvy-update.key` (decision 1) | `sign`: decoded to `$RUNNER_TEMP/keys/update.key` (0600) |
| `TELVY_UPDATE_KEY_PASSPHRASE` | passphrase of that key file | `sign`: `update-signer sign --passphrase-stdin` |

The key alias `telvy` is not secret and is written in the workflow. Base64 is single-line (macOS `base64 -i` does
not wrap), so GitHub's masking would match it if it were ever printed. Step-by-step instructions in Russian:
Appendix A (copied into `release-keys.ru.md` §9 in the implementation PR).

## 6. Acceptance criteria

**Workflow and static checks**
- AC-1 `.github/workflows/release.yml` exists. `checkWorkflows` (in `prePr`) passes on it and **fails** on fixture
  workflows that each break one rule of §3.9:
  - a `pull_request` trigger;
  - a tag-pinned action;
  - a third-party action;
  - `contents: write` outside `publish`;
  - a secret outside `sign`;
  - `${{ github.ref_name }}` inside `run:`;
  - `actions/cache`;
  - a missing `persist-credentials: false`;
  - a missing `retention-days`.
- AC-2 `actionlint` and `zizmor --offline` report no findings on `.github/workflows/` (run by `checkWorkflows`;
  behaviour when missing per decision 5).
- AC-3 The workflow validates the ref: on a branch ref, or on a tag like `v1.2`, `v1.2.3-rc1` or `x1.2.3`, the
  `preflight` job fails before any build, and `sign` never starts (dry run on the rehearsal repository).

**Tools**
- AC-4 `update-signer sign --passphrase-stdin`:
  - signs with the passphrase from a piped stdin;
  - refuses a terminal stdin, an empty passphrase, and `--passphrase-stdin` on `keygen`/`pubkey`;
  - never reads an environment variable;
  - the CharArray is zeroed (end-to-end test with the faked console of updater AC-37);
  - the error messages contain no passphrase (sentinel test).
- AC-5 `release-tool preflight --ci`:
  - accepts a tag commit that is an ancestor of `origin/main` (main moved on);
  - rejects a tag commit not reachable from `origin/main`, `HEAD` ≠ tag, and every other AC-9 (packaging) problem;
  - without `--ci`, behaviour is unchanged (temp-repository fixtures).
- AC-6 `manifest.sh --prebuilt` does not call Gradle (stubbed `./gradlew` that fails if called) and produces the same
  manifest as without the flag. `publish.sh` honours `TELVY_RELEASE_REPO` (default `vlad-dexcom/Telvy`) in its
  dry-run output.

**Rehearsal (throw-away repository and keys, §3.5)**
- AC-7 Dry run:
  - `preflight`, `android`, `macos`, `sign` are green;
  - `sign` waited for the environment approval;
  - `check-apk` printed the throw-away certificate equal to the pin, and `verify --embedded` passed;
  - the `publish.sh --dry-run` output lists the four uploads in order and the publish;
  - no release or tag change happened, and the run has no artifact containing `telvy-update.json.sig`.
- AC-8 Real run on the rehearsal repository:
  - the release is published as latest with the six assets of packaging §1;
  - `verify-public` passed in the job;
  - from a shell without credentials, `shasum -a 256 -c SHA256SUMS` passes;
  - `update-signer verify --public-key <throw-away>` passes on the downloaded manifest and signature.
- AC-9 Negative runs on the rehearsal repository:
  - (a) a pin file not matching the keystore: `sign` fails at `check-apk`, before the manifest;
  - (b) a modified input artifact: the input hash check is the script `tools/release/ci/verify-inputs.sh`, and a
    `:tools:release` script test (like the `publish.sh` test of packaging AC-13) shows it fails on one changed byte;
  - (c) a version already published: `publish` refuses;
  - (d) rejecting the approval: no job after `preflight`/`android`/`macos` ran.
- AC-10 Secret hygiene, checked on the rehearsal runs:
  - a search of the complete downloaded logs (`gh run view --log`) finds none of the four throw-away secret values,
    their Base64 or their decoded files;
  - `$RUNNER_TEMP/keys` is gone after a forced failure in `sign` (the `always()` step runs and lists nothing).

**Repository setup (checked by the user, recorded in the implementation PR)**
- AC-11 Environment `release`:
  - required reviewer `vlad-dexcom`;
  - admin bypass off;
  - deployment rule tag `v*` only;
  - four secrets;
  - `gh secret list --repo vlad-dexcom/Telvy` (repository level) is empty.
- AC-12 Actions policy: GitHub-owned actions only, SHA pinning required, default token read-only. The `v*` tag
  ruleset exists. Dependabot has the `github-actions` ecosystem.

**First real release with CI**
- AC-13 A dry run on the real repository for the next version is green, then the real run publishes it.
  `verify-public` passes from a shell without credentials (packaging AC-14).
- AC-14 The end-to-end check of §3.8 (packaging AC-15/AC-16/AC-17) passes against that release, including the
  Gatekeeper path for the CI-built DMG. The release log records the run URL, runner images, JDK and SDK versions.

## 7. Security checklist (project §3)

| § | Applies | How it is satisfied |
|---|---|---|
| 3.1 Network | Yes | Builds download only via Gradle dependency verification and the natives lock. `verify-public` downloads without credentials (packaging AC-12). |
| 3.2 Tokens / secrets | **Core** | Environment-only secrets behind required approval and a `v*`-tag rule (§4.1). Files in `$RUNNER_TEMP` with `0600`, deleted in `always()`. Passwords only via env/stdin of the one consuming process, never argv (§4.3). No debug logging, public logs never contain derived values (AC-10). `checkNoPrivateKeys` unchanged. |
| 3.6 Updates | **Core** | Every packaging check still blocks the release: pin before the manifest, `verify --embedded`, upload order, `verify-public`. Recovery-key setup and rotation (§4.5). The residual risk of keys in CI is documented and accepted (§4.4), with a deviation recorded in `docs/updates.md` §2. |
| 3.10 Supply chain | **Core** | Only GitHub-owned actions, SHA-pinned, Dependabot for SHAs (§4.2). No caches. Wrapper checksum. Pinned runner images and SDK. No Gradle in the job holding secrets. `checkWorkflows` + actionlint + zizmor in `prePr` (AC-1, AC-2). |
| 3.8 Logs | Yes | No `set -x`, no step debug. Tools never print secrets (updater §3.4, packaging AC-3). |
| 3.11 R8 / debuggable | Yes | Unchanged: `fullRelease` only, `check-apk` refuses debuggable/`testOnly`. |
| 3.3–3.5, 3.7, 3.9, 3.12 | No | No app behaviour change. |

## 8. Dependencies

- `packaging`: `:tools:release` (`preflight` gets `--ci`), `tools/release/{manifest,publish}.sh` (`--prebuilt`,
  `TELVY_RELEASE_REPO`), the asset set and upload order, `apk-signer-sha256.txt`, notes.
- `updater`: `:tools:update-signer` (`sign --passphrase-stdin`), `UpdateTrust.PUBLIC_KEYS` (unchanged: the existing
  key), `docs/updates.md`.
- `tv-performance`: Baseline Profile stays manual (§3.7). `preflight` only warns.
- `player-mpv`: natives download on the macOS runner (public, verified by lock).
- Shared files (implementation PR):
  - `.github/workflows/release.yml` (new), `.github/dependabot.yml`;
  - root `build.gradle.kts` (`checkWorkflows` in `prePr`), `build-logic` (the task);
  - `tools/release/**`, `tools/update-signer/**`;
  - `docs/release.md`, `docs/release-keys.ru.md`, README, `telvy-plan.md`.
- Order:
  1. this spec merged;
  2. the implementation PR, with the rehearsal on a throw-away repository (AC-1–AC-10);
  3. the user sets up the environment, rules and secrets (Appendix A, AC-11/AC-12);
  4. the next release is the first CI release (AC-13/AC-14). No transition release is needed (decision 1).

## 9. Resolved decisions

All decided by the user on the spec PR (#104).

1. **Which update key goes into CI.** *Decision*: **A**, the **existing** update key moves into CI (the user's
   choice; the alternative was B, a new CI key with the old one kept offline as an embedded recovery key, which
   needed a locally built transition release). No transition release. The user keeps the offline encrypted backups
   and the paper fingerprint for recovery from loss. *Residual risk*, accepted:
   - the GitHub account `vlad-dexcom` is the **root of trust** for updates: whoever controls it, or a token that can
     run and approve `release.yml`, can sign and publish an update that every installed app (Android and macOS)
     accepts;
   - there is no offline key left to recover with, so after a compromise apps are protected only once they install
     a release, signed with the old key, that embeds a new key (§4.5, `docs/updates.md` §6–§7);
   - the passphrase is no longer "only on paper".

   *Required*: 2FA on the account with a **hardware security key or passkey** (no SMS), and no long-lived PAT with
   `repo`/`workflow` scope (§4.4, Appendix A step 0).
2. **Trigger.** *Decision*: `workflow_dispatch` on a `v*` tag only, with `dry_run` on by default. Pushing a tag starts
   nothing (§3.1).
3. **APK keystore.** *Decision*: in the CI secrets of `release` (everything in CI). The APK certificate check
   therefore does not protect against a compromise of CI or the account (§4.4).
4. **Signed artifact between `sign` and `publish`.** *Decision*: separate jobs (`contents: write` only in
   `publish`), every artifact with `retention-days: 1`, and no signed artifact in a dry run (§3.2, §3.5).
5. **actionlint/zizmor.** *Decision*: mandatory in `prePr` through `checkWorkflows`. A missing binary fails with an
   install hint (§3.9).
6. **JDK on the runners.** *Decision*: the runner image's preinstalled JDK 21 (`JAVA_HOME_21_X64` /
   `JAVA_HOME_21_arm64`), with `java -version` printed. Switch to a SHA-pinned `actions/setup-java` only if an image
   drops JDK 21.
7. **Debug re-runs.** *Decision*: forbidden for `release.yml` and documented (`docs/release.md`, Appendix A).
   GitHub offers no technical block, and anyone with write access can choose "Enable debug logging" on a re-run.

## Appendix A. Настройка секретов и окружения (для владельца ключей)

Всё делается на вашем Mac. Значения ключей и паролей никогда не печатаются в терминал и не попадают в историю
оболочки: файлы передаются через `base64 … |`, пароли вводятся в скрытом приглашении `gh`. Агенту ничего из этого
не передавайте.

**0. Подготовка.** `gh auth login` (ваш аккаунт `vlad-dexcom`). Включите на аккаунте 2FA с passkey или аппаратным
ключом. Удалите лишние Personal Access Tokens со scope `repo`/`workflow` (Settings → Developer settings).

```sh
REPO=vlad-dexcom/Telvy
```

**1. Окружение `release`** (Settings → Environments → New environment → `release`):
- Required reviewers: `vlad-dexcom`. Флажок "Prevent self-review" **выключен** (вы и запускаете, и одобряете).
- "Allow administrators to bypass configured protection rules" — **выключен**.
- Deployment branches and tags → "Selected branches and tags" → Add rule → тип **Tag**, шаблон `v*`.

**2. Настройки Actions** (Settings → Actions → General):
- Actions permissions: "Allow vlad-dexcom, and select non-vlad-dexcom, actions and reusable workflows" →
  только "Allow actions created by GitHub"; включить "Require actions to be pinned to a full-length commit SHA".
- Fork pull request workflows: "Require approval for all external contributors".
- Workflow permissions: "Read repository contents and packages permissions"; флажок "Allow GitHub Actions to create
  and approve pull requests" выключен.

**3. Защита тегов** (Settings → Rules → Rulesets → New ruleset → New tag ruleset): Target `v*`
(`refs/tags/v*`), Restrict creations / updates / deletions, в Bypass list — Repository admin. Enforcement: Active.

**4. Keystore APK.**

```sh
base64 -i ~/Workspace/Keystores/telvy-release.p12 \
  | gh secret set TELVY_RELEASE_KEYSTORE_B64 --env release --repo "$REPO"
security find-generic-password -a "$USER" -s telvy-release-keystore -w | tr -d '\n' \
  | gh secret set TELVY_RELEASE_STORE_PASSWORD --env release --repo "$REPO"
```

**5. Ключ обновлений** (решение 1, вариант A: существующий ключ `telvy-update.key` переносится в CI):

```sh
base64 -i ~/Workspace/Keystores/telvy-update.key \
  | gh secret set TELVY_UPDATE_KEY_B64 --env release --repo "$REPO"
gh secret set TELVY_UPDATE_KEY_PASSPHRASE --env release --repo "$REPO"
# gh спросит значение скрытым вводом: введите пароль ключа (с бумаги) и нажмите Enter
```

- Офлайн-копии файла ключа на флешках и бумажную запись отпечатка оставьте как есть: они нужны, чтобы восстановиться,
  если доступ к GitHub будет потерян или секреты удалены.
- Пароль теперь хранится и в секрете GitHub, поэтому главная защита — аккаунт `vlad-dexcom`. Включите вход по
  passkey или аппаратному ключу (шаг 0) и никому не давайте права записи в репозиторий.
- Отладочный перезапуск ("Re-run jobs" → "Enable debug logging") для `release.yml` не используйте никогда.

**6. Проверка** (печатаются только имена):

```sh
gh secret list --env release --repo "$REPO"   # четыре имени
gh secret list --repo "$REPO"                 # пусто: никаких секретов уровня репозитория
```

**7. Если что-то утекло или вызывает подозрение**: сразу удалите секреты (`gh secret delete <ИМЯ> --env release
--repo "$REPO"` для всех четырёх) и напишите агенту: дальше по §4.5 (ротация через офлайн-копию ключа).

**Релиз** (после мержа релизного PR): `git tag -a v<x.y.z> -m "Telvy <x.y.z>" && git push origin v<x.y.z>`, затем
`gh workflow run release.yml --repo "$REPO" --ref v<x.y.z> -f dry_run=true`. Во вкладке Actions откройте запуск,
проверьте, что тег и коммит верные, а сборки зелёные, и нажмите "Review deployments" → Approve. После зелёного
пробного запуска то же самое с `-f dry_run=false`.
