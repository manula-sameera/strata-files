# Architecture

## Modules

```
app ──> core:archive ──────────────> core:vfs
  ├──> core:analyzer, core:root, core:backup, core:crypto, core:rename, core:compare ──> core:vfs
  ├──> core:vault ──> core:crypto, core:vfs
  ├──> core:gesture, core:syntax, core:templates, core:office   (no dependency on core:vfs)
  ├──> net:smb / net:ftp / net:sftp / net:webdav / net:s3 ──> net:common ──> core:vfs
  ├──> net:cloud, net:download, net:transfer, net:update ──> core:vfs
  ├──> server:http ──> core:vfs   (the stream server reads any provider)
  ├──> net:upnp                  (no dependency on core:vfs)
  └──> server:ftp                (no dependency on core:vfs)
```

- **core:vfs** (Kotlin/JVM, no Android): the storage model and the operations on it. Unit-tested on the JVM.
- **core:archive** (Kotlin/JVM): archive formats on top of `core:vfs`.
- **net:common** (Kotlin/JVM): what every network backend shares: `RemoteLocation`, `LocationRegistry`,
  `TrustCheck`/`TrustPrompt`, `PinningTrustManager`, `ConnectionPool`, `NetErrors`, `LanScanner`.
- **net:smb, net:ftp, net:sftp, net:webdav, net:s3** (Kotlin/JVM): one `VfsProvider` each.
- **server:ftp, server:http** (Kotlin/JVM): the FTP server, the HTTP share and the media stream server that run on
  the phone.
- **core:analyzer, core:root, core:backup, core:crypto, core:gesture** (Kotlin/JVM): the M3 tools, see "Tools" below.
- **net:cloud, net:upnp, net:transfer, net:download** (Kotlin/JVM): the M4 engines, see "Cloud, cast, transfer" below.
- **net:update** (Kotlin/JVM): self-update from GitHub releases, see "App updates" below.
- **core:syntax, core:templates** (Kotlin/JVM): editor highlighting and blank office files, see "Viewers and
  editors (M5)" below.
- **core:rename, core:compare** (Kotlin/JVM): the M8 engines, see "Power tools and privacy (M8)" below.
- **core:vault** (Kotlin/JVM): encrypted vault folders, see "Vault, labels, sync, viewers and S3 (M9)" below.
- **app** (Android): UI, services and Android-only parts (Keystore, NSD, connectivity, foreground services).

Everything that does not need Android APIs lives in a JVM module so it can be tested without a device.

## Virtual file system (`core:vfs`)

- `VfsPath(scheme, authority, path)`: a location on any backend, printed as `scheme://authority/path`.
  `path` is absolute and normalised; `child()` rejects `..` and `/`.
  Local files use scheme `file` and an empty authority.
- `VfsEntry`: one listed item (path, directory flag, size, modified time, hidden flag).
- `VfsProvider`: one backend. Blocking calls; callers run them on `Dispatchers.IO`.
  `list`, `stat`, `createDirectory`, `createFile`, `delete`, `rename`, `openInput`, `openOutput`,
  and optional `renameTo` for an atomic same-backend move (return `false` when not possible).
  Errors are `VfsException` with a message fit to show to the user.
- `Vfs`: routes a path to the provider registered for its scheme.
- `FileOperations`: copy / move / delete across any two providers, with progress (`OperationProgress`),
  cancellation (coroutine cancellation is checked inside every loop) and conflict handling
  (`ConflictResolver` returns replace / keep both / skip, optionally for all).
  Moves use `renameTo` when the source and target share a provider, else copy then delete.
- `RecycleBin`: trash folder on the same volume (`<volume>/.strata/trash`), so trashing is a rename.
- `FileSearch`: depth-first walk returning a `Flow<VfsEntry>` filtered by `SearchQuery`.
- `FileTypes`, `Checksums`, `Sorting`: shared helpers.

### Adding a storage backend

1. Implement `VfsProvider` with a new scheme. For a network protocol, extend `RemoteFileSystem` (`net:common`)
   and put it in a JVM module under `net/`. Credentials never go in the path (see "Network locations" below).
2. Map backend errors to `VfsException` with readable messages (`NetErrors` covers connection failures).
3. Register it in `AppContainer` (`app/src/main/java/dev/strata/files/StrataApplication.kt`): network backends go
   in the `remotes` list, which is added to `Vfs(...)`. Add a `Protocol` entry for a new network scheme.
4. Copy, move, delete, search, archive extraction and the explorer UI work on it without further changes.
5. Add JVM tests against a local test server where possible (for example an embedded FTP or SSH server).

## Network locations (`net:*`)

- **Paths carry no credentials.** A network path is `VfsPath(scheme, locationId, path)`, printed as
  `sftp://k3j9x2c1a0b4/photos`. The authority is the saved location's random id, so bookmarks, recent folders,
  shortcuts, task titles and logs never contain a user name or password, and editing a location's host or login
  keeps existing bookmarks working. `/` is the location's root folder (its `path` setting: a share for SMB, the
  DAV endpoint for WebDAV, a start folder or the login folder for FTP/SFTP). `PathNames` shows the location's
  display name for that root.
- **`LocationRegistry`** is the one interface the app supplies: `location(id)`, `secret(id)` (decrypted on
  demand, cleared after login) and `rememberPin(id, kind, fingerprint)`. The app implements it in
  `network/LocationStore` (JSON file; secrets sealed by `SecretCipher`, AES-256-GCM with a non-exportable Android
  Keystore key and the location id as associated data; the file is excluded from backups).
- **Trust.** SFTP host keys (`SHA256:` OpenSSH fingerprints) and TLS certificates that the platform does not trust
  (`PinningTrustManager`, used by FTPS and WebDAV) go through `TrustCheck`: a pinned fingerprint must match, a
  changed one is refused without asking, an unknown one is shown to the user through `TrustPrompt`
  (`network/TrustPrompter` + `ui/network/TrustDialog`, which blocks the IO thread for up to two minutes).
  Certificates the system already trusts need no prompt; a hostname mismatch is allowed only for an accepted pin.
- **Connections.** `ConnectionPool` leases one connection per caller (an open stream holds its lease until closed)
  and closes idle ones after a minute; a failure that leaves the connection unusable discards it. WebDAV uses
  OkHttp's own pool. Saving or deleting a location drops its pooled connections.
- **Test connection** (`RemoteFileSystem.testConnection`) works on unsaved settings and returns the location with
  any identity the user accepted pinned, so the editor saves it.
- **LAN discovery** (`network/LanDiscovery`): mDNS `_smb._tcp` plus `LanScanner` on the Wi-Fi subnet (port 445,
  48 parallel probes, nearest addresses first), as a cancellable `Flow`.

## Servers on the device (`server:*`, `app/server`)

- `DeviceFtpServer` (Apache FtpServer) and `HttpShareServer` (own code, GET/HEAD only) take a bind address, a
  root folder and a per-session secret; both refuse the wildcard address.
- `TokenHttpServer` is the small HTTP/1.1 base shared by `HttpShareServer` and `StreamServer`: one address, a fixed
  worker pool, GET/HEAD only, one `bytes=` range per request.
- `StreamServer` serves single files from any `VfsProvider` with byte ranges, each under its own random 128-bit
  id (`/<id>/<name>`); nothing unpublished is reachable. `media/MediaStreams` runs one on the loopback address for
  the built-in players; `cast/CastManager` runs one on the Wi-Fi address while casting.
- `ServerManager` picks the address (`ShareNetwork`: a private IPv4 address on Wi-Fi or the hotspot interface,
  never a cellular interface), starts servers with a new password/token and port each time, polls activity every
  5 s for the idle timeout, and stops everything when the Wi-Fi network is lost, its address changes or the
  hotspot goes away. `ServerService` is the `connectedDevice` foreground service with the ongoing notification
  (address only, no secret) and a Wi-Fi lock; it lives exactly while a server runs.
- See [SECURITY.md](SECURITY.md) for the rules these implement.

## Tools (M3)

- **Storage analysis** (`core:analyzer`): `StorageAnalyzer.scan` walks any provider once, keeping folder sizes in a
  tree, the top N files in a heap, new files, same-size groups and junk; `findDuplicates` hashes only same-size files,
  first their first 16 KiB, then in full. `app/analysis/StorageAnalysis` runs both as one task and keeps the report
  for the process; `ui/analyzer` shows it and deletes through `tasks/Deletion.startDelete` (recycle bin for local
  files, shared with the explorer).
- **Root** (`core:root`): `RootFileSystem` (scheme `root`, empty authority) implements `VfsProvider` with shell
  commands on a `RootShell`, plus `info`/`chmod`/`chown`/`mounts`/`remount`. The app's `LibsuShell` uses libsu's
  mount-master shell and SuFile streams; `ProcessShell` (a process per call) backs the tests over plain `sh`.
  The provider asks `AppContainer` for a shell on each call and gets `null` unless Settings › Root access is on,
  so nothing runs `su` before the user opts in. Root and network files open through a cache copy
  (`PathNames.needsLocalCopy`).
- **Auto backup** (`core:backup`, `app/backup`): `BackupEngine.run(sources, target, state)` copies into
  `target/<source name>/`, skipping files whose size and time match the saved `FileState` and whose target copy has
  the right size. `BackupStore` keeps jobs, history and state as JSON/text in the app's files dir; `BackupScheduler`
  makes one unique periodic WorkManager request per enabled job (input: the job id only) and one-off "Run now"
  requests; `BackupWorker` runs the engine on the app's `Vfs` (so saved network locations work with their stored
  credentials) as a dataSync foreground job and records the result. A per-job mutex stops overlapping runs.
- **Encryption** (`core:crypto`): `FileCrypto.encrypt`/`decrypt` streams and `encryptFile`/`decryptFile` on any
  provider; format in [ENCRYPTION.md](ENCRYPTION.md). `tasks/CryptoTasks` runs them as tasks.
- **Gestures** (`core:gesture`): `GestureRecognizer` normalises strokes and scores them against templates;
  `app/gestures/GestureStore` keeps them with their action (folder URI or tool) in `files/gestures.json`.
- **App manager** (`app/apps/Apps`): PackageManager listing, StorageStats/UsageStats when usage access is granted,
  APK/`.apks` backups to `Strata/App backups`, PackageInstaller sessions for split installs
  (`InstallResultReceiver` shows the confirmation).
- **Hidden list**: `AppSettings.hiddenPaths` (VFS URIs) filtered out of the explorer and folder browser.

## Cloud, cast, transfer (M4)

- `net:cloud`: `CloudApi` per service (`GoogleDriveApi`, `OneDriveApi`, `DropboxApi`, `BoxApi`) over OkHttp with a
  `TokenSource` (bearer token, one refresh-and-retry on 401). Drive and Box resolve paths to ids through a cache
  (`IdCloudApi`). `CloudFileSystem` (scheme `cloud`, authority = account id) adapts them to `VfsProvider`; writes go
  to a temp file uploaded on close. App side: `cloud/CloudAccounts` (AppAuth sign-in, sealed `AuthState`, quota),
  `ui/cloud/CloudScreen`.
- `net:upnp`: `Upnp.discover` (SSDP M-SEARCH), `parseDescription`, AVTransport/RenderingControl SOAP calls.
  App side: `cast/CastManager` publishes the file on a `StreamServer` (so network files can be cast) and drives the
  renderer; `ui/cast/CastSheet`.
- `net:transfer`: `TransferSender` / `TransferReceiver` over a socket: X25519 handshake, HKDF keys and pairing code,
  `SecureChannel` (AES-GCM frames). App side: `transfer/TransferManager` (NSD `_stratafiles._tcp`, pairing prompts,
  tasks), `ui/transfer/TransferScreen`.
- `net:download`: `Downloader` (.part file, Range + If-Range resume). App side: `downloads/DownloadManager` (list kept
  in `downloads.json`, one task per download), `ui/downloads/DownloadsScreen`.
- Video tools: `media/VideoEdits` (Media3 Transformer on the main looper, progress polling) and
  `ui/viewer/VideoEditScreen`.

## App updates (`net:update`, `app/update`)

- The app updates itself from the GitHub releases of `BuildConfig.UPDATE_REPO` (Gradle property `strata.update.repo`,
  default `manula-sameera/strata-files`). The release workflow (`.github/workflows/release.yml`) runs only by hand: ticking
  "Publish a GitHub release" creates the tag (default `v<versionName>`) on the built commit and attaches the signed
  `strata-files-vX.Y.Z.apk` to that release; that is the whole publishing step. Unticked, it only builds the APK as
  a workflow artifact.
- `net:update`: `ReleaseUpdates.latest()` reads `GET /repos/{repo}/releases` without signing in and keeps the newest
  release that is not a draft or pre-release, has a version tag (`v1.2.3`) and an APK served from the repository's own
  release downloads (debug APKs ignored, `strata-files-*` preferred). `isNewer` compares dotted numbers.
  `download()` refuses HTTPS-to-HTTP redirects, caps the size at 256 MiB and checks the size and the SHA-256
  `digest` GitHub reports. A private repository answers 404, which reads as "no update": releases must be public.
- App side: `update/AppUpdater` (in `AppContainer` as `updater`) checks once per start unless Settings › Updates ›
  automatic check is off, downloads through `TaskManager` into `cacheDir/updates`, then requires the same package, a
  higher `versionCode` and the same signing key (or a rotation of it) before opening the system installer through
  the `.files` `FileProvider`. Every release must therefore raise `versionCode` and be signed with the release key.
  `ui/update/UpdateUi`: the Home banner and the Settings rows.

## Viewers and editors (M5)

- Streaming: `VfsProvider.openInput(path, offset)` starts a read at an offset (local seek, FTP `REST`, SFTP and SMB
  offset reads, HTTP `Range` for WebDAV and cloud with a skip fallback). Video and music on any non-local backend
  play through `MediaStreams` instead of a cache download; the image viewer still downloads first.
- `core:syntax`: `Languages.forFileName` picks a `Lexer` (`CodeLexer` from a `CodeSpec`, `MarkupLexer` for XML/HTML
  with embedded script and style, `JsonLexer`, `YamlLexer`, `IniLexer`, `MarkdownLexer`), each one pass over the
  text, producing ordered `Token`s. `ui/viewer/SyntaxHighlight` maps kinds to `LocalTypeTints` colours; the editor
  re-tokenizes on `Dispatchers.Default` 250 ms after typing stops (files over 300k characters stay plain).
- `core:templates`: `OfficeTemplate` writes blank docx/xlsx/pptx (only the required OOXML parts, with a minimal
  theme for PowerPoint) and odt/ods/odp (stored `mimetype` first). The explorer's New menu uses it.
- `core:office`: `OfficeReader.read(file)` turns docx/xlsx/pptx and odt/ods/odp into an `OfficeDocument` (sections
  of paragraphs with bold/italic/underline runs, headings, list items and tables; one section per sheet or slide).
  SAX over the zip parts with DTDs refused, each part capped at 64 MB uncompressed and the output capped (blocks,
  rows, columns, slides, repeated ODF cells), so crafted files can't exhaust memory. Legacy doc/xls/ppt and
  encrypted files throw `OfficeException`. `ui/viewer/OfficeViewer.kt` shows it: text documents as a page,
  workbooks one sheet per tab in the CSV table view, presentations a card per slide.
- Playlists: `core:vfs` `Playlists` parses M3U/M3U8/PLS (entries resolved next to the playlist on the same
  backend; web streams kept as URLs) and writes M3U8 with relative paths. The player queue is `media/AudioTrack`.
- Image editing: `media/ImageEdits` + `CropMath` (crop rectangle mapped back through EXIF and user turns and the
  mirror; only the cropped region is decoded) and `ui/viewer/ImageEditScreen`.
- `media/Ringtones` (media scan, then `RingtoneManager.setActualDefaultRingtoneUri`); `ui/components/QrCode`
  (zxing) on the server screens; `AppSettings.folderViews` for per-folder sort and layout.

## Archives (`core:archive`)

- `Archives.open(file, password)` returns an `ArchiveReader` for zip (zip4j), 7z (commons-compress),
  RAR 1.5-4 (junrar), tar and tar.gz/.bz2/.xz, or single-file gz/bz2/xz.
  Entry paths are sanitised (no `..`, drive letters or leading `/`) to block zip-slip.
- `ArchiveOperations.extract` streams entries into any provider; `compress` writes zip/7z/tar variants
  from any provider into a local file.
- `ArchiveFileSystem` (scheme `archive`, authority = URL-encoded local archive path) shows an archive
  as a read-only folder tree, so ordinary copy extracts selected items.

## App

- `StrataApplication` builds one `AppContainer` (manual dependency injection): `Vfs`, operations,
  settings, task manager, recycle bins.
- `SettingsRepository`: DataStore preferences (sort, view mode, theme, accent, bookmarks, recents, root switch,
  hidden list, per-folder views).
- `TaskManager` + `TaskService`: long operations run in an app-wide coroutine scope; a `dataSync`
  foreground service with a progress notification lives while any task runs. Conflicts are shown as a card
  in the Tasks sheet and the task waits for the answer.
- `PlaybackService`: Media3 `MediaSessionService` for background music.
- UI (`ui/`): `StrataRoot` holds the bottom navigation (Browse, Recent, Network, Tools) and full-screen
  overlays (search, recycle bin, settings, viewers, FTP server, share link). Network video and music stream
  through `MediaStreams`; other network files are opened by downloading them to the cache first
  (`ExplorerViewModel.fetchToCache`, a normal task). `ExplorerViewModel` owns tabs, selection, clipboard
  and archive actions.
- External entry points: `PickerActivity` (GET_CONTENT / PICK), `SaveToActivity` (SEND share target),
  `MainActivity` VIEW intents and folder shortcuts. `res/xml/shortcuts.xml` declares a Direct Share target;
  `Shortcuts.publishSaveTargets` pushes the recent save folders (`AppSettings.saveFolders`) as long-lived dynamic
  shortcuts with ids `save:<vfs uri>` (location ids only, never credentials), hidden from the launcher.
  `SaveToActivity` opens the shared streams before it finishes, since their read grants end with it.
- `MainActivity` handles orientation and screen-size changes itself (`configChanges`), so overlays held in
  `StrataRoot` state survive a rotation; the video player's rotate button sets `requestedOrientation` and
  restores it on close.
- Folder layouts: `ViewMode` is a `ViewStyle` (icon, list, detail) at a `ViewSize`; `EntryGridCell` and
  `EntryRow` (`ui/components/EntryLayouts.kt`) draw them for the explorer and `FolderBrowser`, and `ViewDialog`
  picks the layout and sort. Stored `LIST`/`GRID` values read as `LIST_MEDIUM`/`ICON_MEDIUM`.
- `util/PathNames` gives readable names: volume labels instead of `/storage/emulated/0`, archive names
  instead of encoded authorities, saved-location names instead of location ids.

## UI design

Screens are designed first on a Claude design canvas (Material You). Colours per file type come from
`LocalTypeTints` in `ui/theme/Theme.kt`; accent palettes are in `AccentColors`.

## Power tools and privacy (M8)

- `core:rename`: `BatchRename.preview(items, rules, siblings)` builds every new name (`NameBuilder`: template fields,
  find/replace, case, extension) and marks each `RenamePlan` OK, UNCHANGED, INVALID, DUPLICATE or EXISTS, repeating
  until no blocked item blocks another. `BatchRename.apply` renames the OK plans; targets still held by an item of the
  batch go through `.strata-rename-*` temporary names in two phases (cancellation is only checked before the second
  phase starts). The app's `startBatchRename` runs it as a task and sets an undo; `dateTaken` reads EXIF or MP4 dates.
- `core:compare`: `FolderCompare.compare(left, right, options)` walks both folders together (names matched case
  insensitively by default) into `Diff`s plus the real path of every folder walked on both sides; `copy` groups the
  chosen diffs by folder, copies them with `FileOperations` (replace), and gives copies their source's time through
  `VfsProvider.setLastModified` (local storage only).
- PDF: `ui/viewer/PdfViewer.kt`, `PdfRenderer` behind a mutex on a one-thread dispatcher, an LRU bitmap cache, and a
  `PdfHandle` that closes a document even when it finishes opening after the viewer closed. Pinch is read in the
  `Initial` pointer pass (two or more fingers, consumed so the list doesn't scroll) and anchored at the fingers.
- Default apps: "Always use" choices live in Strata's own settings (`openDefaults`) and launch the chosen activity
  by component, so the phone's system defaults are never changed. Without a choice Strata shows its own sheet; the
  few hand-offs to an implicit intent use the system chooser (no "Always" button) rather than the resolver.
- Tiles and widgets: `server/ServerTiles.kt` (`ServerTileService`, refreshed from `ServerManager.running`),
  `widgets/HomeWidgets.kt` (RemoteViews; colours in `colors_widget.xml`, system palette on Android 12+). The storage
  widget refreshes after each task, the folders widget when bookmarks change.
- App lock: `security/AppLock.kt` keeps the choices in SharedPreferences (read before the first frame) and locks from
  the app's visibility; `ui/lock/AppLockGate` wraps MainActivity, the picker and Save to. Locked content leaves the
  composition; `rememberSaveableStateHolder` keeps its saved state.
- Two panes: `ExplorerState.side` is a folder `Tab` with id `SIDE_ID` outside the tab list; `SidePane` draws it next
  to the pager when the window is 840 dp or wider.

## Vault, labels, sync, viewers and S3 (M9)

- `core:vault`: `VaultFormat` (key file, names, chunked contents; ENCRYPTION.md) and `VaultFileSystem`
  (`vault://<id>/…`), which maps each path to its stored path under the vault's folder on any backend in its own
  `Vfs` (built from every provider but itself). The app's `VaultManager` keeps the list (names and folders only),
  mounts keys on unlock and locks on app lock or after five minutes in the background, deleting decrypted cache
  copies. `PathNames.needsLocalCopy` treats vault paths like network paths, so viewers get a cache copy and media
  stream through `StreamServer`.
- Labels: `data/Labels.kt` (`LabelStore`, a TSV file of VFS URI → bit set; `LabelMaps` for moves and removals,
  unit-tested). `LocalLabels` carries the map to `EntryRow`/`EntryGridCell`; `LabelSheet`, `LabelsSection` and
  `LabelScreen` live in `ui/labels`.
- `core:backup`: `BackupEngine.run(…, mode)`; mirror collects target entries with no source counterpart while
  planning and deletes them only when nothing failed; two-way (`sync`) records both sides' size and time per file
  (target keys prefixed with `TARGET_PREFIX`) to tell which side changed.
- `core:syntax`: `Csv` (RFC 4180, delimiter sniffing) and `Markdown` (blocks and inline runs) feed
  `ui/viewer/DocumentViews.kt`, shown from the text editor.
- `net:s3`: `SigV4` (tested against AWS's published vectors) and `S3FileSystem` on OkHttp. Paths are encoded the
  AWS way and handed to OkHttp already encoded, so the signed URI is the one sent.
- APK details: `ui/apps/ApkInspector.kt` reads the archive with `PackageManager.getPackageArchiveInfo`.

