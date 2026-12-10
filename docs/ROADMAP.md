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

## M1 — core explorer, archives, viewers (done)

UI follows the design canvas (Material You): search pill, tab chips, breadcrumb, tonal type tiles,
floating selection toolbar, tasks sheet with inline conflict card, bottom nav Browse / Recent / Network / Tools.

- [x] Multi-tab browsing, drawer with storage volumes (internal, SD, USB OTG), standard folders, bookmarks
- [x] List and grid views, image/video thumbnails, sort (name/size/date/type, folders first), hidden files
- [x] Background task service (foreground notification, cancel), conflict card: replace / keep both / skip, apply to all
- [x] Recycle bin per volume with restore, purge, empty; undo from the tasks sheet
- [x] Search: substring or glob, type and size filters, recursive, cancellable
- [x] Properties sheet: size and counts, access, MD5 / SHA-1 / SHA-256
- [x] Open, open with, share, FileProvider; "Open as text / hex"
- [x] Picker roles: GET_CONTENT and PICK (single/multiple, MIME filter); "Save to" share target; VIEW intents
- [x] Archives: browse zip / 7z / rar(1.5-4) / tar(.gz/.bz2/.xz) as folders, extract all or selected, password prompts;
      create zip (AES-256 optional), 7z, tar.gz/.xz/.bz2/tar; zip-slip protection
- [x] Viewers: image (zoom, swipe, set as wallpaper), video (Media3), music with background playback
      and notification controls, UTF-8 text editor with find, hex viewer
- [x] Themes: system/light/dark, dynamic colour, four accent palettes
- [x] Home-screen shortcuts to folders
- [x] Recent files (MediaStore) and recent folders

Known gaps carried forward: per-folder view settings, tablet two-pane layout, syntax highlighting,
RAR5 (library limit), 7z encryption on create (library limit), editor migration to TextFieldState.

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
