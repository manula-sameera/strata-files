# Strata Files roadmap

Clean-room Kotlin/Compose file manager covering the feature set of a full-size Android file explorer.
Every feature is free: no ads, accounts, telemetry or paywall.

## Architecture

- `core:vfs`: pure-Kotlin virtual file system. `VfsPath` (scheme://authority/path), `VfsProvider` per backend,
  `Transfers` for cross-backend copy. Unit-tested on the JVM.
- `app`: Compose UI, view models, Android-only providers (root, SAF, MediaStore).
- `core:archive` (M1); `net:common`, `net:smb`, `net:ftp`, `net:sftp`, `net:webdav`, `server:ftp`, `server:http` (M2);
  `core:analyzer`, `core:root`, `core:backup`, `core:crypto`, `core:gesture` (M3); `net:cloud`, `net:upnp`,
  `net:transfer`, `net:download` (M4); `core:syntax`, `core:templates` (M5).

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
- Hidden list hides items in the explorer, pickers and (since M7) search, but not from other apps.

## M4 — cloud, cast, transfer, media editing (done, pending a test on a real device)

Screens follow the design canvas (row "Cloud, cast and media" plus "Send files + pairing").

- [x] Cloud drives (`net:cloud`): Google Drive, OneDrive, Dropbox and Box as `cloud://<account id>/…` providers, so
      browsing, copy/move, search and extraction work on them. Sign-in with AppAuth (code + PKCE in the browser),
      tokens sealed with the Keystore key, one refresh-and-retry on 401, quota on the Cloud screen. OAuth client ids
      come from Gradle properties (docs/CLOUD.md); other servers keep using WebDAV from M2
- [x] DLNA/UPnP cast (`net:upnp`): SSDP discovery under a multicast lock, AVTransport play/pause/seek/stop with
      position; the file is served by a one-file HTTP server with a random token on the Wi-Fi address, stopped when
      casting ends
- [x] Phone-to-phone Wi-Fi transfer (`net:transfer`): NSD discovery, X25519 + HKDF keys, a 4-digit pairing code
      compared on both screens, AES-256-GCM frames; receiving only while the Receive tab is open
- [x] Video tools (Media3 Transformer): trim with preview, rotate, speed 0.5×–4×, remove sound; saves a copy
- [x] Download manager (`net:download`): resumable downloads (Range + If-Range) into any folder, pause/resume/retry,
      kept across restarts

Tests: JVM tests with MockWebServer for every cloud API (paging, id resolution, resumable/session uploads, token
refresh), SOAP and device descriptions (DTDs refused), resumable downloads, and loopback transfers including a
tampered byte stream.

Known gaps:
- Nothing in M4 has been run against real services or devices yet: Google/Microsoft/Dropbox/Box sign-in needs the
  build owner's OAuth apps (docs/CLOUD.md); casting is untested against real TVs; transfer needs two phones.
- Chromecast is not supported (it needs Google Play services and the Cast SDK); DLNA renderers only.
- Cloud: Box uploads over 50 MB are refused (no chunked upload yet); Google Docs files can't be downloaded;
  no shared drives / Team folders; files are downloaded copies, not streams.
- Cast: the TV must reach the phone over Wi-Fi (some guest networks isolate clients); no subtitles; the file server
  lives in the app process, so Android may stop it if the app is in the background for long.
- Transfer: one sender at a time; no resume of an interrupted transfer; receiving phones show only on the same
  Wi-Fi network (NSD), not over Wi-Fi Direct.
- Video tools: one clip at a time, no crop, captions, music or intro/outro (the reference app's video editor
  had these).

## M5 — streaming, editor and viewer polish (done, pending a test on a real device)

Closes gaps left by M1–M4 and the remaining viewer features of the inventory. The crop screen is on the design
canvas (row "Viewers and editors (M5)"); the other changes extend existing screens.

- [x] Streaming: every backend reads from an offset (`openInput(path, offset)`: local seek, FTP `REST`, SFTP/SMB
      offset reads, WebDAV and cloud `Range`), and a loopback `StreamServer` lets the video and music players play
      files on servers, cloud drives, root paths and inside archives without downloading them first, with seeking.
      Casting uses the same server on Wi-Fi, so network files can be cast too
- [x] Text editor syntax highlighting (`core:syntax`) for 28 languages and formats: Kotlin, Java, Groovy/Gradle,
      C/C++, C#, JavaScript, TypeScript, Go, Rust, Swift, Dart, Python, Ruby, PHP, shell, PowerShell, SQL, Lua, CSS,
      SCSS/Less, HTML (with script/style), XML, JSON, YAML, INI/TOML/properties, Markdown, Dockerfile, Makefile
- [x] New Word, Excel and PowerPoint files (and OpenDocument text/spreadsheet/presentation) from the New menu
      (`core:templates`; each checked by opening it in Word, Excel and PowerPoint)
- [x] Playlists: M3U/M3U8/PLS play from any backend (relative entries resolved next to the playlist, web streams
      played directly); selected songs can be saved as an M3U8; playlists no longer join a folder's play queue
- [x] Image crop, rotate and mirror with free or fixed aspect ratios; saves a copy, decoding only the crop
- [x] Set an audio file as ringtone, notification or alarm sound
- [x] QR codes for the share link and the FTP server address (never the FTP password)
- [x] Per-folder sort and list/grid layout ("Only for this folder")

Tests: JVM tests for offset reads on FTP, SFTP, WebDAV and cloud (Samba when installed), the stream server (ranges,
unknown sizes, withdrawn and unknown ids, read errors), every lexer, the office files' package structure, playlist
parsing and writing, and the crop geometry (`:app:testDebugUnitTest`).

Known gaps:
- Not run on a device yet: playback through the stream server, the crop screen, ringtone setting and the QR codes
  are build- and lint-checked only.
- Streaming covers video and music; images, documents and "open with" other apps still use a downloaded copy.
  FTP drops its pooled connection whenever a player stops reading mid-file (every seek).
- Highlighting is lexical only (no semantic colours, no folding or auto-indent); multi-line constructs inside
  Markdown (HTML blocks, setext headings) are not coloured. The editor still uses `TextFieldValue`.
- Crops over 16 MP are saved at half resolution or less; saved images dropped EXIF data until M9.
  GIF and BMP are decoded whole and saved as JPEG.
- Playlists don't follow `#EXTINF` attributes, nested playlists or XSPF; "Make a playlist" can't add to an
  existing one.
- Still open from earlier milestones: tablet two-pane layout (designed on the canvas, not built), the ringtone
  picker role for other apps, Chromecast, and the remaining items listed under M1–M4.

## M6 — redesign (done; two-phone features checked on the emulator only)

New navigation and look from the design canvas (Material You): every section is a tab with swipe between tabs and
no bottom bar, plus the screens below.

- [x] Tabs for every section (Home, folders, Recent, Network, Tools, Analyser), swipe between them
- [x] Home tab: storage cards, categories, recent files, tools grid
- [x] Folder badges: system folders and the app that owns a folder (Android/data and similar, with per-folder override)
- [x] Clipboard: right-edge handle and sheet; several clips, paste each or all
- [x] Analyser "All files": drill down through the scan's folder sizes, share bars behind rows, breadcrumb, folder vs
      used vs free bar, multi-select Move (puts a cut clip on the clipboard) and Delete (recycle bin task; sizes
      update without a rescan)
- [x] Memory check: 20 folder tabs (20 different folders) open and swiped through, `dumpsys meminfo` TOTAL PSS
      186 MB (Java heap 26 MB, native heap 31 MB) on the emulator, against about 205 MB for the reference app.
      Measured on a debug build (debuggable, no R8); not measured on a release build yet.
- [x] Built-in Open with window: tapping a file asks (Strata's viewer first, then installed apps), with "Always use
      this for <type> files" (Settings › Default apps resets). "Open as…" picks Text, Audio, Video, Image or Other first
- [x] Folders use the colour scheme (dynamic colour); hidden items are drawn faded; each tab remembers the scroll
      position of every folder it visited
- [x] Transfer: progress throttled (it froze the notification at the first few bytes: Android drops updates above
      ~5 a second), 30 s idle timeout once accepted on both sides (the sender closes the link when its writes stop
      moving), Cancel closes the connection at once, Wi-Fi lock while files move
- [x] FTP pairing: phones running Strata see each other's FTP server under Network › Strata phones nearby and connect
      after the server phone allows them on a matching 4-digit code (no address or password to type); the Allow
      dialog shows over any screen and as a notification in the background. Phones are told apart by a random
      per-install id in the NSD record, so two phones with the same name don't hide each other

Known gaps (the final review items, the Home refresh and the clipboard handle size were fixed in M7):
- The owner has run the redesign on phones. Still emulator-only: FTP pairing and phone-to-phone transfer, which need
  two phones; on the emulator they were checked against a peer on the build machine. A saved paired server stops working when the other phone's FTP session ends (new password);
  connect again from Strata phones nearby.
- All files: the open folder's files are listed from disk when it opens and are not re-read if they change outside the
  app; percentages are relative to the current scan root, so they rise after a delete.
- The design canvas has not been updated: the build differs from the "Analyser: All files" artboard in using the
  top bar's back arrow (to the summary) instead of a second one in the breadcrumb row. The Open with sheet, the
  Open as dialog, Network › Strata phones nearby and the pairing dialogs were built without canvas artboards.

## M7 — viewing and sharing polish (done, build- and lint-checked; not yet run on a phone)

Owner requests after running v0.2.0, plus gaps left by M6.

- [x] Video player: the top bar (back, edit, cast) fades out with the player controls while a video plays, and
      the status and navigation bars hide with it; a rotate button switches portrait/landscape until the player
      closes. `MainActivity` now handles rotation itself, so turning the phone no longer closes an open viewer
- [x] View dialog (search pill button, or More › View and sort): icons, list or details, each large, medium or
      small, plus Name / Type / Size / Modified ascending or descending, folders first and "Only for this folder".
      Details show item counts for local folders, the type and the full date and time. The Save to and picker
      screens use the same layouts and dialog
- [x] Save to: the last four folders files were saved to are Direct Share targets in the share sheet's top row
      ("Save to Download"; Download before the first save). Picking one opens the save screen in that folder; the
      screen starts in the last folder used and lists recent ones as chips. Shared files are opened before the
      screen closes, so a large copy no longer loses its read permission part-way
- [x] M6 gaps: a re-linked folder shows its new badge at once; the clipboard handle takes touches over 48 dp; Home
      reloads on resume, after tasks and on MediaStore changes; Duplicates and Review swipe between tabs with the
      suggested selection; a rescan during a delete keeps deleted rows hidden; moving or copying into a folder inside
      the analysed one rescans just that branch (`FolderNode.replacing`), so totals stay right; the pairing
      notification shows only while the app is in the background
- [x] M3 gap: the Hidden list now also hides items (and the contents of hidden folders) from search results

Tests: `FolderNode.replacing` / `deepestFolderOf` in `:core:analyzer:test`.

Known gaps:
- Not run on a phone yet. Direct Share ranking is up to the system: some launchers and Android versions show only
  a few targets per app, or none until the app has been used to share a few times.
- The rotate button locks the orientation until the video player closes; there is no "follow the video's aspect"
  automatic mode.
- Item counts in the details layouts are for local folders only (counting on a server would list every folder).
- After a move into the analysed folder, junk and duplicates are not updated for the rescanned branch (a full
  rescan does that).
- The View dialog and the Save to chips were built without design canvas artboards.

## M8 — power tools and privacy (first batch done, build- and lint-checked; not yet run on a phone)

First batch. New screens are on the design canvas (page "v2", row "M8: power tools and privacy").

- [x] Batch rename (`core:rename`): select several items, More › Rename…. Pattern with `{name}`, `{ext}`,
      `{parent}`, `{n}`/`{n:3}` counters (start, step), `{date}`/`{taken}` with an optional pattern (date taken from
      EXIF or video metadata for local files), find/replace (plain or regex with `$1` groups, match case), case
      changes, keep/lowercase/remove/change the extension. The preview flags items that would get the same name,
      names already in the folder (and chains of them), and names shared storage refuses; only ready items are
      renamed, as an undoable task. Swaps, cycles and case-only renames go through temporary names
- [x] PDF viewer: tapping a PDF offers Strata's PDF viewer first (Open with, "Always use", Open as › PDF).
      `PdfRenderer` on one IO thread, pages rendered at 1×/2×/3× as the zoom settles, an LRU page cache, pinch and
      double-tap zoom, a page strip, page counter and Go to page; share and open in another app. PDFs on servers,
      cloud drives and in archives open from a downloaded copy
- [x] Quick Settings tiles for the FTP server and the share link (unlock first; the address as subtitle, never the
      password); when a server can't start the tile opens its screen. Storage widget (each volume's used/total,
      tap opens it) and Folders widget (up to eight bookmarks); both follow Material You colours on Android 12+
- [x] App lock (Settings › Privacy › App lock): fingerprint, face or the screen lock through `BiometricPrompt`
      (confirm-credential screen on Android 8–9); lock again at once, after 30 s, 1 min or 5 min; hide content in
      recent apps; also lock pickers and Save to. Turning it on or off asks first. See SECURITY.md
- [x] Folder compare (`core:compare`): select one folder (then pick the other, saved servers offered) or two,
      More › Compare. Only left, only right, newer, different size, file vs folder, same; optional content check
      (SHA-256) for files of the same size and different times; checkboxes and Copy to left / right as one task
      that keeps the folder structure (as spelled on the target side) and the files' times on local storage;
      the folders are compared again when the copy ends
- [x] Two panes on wide screens (840 dp and up, tablets and unfolded phones): a second folder pane next to the
      active tab with up, swap and close, More › Two panes to bring it back, and Copy / Move to other pane in the
      selection menu

Tests: `:core:rename:test` (fields, counters, regex, case, extensions, bad rules, clash chains, swaps and cycles on
disk, undo, partial failures) and `:core:compare:test` (every kind of difference, case-insensitive matching,
content check, nested folders refused, copy both ways, target-side folder spelling).

Known gaps:
- Nothing in M8 has run on a phone or tablet yet: the PDF viewer, tiles, widgets, biometric prompt and the two-pane
  layout are build- and lint-checked only.
- Batch rename: no "undo" after the task list is cleared; dates taken only for local photos and videos; rules
  aren't remembered between uses.
- PDF: no text search or selection, no password-protected PDFs (`PdfRenderer` can't open them before Android 15),
  no annotations; very large pages are capped at 4096 px wide.
- Widgets: the storage widget refreshes every 30 min and after tasks, not on every change; no widget configuration.
- App lock: a privacy screen, not encryption; screens opened over the lock are rebuilt after unlocking (tabs and
  folders stay, open viewers close).
- Compare: copies over servers don't keep file times (no backend but local sets them), so those files show as newer
  on the next compare; no delete of extra files (mirror) yet; a case-only name difference on case-sensitive storage
  copies a second file.
- Two panes: no drag and drop between panes (the canvas shows it), the second pane can't select items itself, and
  the tablet artboard's navigation rail is not built (tabs stay at the top as on phones).

## M9 — vault, labels, sync, viewers and S3 (done, build- and lint-checked; not yet run on a phone)

New screens are on the design canvas (page "v2", row "M9: vault, labels, sync, viewers and S3").

- [x] Colour labels and favourites keyed by `VfsPath` (work on network paths too): More › Labels… opens a sheet
      with the star and seven renamable colours; rows and grid cells show a star and dots; Home lists Favourites
      and each colour in use. Labels follow renames, batch renames (swaps included) and moves made in Strata, and
      go with permanent deletes
- [x] Viewers: Markdown preview in the text editor (headings, emphasis, lists and task lists, quotes, code,
      tables, links that open in the browser); CSV/TSV files open as a table (delimiter sniffed, header row,
      row numbers, up to 50,000 rows) with Edit as text; tapping an .apk shows its details first (version, SDK
      levels, signer and certificate SHA-256, permissions marked as asking or normal, update / downgrade / other
      signer check) with Install and Share; saved image edits keep EXIF dates, camera, exposure and location
- [x] Auto-backup modes: copy (as before), mirror (extra files in the target removed after a clean run; never when
      a source folder is missing, empty or couldn't be read) and two-way (each side's changes since the last run go
      to the other, the later one wins when both changed; deletions don't travel)
- [x] Secure vault (`core:vault`, format in ENCRYPTION.md): Tools › Vaults creates `<name>.vault` in any folder on
      any backend, adds an existing one, unlocks, locks and changes its password; while open it is browsed as
      `vault://` with copy, move, search and streaming. Vaults lock with the app lock and after 5 minutes away
- [x] S3-compatible storage (`net:s3`): AWS, Cloudflare R2, Backblaze B2, Wasabi and MinIO presets in Add server;
      a bucket (or bucket/prefix) or every bucket as folders; SigV4 signing, ranged reads (streaming), uploads in
      one PUT or as multipart, rename by server-side copy

Tests: `:core:syntax:test` (CSV quoting, line endings, sniffing, limits; Markdown blocks and inline edge cases),
`:core:backup:test` (mirror deletes and its guards, two-way in both directions, conflicts, settling),
`:core:vault:test` (chunk edges, offset reads, names, rename and move, locking, passwords, tampering, truncation,
chunk swaps, copy in and out), `:net:s3:test` (AWS SigV4 vectors, buckets, paging, folders, ranges, single and
multipart uploads with checked payload hashes, rename, recursive delete, errors) and `LabelMapsTest`.

Known gaps:
- Not run on a phone, against real S3 providers or with a real vault on an SD card or server yet.
- Labels: moves and renames made outside Strata (or by another app) lose labels; trashed items keep theirs until
  the Labels list finds them missing; no label filter in search yet.
- Markdown: no images, footnotes or HTML; CSV is read-only as a table (edits go through the text view).
- APK details: single .apk files only (.apks/.xapk bundles go to the installer as before).
- Backups: two-way over a server that can't set file times copies each changed file back once; mirror deletes are
  permanent on the target (no versions).
- Vaults: names show the tree's shape and sizes (see ENCRYPTION.md); a vault can't be inside another; files opened
  in other apps are decrypted copies in the private cache until the vault locks; no thumbnails inside vaults.
- S3: no bucket creation or deletion, objects over 5 GB can't be renamed, no SSE-C or object versions, uploads
  spool through the cache (needs free space for the whole file).

Viewer and player fixes (after v0.3.0):

- [x] Video player: drag sideways across the picture to seek (preview while dragging, seek on release)
- [x] Video player: drag up or down for brightness (left half, this player only) and media volume (right half)
- [x] Pickers stop at the top of a storage volume and can't choose a folder they can't read; with root on, normal
      browsing offers "Open as root" for protected folders such as `Android/data`
- [x] Songs and videos inside archives stream with the archive's other songs or videos, so next / previous work
- [x] Recent: "Open file location" on each file opens its folder with the file selected and scrolled to
- [x] Search: a folder button on each result opens its location; long press selects results for copy, move, share,
      delete, rename, labels, send to device and properties
- [x] Back from a file opened in search returns to the results, with the query, selection and scroll position kept
- [x] Settings › About: version, developer, source code, licence and the licences of every bundled library
- [x] Video player: picture size button (fit, cropped, stretched, 100%) and two-finger zoom and pan
- [x] Archive viewer in Open with (Recent, Search, Home) and Open as…; .apk files open as archives, from APK details too
- [x] PDF: two-finger pinch zoom anchored at the fingers (the list used to take the gesture and scroll)
- [x] Default apps apply only inside Strata, said so in Settings and the Open with sheet
- [x] Document viewer (`core:office`): Word, Excel and PowerPoint (docx/xlsx/pptx) and OpenDocument files as text,
      tables, sheets and slides; offered in Open with and to other apps. Legacy doc/xls/ppt still go to other apps

Tests: `:core:office:test` (Word runs, headings, lists and tables; Excel shared, inline, number and boolean cells and
gaps; slide order and titles; ODF text, repeated cells and rows, slides; blank templates; legacy, encrypted and broken
files; DTDs; truncation).

Known gaps: the document viewer shows no images, charts, page layout, styles from ODF automatic styles or number
formats (dates show as serial numbers). None of these changes has been run on a phone yet: build- and lint-checked only.

Later:

- More backends: pCloud, NFS; WebDAV Digest; Box chunked upload; Drive shared drives
- Media library views: photos by date and album, music by artist and album, videos with resume position
- Viewers: EPUB, read-only SQLite browser
- Automation rules (move/delete/sort by age, type or name on a schedule), a USB-plugged-in backup trigger and
  watched folders (`FileObserver`)
- Content search with an optional index; folder sizes in list rows from a cached scan; a terminal (`su` only in
  root mode); a root-aware recycle bin
- Transfer: resume, several receivers, Wi-Fi Direct; FTPS for the on-device server; an upload page for the HTTP share
