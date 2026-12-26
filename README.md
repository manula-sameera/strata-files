# Strata Files

An open file manager for Android written in Kotlin and Jetpack Compose, with a Material You interface.
Its feature set is modelled on a well-known Android file explorer (see [docs/FEATURE_INVENTORY.md](docs/FEATURE_INVENTORY.md))
but everything here is written from scratch. Every feature is free: no ads, accounts, telemetry or paywall.

## Download

Get the latest APK from [Releases](https://github.com/manula-sameera/strata-files/releases/latest). Android 8.0 or
newer. The app can check for new releases itself (Settings › Updates).

## Features (milestone M1)

- **Browse:** tabs, drawer with storage volumes (internal, SD card, USB OTG), standard folders and bookmarks,
  nine layouts (icons, list or details, each large, medium or small) with image and video thumbnails, sorting,
  hidden files, recent files and folders.
- **File operations:** copy, move, rename, delete, new file/folder, multi-select. Long operations run in a
  foreground service with a progress notification; name conflicts offer replace, keep both or skip.
- **Recycle bin** per volume, with restore, purge and undo.
- **Search** by name (substring or `*`/`?` glob), type and size; open a result's location, or select results to
  copy, move, share or delete them.
- **Properties:** sizes, item counts, access, MD5 / SHA-1 / SHA-256.
- **Archives:** open zip, 7z, RAR (1.5 to 4), tar, tar.gz/.bz2/.xz as folders; extract all or selected items,
  with password prompts; create zip (optional AES-256), 7z and tar archives.
- **Viewers:** images (zoom, swipe, set as wallpaper), video (drag to seek or change brightness and
  volume, pinch to zoom, fit / crop / stretch / 100%), music with background playback, text editor, hex viewer.
- **System integration:** file picker for other apps, "Save to Strata Files" share target (the folders you last
  saved to also appear in the share sheet's top row), open files from other apps, home-screen shortcuts to folders.

## Features (milestone M2: network)

- **Network locations:** Windows shares and NAS drives (SMB 2/3), FTP and FTPS, SFTP (password or key),
  WebDAV (Nextcloud, ownCloud, NAS). Browse, copy, move, rename, delete, search and extract archives on them like
  local folders. Saved servers show in the drawer; passwords and keys are encrypted with a key in the Android
  Keystore. Unknown SSH host keys and self-signed certificates are shown for you to confirm, then pinned.
- **Find servers** on your Wi-Fi (mDNS and a scan for SMB), with "Test connection" before saving.
- **FTP server** and **share link** (read-only browser access to one folder), both off until you start them,
  with a new password or link each time, reachable only from the same Wi-Fi or your hotspot, stopping on their
  own when the network changes or nobody uses them.
- **Send via Bluetooth** from the selection menu.

## Features (milestone M3: tools)

- **Storage analysis** of a volume, any folder or a network location: largest files, the folders that hold the
  space, duplicates (same size, then same SHA-256), junk (empty folders, app caches, thumbnail folders, leftover
  APKs, temp files) and new files, with a review list before anything is deleted (to the recycle bin where possible).
- **App manager:** user and system apps with size, version and last use; back up APKs (split APKs as `.apks`),
  reinstall backups, uninstall, share, open in the store or in app info.
- **Root explorer** for rooted phones, off until you turn it on in Settings: browse `/`, remount system partitions
  read-write, change permissions and owner.
- **Auto backup** of chosen folders to another folder, USB drive or saved network location, on a schedule, copying
  only new and changed files, with Wi-Fi-only and charging-only options and a log of each run.
- **Encrypt files** with a password (AES-256-GCM, format in [docs/ENCRYPTION.md](docs/ENCRYPTION.md)).
- **Hidden list** to keep chosen files and folders out of listings, and **gestures**: draw a shape to open a
  folder or tool.

## Features (milestone M4: cloud, cast, transfer, media)

- **Cloud drives:** Google Drive, OneDrive, Dropbox and Box, browsed like any folder. Sign-in in the browser; the
  build needs its own OAuth app registrations ([docs/CLOUD.md](docs/CLOUD.md)).
- **Play on TV** (DLNA): send a video, song or photo to a TV or speaker on the same Wi-Fi.
- **Send files** to another phone running Strata Files on the same Wi-Fi, encrypted, after both screens show
  the same pairing code.
- **Edit video:** trim, rotate, change speed or remove sound, saved as a copy.
- **Downloads:** paste a link; pause, resume and retry.

Later milestones and known gaps are in [docs/ROADMAP.md](docs/ROADMAP.md).

## Build

Requirements:

- JDK 17 or newer (Android Studio's bundled JBR works).
- Android SDK with platform `android-37.1` and build-tools 37. Point `ANDROID_HOME` at it, or create
  `local.properties` with `sdk.dir=...` (this file is not committed).

```sh
./gradlew :core:vfs:test :core:archive:test \
  :core:analyzer:test :core:root:test :core:backup:test :core:crypto:test :core:gesture:test \
  :net:common:test :net:ftp:test :net:sftp:test :net:smb:test :net:webdav:test \
  :server:ftp:test :server:http:test           # JVM tests, no Android SDK needed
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
| `core/analyzer` | Storage analysis over any provider: sizes, duplicates, junk, new files. |
| `core/root` | Root file system provider over a `su` shell, chmod/chown, remount. |
| `core/backup` | Incremental folder backup engine and schedule maths. |
| `core/crypto` | Password-based single-file encryption (`.senc`). |
| `core/gesture` | Recognises drawn single-stroke gestures. |
| `net/common` | Shared network code: saved-location model, credentials lookup, host key/certificate pinning, connection pool, LAN scan. |
| `net/smb`, `net/ftp`, `net/sftp`, `net/webdav` | One storage provider per protocol (smbj, Commons Net, sshj, OkHttp). |
| `server/ftp`, `server/http` | The FTP server and the read-only HTTP share that run on the phone. |
| `net/cloud` | Google Drive, OneDrive, Dropbox and Box as storage providers. |
| `net/upnp` | DLNA/UPnP renderer discovery and playback control. |
| `net/transfer` | Encrypted phone-to-phone transfer protocol with pairing codes. |
| `net/download` | Resumable HTTP(S) downloads into any folder. |
| `app` | Android app: Compose UI, background task service, media playback, system integration. |
| `docs/` | Architecture, roadmap, feature inventory, clean-room and security rules. |

See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) for how the pieces fit together and how to add a storage backend.

## Project rules

- [docs/CLEAN_ROOM.md](docs/CLEAN_ROOM.md): how the reference app may and may not be used.
- [docs/SECURITY.md](docs/SECURITY.md): rules for servers, credentials, root, permissions and file access.

The SMB tests include an integration test against a private Samba instance; it runs only when `smbd` is
installed and the tests run as root, and is skipped otherwise.

## License

MIT, see [LICENSE](LICENSE). Third-party libraries keep their own licences, listed in
the app under Settings › About › Open-source licences.
