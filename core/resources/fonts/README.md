# Bundled fonts

Telvy bundles **Inter** (body/UI, 400/600/700) and **Manrope** (headings, 600/700/800) as static, subset TTFs in
`../src/commonMain/composeResources/font/` (spec [designsystem-v2](../../../docs/specs/designsystem-v2.md) §3.3).
Both are licensed under the SIL Open Font License 1.1 (`Inter-OFL.txt`, `Manrope-OFL.txt`, attributed in `NOTICE`).
This directory is not packaged.

- `fonts.lock` — upstream URLs, tags/commits and SHA-256; SHA-256, size, family and weight of each produced file.
- `subset.sh` — the reproducible build (pinned `fonttools` wheel by hash in a throw-away venv; Manrope instanced
  with `varLib.instancer`, both subset with `pyftsubset`). Developer-only: Gradle never runs it.

## Updating

1. Bump the pins (URL, tag/commit, SHA-256) at the top of `subset.sh`. Verify a new upstream hash independently
   (for example the GitHub release digest, the Homebrew cask, or the git blob SHA from the GitHub contents API).
2. Run `core/resources/fonts/subset.sh` (needs `python3`, `curl`, `unzip`). Running it twice gives identical bytes.
3. Copy the printed hashes and sizes into `fonts.lock` (and the upstream pins).
4. `./gradlew :core:resources:desktopTest :core:designsystem:desktopTest` — font integrity (designsystem-v2 AC-10)
   and glyph coverage (AC-9) must be green. Adding a language with a new script fails AC-9 until the unicode ranges
   in `subset.sh` are extended.

Review font updates like dependency bumps: the `fonts.lock` diff plus the upstream release notes.
