# Strata Files roadmap

Clean-room Kotlin/Compose file manager covering the feature set in [FEATURE_INVENTORY.md](FEATURE_INVENTORY.md).
Every feature is free: no ads, accounts, telemetry or paywall.

## Architecture

- `core:vfs`: pure-Kotlin virtual file system. `VfsPath` (scheme://authority/path), `VfsProvider` per backend,
  `Transfers` for cross-backend copy. Unit-tested on the JVM.
- `app`: Compose UI, view models, Android-only providers (root, SAF, MediaStore).
- `core:archive` (M1); `net:common`, `net:smb`, `net:ftp`, `net:sftp`, `net:webdav`, `server:ftp`, `server:http` (M2);
  `core:analyzer`, `core:root`, `core:backup`, `core:crypto`, `core:gesture` (M3).
- Later modules (added when their milestone starts): `net:cloud`, `feature:*` for viewers and tools.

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

## M2 — network (done, pending a test on a real device)

Screens follow the design canvas (Network, Add server, Remote manager).

- [x] Remote backends as JVM modules implementing `VfsProvider`, so copy/move/delete/search/extract and the explorer
      work on them: SMB 2/3 (smbj, share list over SRVSVC), FTP and FTPS explicit/implicit with passive mode
      (Apache Commons Net), SFTP with password, keyboard-interactive and private-key login (sshj), WebDAV for
      Nextcloud/ownCloud/NAS (OkHttp: PROPFIND, GET, streamed PUT, MKCOL, DELETE, MOVE)
- [x] Server-side rename/move where the protocol has one; short `VfsException` messages; pooled connections per
      server, closed after a minute idle
- [x] Unknown SSH host keys and untrusted TLS certificates are shown to the user, pinned once accepted, and a changed
      one is refused
- [x] Saved servers (paths carry the location id, never credentials); passwords and keys encrypted with AES-256-GCM
      under an Android Keystore key; excluded from backups
- [x] Network tab: saved servers, add/edit/remove with "Test connection", LAN discovery of SMB hosts (mDNS +
      cancellable port-445 subnet scan); saved servers in the drawer; opening one browses it in the Explorer
- [x] Network files open, share and "open with" through a cancellable download to a read-only cache copy
- [x] FTP server on device: off by default, random per-session password and port, Wi-Fi/hotspot address only,
      user-chosen folder, read-only unless enabled, foreground service with notification, stops on network change
      and idle timeout
- [x] HTTP share link: the same safeguards with a 128-bit token in the URL, read-only, GET/HEAD only
- [x] Bluetooth send hands files to the system Bluetooth share target (receiving is handled by the system)

Tests: JVM tests against embedded Apache FtpServer (plain and FTPS with a self-signed certificate), Apache MINA
SSHD (password, key, host-key pinning), an in-memory WebDAV server on MockWebServer, the device FTP and HTTP
servers, and a real Samba instance when `smbd` is installed (skipped in CI).

Known gaps:
- Not yet run on a real device or against a real NAS/Windows share (only Samba 4.19 in a container); the
  Android side (Keystore, NSD, foreground service, Wi-Fi lock, Apache FtpServer under ART) is build- and
  lint-checked only.
- Network files are not streamed: viewers and other apps get a downloaded copy, and edits to it don't go back.
  No thumbnails for network files.
- FTPS servers that require TLS session reuse on data connections (vsftpd `require_ssl_reuse=YES`, FileZilla
  Server default) fail with Commons Net; turn that option off on the server or use SFTP.
- WebDAV: Basic authentication only (no Digest/NTLM); uploads are chunked, which a few servers reject;
  no append.
- SMB: no DFS referrals, no Kerberos; NetBIOS names are not resolved (mDNS names and IP addresses are).
- LAN discovery finds SMB only (no FTP/SFTP/WebDAV announcements); the subnet scan covers at most 1024 addresses.
- On-device FTP server: plain FTP only (no FTPS), and symlinks inside the shared folder can point outside it.
  The HTTP share is read-only and has no QR code yet.
- Bluetooth receive and OBEX FTP are left to the system.

## M3 — tools (done, pending a test on a real device)

Screens follow the design canvas (Tools, Analyzer, App manager, Auto backup); Hidden, Gestures and Encrypt follow
the patterns of the existing tool screens.

- [x] Storage analyser (`core:analyzer`) over any `VfsProvider`, so it also runs on network and root folders:
      largest files, biggest folders, duplicates (size, then SHA-256 of the first 16 KiB, then full SHA-256), junk
      (empty folders, `Android/data/*/cache`, `.thumbnails`, leftover APKs, temp files), files new this week.
      Runs as a cancellable task with progress; deletions go through the recycle bin where possible
- [x] App manager: user/system apps with version, size and (with usage access) last use; back up APKs, split APKs
      as `.apks`; reinstall `.apk` via the system installer and `.apks` via a PackageInstaller session; uninstall
      through the system dialog; share; open in store; app info. Package visibility: see SECURITY.md
- [x] Root explorer (`core:root` + libsu): `root:///` provider over `find`/`stat`/`cat`, remount read-write /
      read-only, chmod/chown in Properties. Off unless enabled in Settings and granted by `su`
- [x] Auto-backup (`core:backup` + WorkManager): chosen folders to any local or saved network folder, incremental,
      every 6/12 h, daily or weekly, Wi-Fi-only and charging-only constraints, history of the last 20 runs per job.
      Work data holds only the job id; credentials come from `LocationStore`
- [x] Hidden list (Tools › Hidden), drawn gestures that open folders or tools (`core:gesture`), single-file
      encryption (`core:crypto`, AES-256-GCM + PBKDF2, format in ENCRYPTION.md) as tasks

Tests: JVM tests for the analyser (totals, folders, junk rules, duplicates, cancellation), the root provider run over
`sh` on a temp folder (listing, symlinks, quoting, I/O, chmod/chown, mount lookup), the backup engine (incremental
runs, damaged targets, failures, cancellation, schedule times), encryption (chunk edges, tampering, truncation,
wrong password, a decrypt written from the spec) and gesture recognition.

Known gaps:
- Not run on a real device yet: package listing, PackageInstaller, usage access, libsu/Magisk, remount and
  WorkManager timing are build- and lint-checked only (no emulator: the build machine has no KVM).
- Root: no root-aware recycle bin (deletes are permanent), symlinks are followed when listing and can't be created,
  names containing a newline are skipped, remount fails on read-only dynamic partitions (erofs / `system_ext`),
  and Properties shows chmod/chown only for `root://` paths, not for local paths when root is on.
- Analyser: one scan at a time, kept in memory only; junk rules are fixed (no per-app cache clearing for other
  apps' internal caches, which Android does not allow); `Android/data` is unreadable on Android 11+ without root.
- App manager: no "updates available" check (the design's banner needs a store API); no batch uninstall without
  one system dialog per app; `.xapk`/`.apkm` bundles are not installed; sizes without usage access are APK only.
- Auto-backup: one-way copy (no mirror deletes, no versions), no "when a USB drive is plugged in" trigger, a
  changed SSH key or certificate fails the run (no prompt in the background), and runs can start later than the
  set time because Android batches background work.
- Encryption: single files only (encrypt a folder by compressing it first); PBKDF2 rather than Argon2.
- Gestures: single-stroke only, opened from the Browse menu (no system-wide edge gesture).
- Hidden list hides items in the explorer and pickers but not from search results or other apps.

## M4 — cloud, cast, transfer, media editing

- [ ] Cloud drives via official APIs: Google Drive, OneDrive, Dropbox, Box, plus generic WebDAV for others
- [ ] DLNA/UPnP renderer discovery + cast; Chromecast (optional, needs Play Services)
- [ ] Device-to-device Wi-Fi transfer (Nearby/Wi-Fi Direct or local HTTP with QR pairing)
- [ ] Basic video tools: trim, rotate, speed (Media3 Transformer)
- [ ] Download manager for URLs
