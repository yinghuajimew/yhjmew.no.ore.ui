# Changelog

English · [中文](./CHANGELOG.zh-CN.md) · [Back to README](./README.md)

Versions are listed newest first. Only released versions appear here; work in progress lives in the
commit log.

---

## 2.8

The clone-package work is finally finished, plus the package renaming implementation was replaced and a
crash on launch was fixed.

### Fixed

- **The clone package name was replaced twice.** `setPackageName` rewrote `package` first, then the
  derived-name pass matched the `oldpkg.` prefix again, producing
  `com.mojang.minecraftpe.ghjjklyui.ghjjklyui` — out of sync with the resource table, so MT could not
  read the app info and showed a grey icon, and the APK would not install.
- **Component class names were rewritten along with the package name.** `android:name` on
  `activity` / `service` / `receiver` / `provider` points at real classes in the dex; a blanket replace
  left classes that do not exist. Identifiers (`authorities`, permission names) are still rewritten,
  class names are now left alone.
- **`resources.arsc` was compressed.** Packages with targetSdk >= 30 require it STORED and 4-byte
  aligned; compressed, the platform refuses to parse it
  (`INSTALL_PARSE_FAILED_RESOURCES_ARSC_COMPRESSED`). Repacking now passes `mayCompress = false` and
  adds a 4-byte alignment rule for `.arsc`.
- **Crash on launch.** ARSCLib's jar bundles empty stubs for classes Android already provides
  (`android/util/AttributeSet`, `android/content/res/XmlResourceParser`, `org/xmlpull/v1/*`). Shipped
  in the dex they shadowed the real implementations, so FileProvider read empty meta-data:
  `Missing android.support.FILE_PROVIDER_PATHS meta-data`. It now uses a local jar with those removed.
- **A failed DEX pass produced a broken APK.** Failure used to mean "skip the injection", dropping
  `classes.dex` entirely. It now throws and aborts.

### Changed

- **Package renaming now uses ARSCLib.** It reads `AndroidManifest.xml` and `resources.arsc` and writes
  them back whole. The old code parsed chunks by hand and patched the string pool in place, which meant
  a new package name could not be longer than the old one (`com.mojang.minecraftpe` capped at 22
  characters) — that limit is gone.
- **Logging is handled by `LogUtil`**, synced to both the screen and `log.txt`; `SignatureManager` is
  now a singleton.
- Removed a batch of dead code: the old hand-rolled repacking path, `AppLocale`, unreferenced utility
  methods, and the retired Guangya / 123 cloud drives.
- Dependency updates: appcompat 1.7.1, okhttp 5.5.1; narrowed the R8 keep rules (no longer keeping all
  of apksig / java.security).
- New unit tests covering the manifest/ARSC round trip on real files and the regressions above.

---

## 2.7

Stability and polish. The dependency build no longer crashes on launch, both SOs read config from
either game-data path, and there is a dark mode.

### Added

- **Dark mode.** Settings has a new Appearance row: follow system, light, or dark. Every colour now
  comes from theme resources, so dark mode no longer leaves white buttons on a dark background.
- **A China-mainland update mirror.** `yhjmew.com` is tried last — it is reachable only from mainland
  China, so putting it first would stall everyone else on a 10-second timeout.

### Fixed

- **The dependency build crashed on every launch.** Its preloader depended on the game's own
  `libc++_shared.so`, while the mod statically linked its own copy; freeing memory across the two
  allocators aborted with `Pointer tag for 0x... was truncated`. The preloader is now built from
  source with a statically linked runtime, and it ended up smaller than before (1.99 MB vs 3.7 MB).
- **Config was read from only one path.** Modified builds move game data to `/games/com.mojang`,
  stock builds keep it in `Android/data`. Whichever copy of `config.json` is newer (by mtime) now
  wins, and is synced to the other location.

### Changed

- Cloud-drive features (accounts, segment count, and Quark/UC download sources) appear only in the
  Chinese UI.
- The clone package name is no longer length-limited, and the normal-processing log no longer prints
  the detected package name and the old maximum length.
- The log file is cleared on every launch.
- All `package-info.xml` handling was removed — Minecraft PE does not ship that file.

### Removed

- **Guangya cloud drive.** Its web downloads are size-limited for non-members (`code=254`), which
  makes it useless for game packages even after transferring the share to your own drive.

---


## 2.4

The big one: the app now fetches the game for you, and the patching side got a lot sturdier.

### Added

- **Built-in version picker with download.** Browse official Bedrock releases, see sizes and
  architecture, and download straight into `/storage/emulated/0/Download/Minecraft_oreUI/` — a public
  folder, not the app's private one.
- **Segmented download.** The OneDrive mirror supports HTTP `Range`, so the package is split across
  several parallel connections instead of one. On a 700 MB package this is the difference between
  half an hour and a few minutes.
- **Pause / resume / delete**, from the app *and* from an expandable notification with a pause or
  resume button.
- **Process straight from the download list.** A finished package gets a *Process* button that asks
  normal vs. coexistence and starts immediately — no round trip through the document picker.
- **Configurable thread count.** Presets `1 / 2 / 4 / 8 / 16` plus a custom 1–16, default 4.
  Setting 1 disables splitting entirely.
- **English / 简体中文 / 繁體中文**, following the system locale by default.
- **Coexistence build** can now be installed alongside the untouched game.

### Fixed

- **Progress stuck at 0% and the notification showing a spinner forever.** The version probe hits
  the mirror's rate limiter (`429`) very easily — two `bytes=0-0` requests in the same second and the
  second one is rejected. Since the total size was unknown, the percentage had a zero denominator and
  the progress bar fell back to indeterminate. The probe now retries with backoff, honours
  `Retry-After`, and — if it still fails — reads the real size out of the first `Content-Range` it
  sees and re-plans the segments around it without discarding downloaded bytes.
- **"Merging files…" stayed in the notification after the download finished.** The foreground
  notification was removed *after* the done notification had replaced it, which took the new one with
  it.
- **Resuming could download the wrong version.** Resuming `1.26.52.3` looked the version up with a
  fuzzy query that returns the whole `1.26` series and took the first result — which is `1.26.60.4`.
  Lookups are now exact-match only.
- **0-byte output when the mirror ignored `Range`.** The single-segment path computed a segment length
  of zero.

### Changed

- The **Download game** button moved out from between the two process buttons; it now sits on its own
  row, right-aligned above **Coexistence processing**.
- Both native libraries rebuilt with **16 KB page alignment** (Dimensity 9400+ and similar).
- `update.json` is valid JSON again (changelogs contained raw newlines).
- The standalone library no longer crashes on every second launch, and its config recovers properly
  after a Minecraft update.

### Native

- Signature coverage extended to **1.21.90 – 1.26.60**; `1.26.60` is the first fallback entry.
- Standalone: replaced the synchronous hook with a background thread plus self-verification.
- With preloader: added dual-channel logging, native crash dumps, a logcat snapshot and a device info
  header.

---

## 2.3

- 16 KB page alignment for the standalone library.
- Updated signatures to cover 1.26.50.
- Removed the unused `AppTheme` styles.

## 2.2

- Added the download page with OneDrive support.
- Added 繁體中文 and English.

## 2.1

- Rewrote the repacking pipeline: streaming rewrite, signature v2/v3, unified 2008-01-01 timestamps.

## 2.0

- First public build: normal and coexistence processing, on-device repacking and signing.
