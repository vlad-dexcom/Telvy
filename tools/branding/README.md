# Telvy branding sources

The launcher icon, Android TV banner and Desktop icons are generated from `render.py` (concept A "Sunset Play" on
the Ember Sunset palette, `docs/specs/designsystem-v2.md` §3.1). All shapes are paths and gradients only; the wordmark
is Manrope ExtraBold (OFL, `core/resources`) converted to outlines. Original artwork: no third-party marks.

```bash
pip install cairosvg pillow fonttools            # cairosvg needs libcairo (macOS: brew install cairo)
python3 tools/branding/export_android.py .       # writes the files below (iconutil: macOS only)
python3 tools/branding/render.py .               # optional previews/contact sheets in build/branding/
```

On macOS with Homebrew prefix the commands with `DYLD_FALLBACK_LIBRARY_PATH=/opt/homebrew/lib`.

| Output | Used by |
|---|---|
| `app/android/src/main/res/mipmap-anydpi/ic_launcher{,_round}.xml` + `drawable/ic_launcher_{background,foreground,monochrome}.xml` | adaptive + themed launcher icon |
| `app/android/src/main/res/drawable/banner.xml` | Android TV banner (320×180 dp) |
| `app/android/src/debug/res/drawable/*` | debug build type: cyan "DEBUG" ribbon on the foreground, monochrome and banner |
| `app/android/src/{debug,benchmarkRelease}/res/values/strings.xml` | labels "Telvy Debug" / "Telvy Bench" (hand-written) |
| `app/desktop/icons/telvy.{icns,ico,png}` | jpackage installers (macOS/Windows/Linux) |
| `app/desktop/src/main/resources/icon/telvy{,-dev}.png` | window/Dock icon; `-dev` for runs from Gradle |

`release` and both flavors (`full`, `foss`) share the release art.
