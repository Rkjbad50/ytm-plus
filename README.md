# YTM Plus

A clean, lightweight Android music streaming and offline playback app (`com.ytmplus.app`) built on top of [`grapedjuice/aeri-mobile`](https://github.com/grapedjuice/aeri-mobile) (GPL-3.0), enhanced with a built-in **JioSaavn AAC 320 kbps** primary audio source, automatic album-search fallback, YouTube Music fallback, quality-aware streaming across all sources, and lean Developer Options.

> **Disclaimer:** YTM Plus is an independent, unofficial client and is not affiliated with, endorsed by, or sponsored by YouTube, Google, or JioSaavn.

---

## Features

### Audio & Source Pipeline
- **Built-in JioSaavn Provider (Primary):**
  - Streams decrypted **AAC 320 kbps / 160 kbps / 96 kbps** audio with strict title, variant (`remix`, `slowed`, `live`, `acoustic`, etc.), artist, and duration matching.
  - **Automatic Fallback Chain:**
    1. Primary: `search.getResults`
    2. Automatic backup (when search returns empty): `autocomplete.get` → `content.getAlbumDetails` *(toggleable in `Settings → Sources` & `Developer options`)*
    3. Final fallback: YouTube Music (`VISIONOS` → `IOS_PRODUCER` → signed-in/JS)
- **Unified Audio Quality Settings (All Sources):**
  - **High:** JioSaavn AAC `320 kbps` (or `160 kbps`), YouTube Music Premium `256 kbps` (or `128 kbps`), or best available from custom sources.
  - **Standard:** JioSaavn AAC `160 kbps`, YouTube Music `128 kbps`.
  - **Data saver:** JioSaavn AAC `96 kbps`, smallest YouTube Music stream.
  - Separate Wi-Fi and mobile data quality controls, plus loudness normalization.
- **Custom Audio Sources:** Add, reorder, toggle, and test your own HTTPS or local-network audio sources from `Settings → Sources`.

### Playback, Lyrics & Offline
- Gapless playback, crossfade transitions, skip silence, speed/pitch controls, reverb, and built-in equalizer with AutoEq headphone presets.
- Synced lyrics with word-level/karaoke highlighting, translation, romanization, and configurable lyrics providers.
- Offline downloads (Wi-Fi only option, format/quality controls, smart downloads, export to device storage).
- Audio cache management and automatic playback queue continuation.

### UI & Controls
- Clean, modern Jetpack Compose Material 3 interface with centered **YTM Plus** branding and adaptive launcher icon.
- **Lean Settings:** Discord and Computer/Aeri Link sections removed from Settings and Play On sheets for a focused mobile experience.
- **Developer Options (`Settings → Developer options`):**
  - App version & package info
  - Live playback details (`origin`, `codec`, `kbps`, `kHz`, `track ID`)
  - Network & HLS status
  - Quick toggles for JioSaavn primary source & album fallback
  - Audio cache size/clear & offline downloads size
  - In-memory redacted resolver log (`DevLog`, max 120 lines) with Copy & Clear actions

### Privacy & Backup
- Listening history controls, local backup/restore, and optional automatic weekly backups.
- No hardcoded API keys, passwords, or upstream updater/donation links.

---

## Tech Stack & Modules

- **Language & UI:** Kotlin, Jetpack Compose, Material 3, Coil
- **Audio & Networking:** Media3 / ExoPlayer, OkHttp, QuickJS JNI solver
- **Gradle Modules:** `:app`, `:player`, `:innertube`, `:solver`, `:cast`, `:jam`, `:link`
- **Target:** Android 8.0+ (`minSdk = 26`, `targetSdk = 37`, `arm64-v8a` release APK ~`5.86 MB`)

---

## Building from Source

### Prerequisites
- JDK 17
- Android SDK (with `compileSdk 37.2` and NDK `27.3.13750724`)
- Gradle `9.9.4` (or project wrapper)

> **Windows Note:** If your workspace path contains spaces, run Gradle from a space-free directory junction (e.g. `D:\ytm-plus`) because `ndk-build` fails on paths with spaces.

### Commands

```bash
# Run Settings index verification tests
gradle :app:testDebugUnitTest --tests "io.github.grapedjuice.ytmrs.ui.settings.SettingsIndexTest"

# Build minified arm64-v8a release APK
gradle :app:assembleRelease
```

To sign releases with your own key, create an untracked `keystore.properties` file in the repository root (never commit keystores or passwords).

---

## License & Attribution

This project is licensed under the **GNU General Public License v3.0 (GPL-3.0)**.

- Based on [`grapedjuice/aeri-mobile`](https://github.com/grapedjuice/aeri-mobile) (commit `6bf2bf7`).
- Full license text and third-party notices are preserved in [LICENSE](LICENSE), [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md), and the [`licenses/`](licenses/) directory.
