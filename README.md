# Strata Files

An open file manager for Android written in Kotlin and Jetpack Compose, with a Material You interface.
Its feature set is modelled on a well-known Android file explorer (see [docs/FEATURE_INVENTORY.md](docs/FEATURE_INVENTORY.md))
but everything here is written from scratch. Every feature is free: no ads, accounts, telemetry or paywall.

## Features (milestone M1)

- **Browse:** tabs, drawer with storage volumes (internal, SD card, USB OTG), standard folders and bookmarks,
  list or grid view with image and video thumbnails, sorting, hidden files, recent files and folders.
- **File operations:** copy, move, rename, delete, new file/folder, multi-select. Long operations run in a
  foreground service with a progress notification; name conflicts offer replace, keep both or skip.
- **Recycle bin** per volume, with restore, purge and undo.
- **Search** by name (substring or `*`/`?` glob), type and size.
- **Properties:** sizes, item counts, access, MD5 / SHA-1 / SHA-256.
- **Archives:** open zip, 7z, RAR (1.5 to 4), tar, tar.gz/.bz2/.xz as folders; extract all or selected items,
  with password prompts; create zip (optional AES-256), 7z and tar archives.
- **Viewers:** images (zoom, swipe, set as wallpaper), video, music with background playback, text editor, hex viewer.
- **System integration:** file picker for other apps, "Save to Strata Files" share target, open files from other
  apps, home-screen shortcuts to folders.

Next milestones (network, tools, cloud) are in [docs/ROADMAP.md](docs/ROADMAP.md).

## Build

Requirements:

- JDK 17 or newer (Android Studio's bundled JBR works).
- Android SDK with platform `android-37.1` and build-tools 37. Point `ANDROID_HOME` at it, or create
  `local.properties` with `sdk.dir=...` (this file is not committed).

```sh
./gradlew :core:vfs:test :core:archive:test   # JVM unit tests, no Android SDK needed
./gradlew :app:assembleDebug                   # APK in app/build/outputs/apk/debug/
./gradlew :app:lintDebug                       # Android lint
```

On Windows use `gradlew.bat`.

After installing on Android 11 or newer, the app asks for **All files access** in system settings.
For a test device you can grant it with:

```sh
adb shell appops set dev.strata.files MANAGE_EXTERNAL_STORAGE allow
```

## Project layout

| Path | What it is |
|---|---|
| `core/vfs` | Pure-Kotlin virtual file system: paths, providers, copy/move/delete engine, recycle bin, search. |
| `core/archive` | Archive readers and writers, plus a read-only provider that shows an archive as folders. |
| `app` | Android app: Compose UI, background task service, media playback, system integration. |
| `docs/` | Architecture, roadmap, feature inventory, clean-room and security rules. |

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for how the pieces fit together and how to add a storage backend.

## Project rules

- [docs/CLEAN_ROOM.md](docs/CLEAN_ROOM.md): how the reference app may and may not be used.
- [docs/SECURITY.md](docs/SECURITY.md): rules for servers, credentials and file access.

## License

MIT, see [LICENSE](LICENSE). Third-party libraries keep their own licences.
