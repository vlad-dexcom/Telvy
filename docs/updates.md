# Updates: signing key and release procedure

How Telvy's self-updater is trusted, how the offline manifest-signing key is created and protected, and the exact
steps to sign a release. Normative background: [updater spec](specs/updater.md) §1, §3.4, §7. Applies to the Android
`full` flavor and Desktop; the `foss` flavor has no self-updater.

## 1. Threat model summary

Every release on GitHub Releases carries two extra assets: `telvy-update.json` (the manifest: version, release
notes, and for every artifact its URL, size and SHA-256; for the APK also package name, `versionCode` and the SHA-256
of its signing certificates) and `telvy-update.json.sig` (Base64 Ed25519 signature over a fixed domain prefix
followed by the exact manifest bytes). The app embeds the public key(s) in `UpdateTrust.PUBLIC_KEYS` and checks, in
this order, stopping at the first failure:

1. the signature (before the manifest is even parsed), then the manifest's structure and URLs, and that it is not
   older than the newest manifest it has already verified (rollback guard);
2. that the offered version is newer than the installed one (no downgrade, no reinstall);
3. size and SHA-256 of the downloaded artifact;
4. Android: package name, `versionCode` and signing certificates of the APK must equal the manifest **and** the
   installed app; Desktop: OS code signing (macOS Team ID, Windows Authenticode signer) where the build has the
   identity configured;
5. the file is re-hashed while it is handed to the installer.

What this protects against:

- **Network and GitHub compromise.** HTTPS is not what Telvy relies on. Someone who controls the network, the
  GitHub account or the release assets cannot make the app install anything that the offline key did not sign.
- **Downgrade and rollback.** An older, validly signed release or manifest is refused.
- **A tampered or swapped artifact.** The hash and, on Android, the APK certificate check catch it.

What it does **not** protect against:

- **Compromise of the offline signing key.** Whoever holds the key and its passphrase can sign a manifest. On
  Android the APK signing-certificate check still blocks a foreign APK; on macOS/Windows OS code signing does, where
  configured. Linux and unsigned Desktop builds rely on the manifest key alone. Hence the rules below.
- **Withholding / freeze (residual risk, spec §7 decision 4).** An attacker who controls the network or GitHub can
  keep serving the last validly signed manifest (or none at all) and so hide newer releases. The manifest has no
  expiry because an offline key cannot re-sign on a schedule; rollback to an *older* manifest is refused, but the
  freeze itself is accepted and cannot be detected by the app. Users can always check the releases page manually.
- **A compromised build machine.** The tool signs whatever artifacts it is given; build integrity is `packaging`'s
  job (reproducible builds, release signing).

## 2. Ground rules for the signing key

- The private key exists **only** as an encrypted key file on an **offline (air-gapped) machine** and on its two
  offline backups. It never touches a networked dev machine, CI, a cloud drive, a password manager sync, chat or
  e-mail — not even encrypted. (Exception: the CI-held key variant below.)
- The tool never takes the private key or the passphrase from command-line arguments or environment variables and
  never prints them. The passphrase is typed into the terminal (`System.console()`); without an interactive terminal
  the tool refuses to run key operations (sole exception: `sign --passphrase-stdin` for CI, below).
- **Single-machine variant (accepted for Telvy 0.x, [packaging spec](specs/packaging.md) §7 decision 2).** Instead
  of an air-gapped machine, the encrypted key file lives in `~/Workspace/Keystores/telvy-update.key` (folder mode
  `700`, file mode `600`, outside the repository and any cloud sync) on the maintainer's dev Mac, and `keygen`/`sign`
  run there. Everything else stays: the passphrase is only on paper or in memory (never in the Keychain, a password
  manager or any file), two offline encrypted USB backups, the public-key fingerprint on paper and compared on every
  `sign`. Residual risk: malware on that Mac could capture the passphrase while it is typed and then use the key file.
  Revisit (move to an offline machine) before 1.0, and treat any sign of compromise of the Mac as a key compromise
  (§7). Step-by-step (Russian): [release-keys.ru.md](release-keys.ru.md).
- **CI-held key variant ([release-ci spec](specs/release-ci.md) §4, a documented deviation).** Once release CI is
  implemented, the update key lives as an encrypted key file plus its passphrase in two secrets of the protected
  GitHub environment `release` (required approval by the owner, `v*` tags only) and is used only by the `sign` job
  of `release.yml`, through `update-signer sign --passphrase-stdin` (the one exception to the console-only rule
  above; the tool still never reads argv or environment variables). The key is the **existing** update key (release-ci §9 decision 1, option A): the encrypted key file
  `telvy-update.key` and its passphrase move from the single-machine variant into the secrets, and the
  passphrase is then no longer "only on paper". The owner keeps the two offline encrypted backups and the paper
  fingerprint, to recover from losing GitHub access or the secrets, not from a compromise. Residual risk, accepted:
  the GitHub account `vlad-dexcom` becomes the **root of trust** for updates. Whoever controls it, or a token
  able to run and approve the workflow, can sign updates that every installed app accepts, and on Android the
  APK certificate check does not help (the keystore is in the same environment). §1's "GitHub compromise"
  protection then covers only the platform and the release assets, not the account. Required: 2FA with a
  hardware security key or passkey on the account, and no long-lived PAT with `repo`/`workflow` scope. Rotation:
  a release signed with the old key adds the new key to `UpdateTrust.PUBLIC_KEYS` (§6). Compromise: §7 and
  release-ci §4.5.
- The repository contains no private key. `./gradlew checkNoPrivateKeys` (part of `prePr`) fails if any tracked file
  contains an update-signer key file or a PEM/OpenSSH/PGP private key. If it ever fires, treat the key as
  compromised (§7).
- The key file starts with the line `TELVY-ED25519-KEY-V1`, followed by the Base64 Argon2id salt and the Base64
  AES-256-GCM ciphertext of the 32-byte Ed25519 seed (Argon2id m = 64 MiB, t = 3, p = 1; the header line is the
  AES-GCM associated data). It is created with mode `rw-------`; `sign` refuses a key file that group or others can
  access.

## 3. Passphrase policy

- At least six random Diceware words (or ≥ 20 random characters from a password generator on the offline machine).
  The tool enforces only a minimum of 16 characters; that minimum is not a recommendation.
- Unique to this key; never reused, never typed on a networked machine, never stored digitally.
- Written on paper and kept with (but in a separate sealed envelope from) the paper fingerprint record, or memorized
  by the key owner plus one trusted person. Losing the passphrase means losing the key: follow key rotation (§6)
  before the old key becomes unusable, or the compromise procedure (§7) if neither key nor passphrase is available.

## 4. One-time setup: key generation

On a trusted, networked machine with JDK 21, build the tool's distribution and record its checksum:

```sh
./gradlew :tools:update-signer:installDist
# tools/update-signer/build/install/update-signer/ (bin/ + lib/)
```

`./gradlew :tools:update-signer:run` is fine for `manifest` and `verify --public-key` but cannot read a passphrase
(Gradle provides no terminal), so key operations use the installed script.

(Single-machine variant, §2: skip the transfer and run `keygen` from the installed directory on the dev Mac with
`--out ~/Workspace/Keystores/telvy-update.key`.) Otherwise, copy the `update-signer` directory to removable media and
move it to the **offline machine** (disconnected from every
network, full-disk encryption, JDK 21 installed from verified media). There:

```sh
bin/update-signer keygen --out telvy-update.key
```

- The passphrase is asked twice and must match. The tool refuses to overwrite an existing file.
- It prints the **Base64 public key** and its **SHA-256 fingerprint** (hex of the SHA-256 of the 32 raw key bytes).
  `bin/update-signer pubkey --key telvy-update.key` prints both again later.

Backups and records:

- Copy the encrypted key file to **two offline backups**, e.g. two encrypted USB drives kept in separate physical
  locations. Check both by running `pubkey` against each copy.
- Write the public-key fingerprint on **paper** and store it with the backups; it is the reference every `sign`
  output is compared with.

Embed the public key: on a normal dev machine, open an ordinary PR that adds the Base64 public key (only the public
key — copy it by hand or via the removable media, never the key file) to `UpdateTrust.PUBLIC_KEYS` in
`data/updater/src/commonMain/kotlin/tv/telvy/data/updater/UpdateTrust.kt`. Review that the value's fingerprint
matches the paper record (`update-signer verify` prints the fingerprint of the key that verified, see §5). Until this
PR is merged the updater is `NotConfigured` (no network access) and `packaging` must not publish a public release.

## 5. Per-release procedure

1. **Build** all release artifacts (`packaging`): APK `full`, MSI, DMG, DEB/RPM, with file names exactly as they
   will be uploaded to the release `v<x.y.z>`. Asset names: `telvy-<v>.apk`, `Telvy-<v>-arm64.dmg`,
   `telvy-<v>-mapping.txt`, `SHA256SUMS` (packaging §1). For the currently published set (APK + arm64 DMG) steps 1–3
   and 7 are scripted by `tools/release/{build,manifest,publish}.sh`; see [`release.md`](release.md).
2. **APK certificate.** Read the SHA-256 of the APK signing certificate(s) — the tool never computes it:

   ```sh
   apksigner verify --print-certs dist/telvy-1.2.3.apk
   # Signer #1 certificate SHA-256 digest: <64 hex>  → --apk-cert-sha256 (repeat for every signer)
   ```
3. **Manifest** (networked machine is fine; it holds no secret):

   ```sh
   update-signer manifest --version 1.2.3 --notes-en notes-en.txt --notes-ru notes-ru.txt \
     --artifact android:apk:universal:dist/telvy-1.2.3.apk \
     --artifact windows:msi:x64:dist/Telvy-1.2.3.msi \
     --artifact macos:dmg:arm64:dist/Telvy-1.2.3-arm64.dmg \
     --artifact linux:deb:x64:dist/telvy_1.2.3_amd64.deb \
     --apk-package tv.telvy --apk-version-code 10203 --apk-cert-sha256 <hex> \
     --out telvy-update.json
   ```

   Sizes and SHA-256 are computed from the files; URLs are
   `https://github.com/vlad-dexcom/Telvy/releases/download/v1.2.3/<file name>`. The output is deterministic (sorted
   artifacts, fixed key order, `\n` line endings); `--released-at <ISO-8601 UTC>` pins the timestamp. Release notes
   are plain text (no markup, ≤ 4000 characters, `en` required). The tool refuses a manifest the app would reject.
4. **Transfer** (skipped in the single-machine variant) only `telvy-update.json` to the offline machine (read it there before signing: version and file
   names must be what you expect).
5. **Sign** on the offline machine:

   ```sh
   bin/update-signer sign --key telvy-update.key --manifest telvy-update.json
   ```

   It verifies the new signature with the app's own verifier before writing `telvy-update.json.sig` and prints the
   public-key fingerprint: compare it with the paper record. Bring back only the `.json` and `.sig`.
6. **Verify** against the key that the shipped app embeds, together with the artifacts:

   ```sh
   update-signer verify --embedded --manifest telvy-update.json --sig telvy-update.json.sig --artifacts dist
   ```

   Any signature, validation, size or hash failure exits non-zero. Never upload after a failure.
7. **Upload** all artifacts to the GitHub release first and `telvy-update.json` + `telvy-update.json.sig` as the
   **last** assets, so an app never sees a manifest whose artifacts are not downloadable yet. A prerelease is not
   served by `releases/latest` and can be used for test runs.

## 6. Key rotation

The app accepts up to two embedded keys (any one may verify).

1. Generate the new key offline (§4), with its own backups and paper fingerprint.
2. Ship release N with **both** public keys in `UpdateTrust.PUBLIC_KEYS`, still signed with the old key.
3. From release N+1 on, sign with the **new** key only.
4. Remove the old public key **two releases later** (N+2 or later), so users who skipped a release still have a
   version that trusts the new key. Then destroy the old key file and its backups.

Users on a version older than N can no longer verify updates after step 3; they update manually from the releases
page.

With release CI (§2 CI-held key variant) the same steps apply: release N is built and signed in CI with the old
key, then the two update-key secrets are replaced with the new key before N+1 (release-ci §4.5).

## 7. Compromise response

If the key file and passphrase may be exposed (lost backup with the passphrase, key found on a networked machine,
`checkNoPrivateKeys` finding, unexplained signature):

1. Stop signing with the key. Generate a new key offline (§4).
2. Ship an app release that **removes the compromised key** and embeds only the new one; every later manifest is
   signed with the **new** key only. Installed apps trust only the old key, so they can reach this release only via
   a manifest signed one last time with the old key (no extra risk: an attacker may hold it anyway) or a manual
   install; announce it in the release notes and the README.
3. Until users have that release, a forged manifest is still possible. Android remains protected by the APK
   signing-certificate check (an APK not signed with Telvy's release key is refused), macOS/Windows by OS code
   signing where configured; Linux and unsigned Desktop builds are exposed — announce the incident.
4. Review GitHub account access, rotate GitHub tokens, and audit recent releases and their assets.
