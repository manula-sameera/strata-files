# Strata Files roadmap

Clean-room Kotlin/Compose file manager covering the feature set in [FEATURE_INVENTORY.md](FEATURE_INVENTORY.md).
Every feature is free: no ads, accounts, telemetry or paywall.

## Architecture

- `core:vfs`: pure-Kotlin virtual file system. `VfsPath` (scheme://authority/path), `VfsProvider` per backend,
  `Transfers` for cross-backend copy. Unit-tested on the JVM.
- `app`: Compose UI, view models, Android-only providers (root, SAF, MediaStore).
- Later modules (added when their milestone starts): `core:archive`, `net:smb`, `net:ftp`, `net:sftp`, `net:webdav`,
  `net:cloud`, `server:ftp`, `server:http`, `feature:*` for viewers and tools.

## M0 — scaffold (done)

- [x] Gradle 9.9 / AGP 9.5 / Kotlin 2.5 / Compose BOM 2026.12, minSdk 26, compileSdk 37.1
- [x] `core:vfs` with local provider, natural sort, copy with progress, tests
- [x] All-files-access gate, explorer list, breadcrumbs, back navigation
- [x] Multi-select, copy/cut/paste, rename, delete, new folder/file, sort, show hidden

## M1 — core explorer, archives, viewers

- [ ] Multi-tab windows, left drawer (storage roots, SD/USB OTG, bookmarks, recent)
- [ ] Grid/list/detail views, thumbnails, per-folder view settings
- [ ] Background task service with progress notification, conflict dialog (skip/replace/rename/keep both)
- [ ] Recycle bin (move-to-trash with restore)
- [ ] Search (name, type, size, date; recursive, cancellable)
- [ ] Properties dialog (size calc, checksums MD5/SHA-1/SHA-256, permissions)
- [ ] Open-with, share, `FileProvider`, file-type association overrides
- [ ] Picker roles: `GET_CONTENT`, `OPEN_DOCUMENT_TREE`-style folder pick, "Save to" from share sheet, ringtone/wallpaper pick
- [ ] Archives: zip (incl. AES/ZipCrypto), 7z, tar, gz, bz2, xz; read rar; browse archives as folders
- [ ] Viewers: image (zoom, slideshow, crop, set wallpaper), audio player service with playlists, video player (Media3),
      text/code editor with syntax highlight, hex viewer
- [ ] Themes (light/dark/dynamic, accent, folder icon tint), tablet two-pane layout
- [ ] Home-screen shortcuts to folders

## M2 — network

- [ ] LAN scan + SMB 2/3 (smbj), saved servers, credentials in Android Keystore
- [ ] FTP/FTPS (Apache Commons Net), SFTP (sshj), WebDAV
- [ ] FTP server on device: off by default, per-session password, bind to Wi-Fi only, auto-stop
- [ ] HTTP share server: same safeguards (avoid the CVE-2019-6447 class of bug)
- [ ] Bluetooth file send/receive

## M3 — tools

- [ ] Storage analyser: largest files/folders, duplicates (hash), junk (empty dirs, caches, APKs), new files
- [ ] App manager: list, backup APK/split APKs, uninstall, share, open in store
- [ ] Root explorer via `su` (libsu): mount rw, chmod/chown, system paths
- [ ] Auto-backup of chosen folders to any VFS target on a schedule (WorkManager)
- [ ] Hidden list, gestures, encryption of single files (AES-GCM, password)

## M4 — cloud, cast, transfer, media editing

- [ ] Cloud drives via official APIs: Google Drive, OneDrive, Dropbox, Box, plus generic WebDAV for others
- [ ] DLNA/UPnP renderer discovery + cast; Chromecast (optional, needs Play Services)
- [ ] Device-to-device Wi-Fi transfer (Nearby/Wi-Fi Direct or local HTTP with QR pairing)
- [ ] Basic video tools: trim, rotate, speed (Media3 Transformer)
- [ ] Download manager for URLs
