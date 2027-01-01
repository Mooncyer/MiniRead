# MiniRead

[![CI](https://github.com/Mooncyer/MiniRead/actions/workflows/build-apk.yml/badge.svg)](https://github.com/Mooncyer/MiniRead/actions/workflows/build-apk.yml)
[![License: AGPL-3.0-only](https://img.shields.io/badge/License-AGPL--3.0--only-blue.svg)](LICENSE)
[![Latest release](https://img.shields.io/github/v/release/Mooncyer/MiniRead?display_name=tag)](https://github.com/Mooncyer/MiniRead/releases)

MiniRead is a lightweight native document reader built for Android smartwatches using the [MiniUI 0.2.3-Beta](https://github.com/Mooncyer/MiniUI) full-stack framework. It supports `.txt`, `.md`, and lightweight native `.epub` books, a bookshelf folder, long-document paging, resume reading, `.txt`/`.md` editing, rotary crown scrolling, and English/Chinese localization.

[中文 README](README.md) · [Architecture](docs/ARCHITECTURE.md) · [Building & Release](docs/BUILDING.md) · [Changelog](docs/CHANGELOG.md)

## Highlights

- **Zero-Permission Default Library & Bookshelf**: Stores documents in app-specific external storage (`getExternalFilesDir(null)` with `BookShelf/`, falling back to `filesDir`) so launching, reading, editing, and bookshelf management require zero storage permissions; supports `ACTION_OPEN_DOCUMENT` file import and `ACTION_OPEN_DOCUMENT_TREE` folder import to migrate legacy libraries.
- **Optional Legacy All-Files Access**: Retains `MANAGE_EXTERNAL_STORAGE` strictly as an opt-in toggle under Settings → Library for direct access to `/storage/emulated/0/MiniRead/`, with an explicit UI tip and copyable ADB command for watches missing the system permission page.
- **Lightweight Native `.epub` Support**: Zero extra runtime dependencies for EPUB 2/3 parsing (path-traversal guards, zip-bomb caps, DRM detection); shows per-chapter progress and "Continue reading", crown progress scrubbing, previous/next chapter links, and read-only `EpubImageProvider` external image viewing.
- **Paged Reading, Editing & External Delete Classification**: `.txt`/`.md` uses ~12 KiB UTF-8 sliding windows (capped at `6` loaded pages), 350 ms debounced progress saving, and `fd.sync()` atomic writes; external `ACTION_VIEW` files stay in a protected temp cache and classify delete capability across `SAF`, `MediaStore`, writable `file://`, and read-only `FileProvider` (disabling delete with a clear reason when disallowed).
- **Watch Full-Stack & Predictive Back to Home**: Adopts `MiniSwipeBackLayout`, `MiniBackDispatcher`, `MiniHomeExit` (`removeTask = true`), `MiniDialogSwipe`, `MiniWindowBars`, `MiniDialogHost`, `MiniScrollState`, translucent window themes (dropping fixed portrait orientation for API 26+ compatibility), and new XML adaptive launcher icons.
- **Crown Dispatch & Progressive Settings**: Drops the old `AXIS_HSCROLL` vertical fallback and adopts `MiniUI 0.2.3-Beta` `CrownDispatcher` (`STANDARD` / `VERTICAL_WHEEL` / `ROTARY_ENCODER`); reorganizes Settings into progressive subpages with in-app language switching and zero-network `ACTION_VIEW` update checking.
- **Lifecycle & Memory Governance**: Routes durable file writes through the process-scoped single-thread `MiniReadExecutors.submitWrite` so recreation never interrupts atomic writes, and trims non-essential caches in `onStop()` / `onTrimMemory()`.

## Download & Install

Download the signed APK and `SHA256SUMS.txt` from [GitHub Releases](https://github.com/Mooncyer/MiniRead/releases/latest) (pure Kotlin with no native `.so` libraries; ABI splits are omitted unless necessary, and APK filenames follow `MiniRead-v0.2.1-Beta.apk` or `MiniRead-v0.2.1-Beta-armeabi-v7a.apk` if split):

```bash
sha256sum -c SHA256SUMS.txt
adb install -r MiniRead-v0.2.1-Beta.apk
```

`0.2.1-Beta` uses the same release signature as `0.1.x` / `0.2.0` and upgrades in place.

To enable optional direct access to legacy `/storage/emulated/0/MiniRead/` on watches lacking a system authorization screen:

```bash
adb shell appops set mini.read MANAGE_EXTERNAL_STORAGE allow
```

## Permissions & Privacy

- **Zero network**: Requests no `INTERNET` permission; documents stay local with zero ads or telemetry. "Check for updates" opens the Releases URL in the system browser.
- **Zero-permission default launch**: App-specific storage needs no permissions for core reading, editing, and bookshelf flows.
- `MANAGE_EXTERNAL_STORAGE` (opt-in legacy folder only), `READ_EXTERNAL_STORAGE` (`maxSdkVersion=32`), and `WRITE_EXTERNAL_STORAGE` (`maxSdkVersion=29`) are never mandatory startup gates.

## Stack & Requirements

| Item | Value |
| --- | --- |
| Application ID | `mini.read` |
| Version | `0.2.1-Beta` (`versionCode=9`) |
| UI Framework | [MiniUI 0.2.3-Beta](https://github.com/Mooncyer/MiniUI) (vendored Maven + SHA-256 verified) |
| Min / Target / Compile SDK | API 23 / API 30 / API 36 |
| ABIs | Pure Kotlin (no `.so`, single APK) |
| Toolchain | Kotlin `2.5.0`, AGP `9.5.3`, Gradle `9.9.4`, JDK 17+ |

## Build From Source

`vendor/miniui/` bundles `MiniUI 0.2.3-Beta` and Gradle verifies `.sha256` sidecars during configuration (`.gitattributes` disables line-ending conversion for that folder to preserve exact checksummed bytes):

```bash
./gradlew testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest
```

Use `gradlew.bat` on Windows PowerShell. See [Building & Release](docs/BUILDING.md) for signing and isolated `validation` builds.

## Repository Layout

| Path | Purpose |
| --- | --- |
| [`app/src/main/`](app/src/main/) | Native Kotlin View source, Manifest, EPUB/Markdown parsers, and XML adaptive icons |
| [`app/src/test/`](app/src/test/) | 46 JVM unit tests (file safety, sorting, EPUB, paging, Markdown, progress indices) |
| [`app/src/androidTest/`](app/src/androidTest/) | 4 Android instrumentation smoke tests |
| [`vendor/miniui/`](vendor/miniui/) | Pinned MiniUI 0.2.3-Beta Maven repository and checksums |
| [`docs/`](docs/) | Requirements, architecture, build, maintenance, and crown notes |

## License

Licensed under [GNU Affero General Public License v3.0](LICENSE) (`AGPL-3.0-only`). Built on [MiniUI 0.2.3-Beta](https://github.com/Mooncyer/MiniUI) (`AGPL-3.0-only`).
