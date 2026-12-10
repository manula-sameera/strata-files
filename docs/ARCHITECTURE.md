# Architecture

## Modules

```
app ──> core:archive ──> core:vfs
  └──────────────────────> core:vfs
```

- **core:vfs** (Kotlin/JVM, no Android): the storage model and the operations on it. Unit-tested on the JVM.
- **core:archive** (Kotlin/JVM): archive formats on top of `core:vfs`.
- **app** (Android): UI, services and Android-only providers.

New backends that do not need Android APIs (SMB, FTP, SFTP, WebDAV) go in their own JVM modules under `net/`
so they can be tested without a device.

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

1. Implement `VfsProvider` with a new scheme (for example `smb`). Put credentials outside the path:
   the authority is `user@host:port` at most, never a password.
2. Map backend errors to `VfsException` with readable messages.
3. Register it in `AppContainer` (`app/src/main/java/dev/strata/files/StrataApplication.kt`) in the `Vfs(...)` list.
4. Copy, move, delete, search, archive extraction and the explorer UI work on it without further changes.
5. Add JVM tests against a local test server where possible (for example an embedded FTP or SSH server).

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
- `SettingsRepository`: DataStore preferences (sort, view mode, theme, accent, bookmarks, recents).
- `TaskManager` + `TaskService`: long operations run in an app-wide coroutine scope; a `dataSync`
  foreground service with a progress notification lives while any task runs. Conflicts are shown as a card
  in the Tasks sheet and the task waits for the answer.
- `PlaybackService`: Media3 `MediaSessionService` for background music.
- UI (`ui/`): `StrataRoot` holds the bottom navigation (Browse, Recent, Network, Tools) and full-screen
  overlays (search, recycle bin, settings, viewers). `ExplorerViewModel` owns tabs, selection, clipboard
  and archive actions.
- External entry points: `PickerActivity` (GET_CONTENT / PICK), `SaveToActivity` (SEND share target),
  `MainActivity` VIEW intents and folder shortcuts.
- `util/PathNames` gives readable names: volume labels instead of `/storage/emulated/0`, archive names
  instead of encoded authorities.

## UI design

Screens are designed first on a Claude design canvas (Material You). Colours per file type come from
`LocalTypeTints` in `ui/theme/Theme.kt`; accent palettes are in `AccentColors`.
