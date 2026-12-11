# UI redesign v2 (Home as a tab) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Remove the bottom bar; make Home, folders, Network, Tools, Recent and the Analyser tabs you swipe between; add the right-side clipboard sheet, folder badges and the Analyser "All files" view.

**Architecture:** Pure logic (tab list rules, clip list rules, badge resolution, folder size tree) lives in plain Kotlin with JVM tests. Compose screens consume it: `ExplorerScreen` becomes the tab host (top bar, tab strip, `HorizontalPager`), `StrataRoot` supplies the content for non-folder tabs and keeps overlays for one-off screens.

**Tech Stack:** Kotlin, Jetpack Compose (Material 3, `foundation.pager`), JUnit 4, `kotlinx-coroutines-test`.

**Spec:** [docs/superpowers/specs/2026-12-12-ui-redesign-design.md](../specs/2026-12-12-ui-redesign-design.md); behaviour reference [docs/BEHAVIOUR_NOTES.md](../../BEHAVIOUR_NOTES.md); mockups on the design canvas page "v2 · Home as a tab".

## Global Constraints

- minSdk 26; JVM modules avoid Java 9+ APIs (`readNBytes`, `List.removeLast()`…).
- No hard-coded colours in screens: `MaterialTheme.colorScheme` and `LocalTypeTints` only.
- CLEAN_ROOM.md: no reference app code, icons, folder database, strings or layouts.
- Long operations through `TaskManager.start`; user-facing errors are short `VfsException` messages.
- No new libraries. Dependency versions only in `gradle/libs.versions.toml`.
- Commit after each task, Conventional Commits, ending with the `Co-Authored-By` line.

## Review Focus

1. Swiping while files are selected or a text field has focus: must not change tab (selection belongs to the active tab). Test in Task 2 (`swipeAllowed`).
2. A folder named like an app that is not installed (e.g. `WhatsApp` with no WhatsApp): no app badge. Test in Task 4.
3. Deleting a folder from All files: every ancestor's size and counts drop, so share bars stay right without a rescan. Test in Task 1 (`without`).
4. Paste while the active tab is Home, Network, Tools, Recent or the Analyser: no paste target, so no "Paste N here" button. Test in Task 3 (`pasteTarget`).
5. Twenty open tabs: memory stays flat because the pager composes only the current page and its neighbours. Checked with `dumpsys meminfo` in Task 9.

---

### Task 1: Folder size tree in the analyser

**Files:**
- Modify: `core/analyzer/src/main/kotlin/dev/strata/files/analyzer/StorageAnalyzer.kt` (Node → public tree, `ScanReport.tree`)
- Modify: `app/src/main/java/dev/strata/files/analysis/StorageAnalysis.kt` (`forget` also prunes the tree)
- Test: `core/analyzer/src/test/kotlin/dev/strata/files/analyzer/StorageAnalyzerTest.kt`

**Interfaces:**
- Produces:
  - `data class FolderNode(val path: VfsPath, val name: String, val bytes: Long, val files: Int, val folders: Int, val children: List<FolderNode>)` — `files`/`folders` are recursive counts; `children` sorted by `bytes` descending.
  - `fun FolderNode.find(path: VfsPath): FolderNode?`
  - `fun FolderNode.without(paths: Collection<VfsPath>, removedFileBytes: Map<VfsPath, Long> = emptyMap()): FolderNode` — drops listed folders and subtracts their bytes/counts from every ancestor; `removedFileBytes` subtracts deleted files (path → size) from their parent chain.
  - `ScanReport.tree: FolderNode` (root = scan root).

- [ ] **Step 1: Write the failing tests**

```kotlin
@Test fun treeHoldsRecursiveSizesSortedBySize() = runTest {
    file("DCIM/Camera/a.jpg", 5000); file("DCIM/b.jpg", 1000); file("Music/s.mp3", 2000); dir("Empty")
    val t = analyzer.scan(root, ScanOptions(now = now)).tree
    assertEquals(8000L, t.bytes); assertEquals(3, t.files); assertEquals(4, t.folders)
    assertEquals(listOf("DCIM", "Music", "Empty"), t.children.map { it.name })
    val dcim = t.children[0]
    assertEquals(6000L, dcim.bytes); assertEquals(2, dcim.files); assertEquals(1, dcim.folders)
    assertEquals("Camera", t.find(dcim.children[0].path)!!.name)
}

@Test fun withoutSubtractsFromAncestors() = runTest {
    file("DCIM/Camera/a.jpg", 5000); file("DCIM/Camera/Old/x.jpg", 700); file("DCIM/b.jpg", 1000)
    val t = analyzer.scan(root, ScanOptions(now = now)).tree
    val old = t.children[0].children[0].children[0]
    val b = VfsPath.local(File(tmp.root, "DCIM/b.jpg").absolutePath)
    val pruned = t.without(listOf(old.path), mapOf(b to 1000L))
    assertEquals(5000L, pruned.bytes); assertEquals(1, pruned.files); assertEquals(2, pruned.folders)
    assertEquals(5000L, pruned.children[0].bytes)
    assertTrue(pruned.children[0].children[0].children.isEmpty())
}
```

- [ ] **Step 2: Run, expect FAIL** (`tree` unresolved)

Run: `./gradlew :core:analyzer:test --tests "*StorageAnalyzerTest*"`

- [ ] **Step 3: Implement.** Convert the private `Node` into `FolderNode` after the walk (count folders recursively, sort children by bytes). Skipped dirs (`skipDirNames`) stay out of the tree. `without` rebuilds only the changed branch.

- [ ] **Step 4: In `StorageAnalysis.forget(paths)`, also set `report.tree = tree.without(folders, files)`** where folders/files are split by whether the path is a node in the tree; the file sizes come from the caller (change signature to `forget(entries: Collection<VfsEntry>)` and update its two callers in `AnalyzerScreen.kt`).

- [ ] **Step 5: Run, expect PASS** (same command plus `./gradlew :app:compileDebugKotlin`)

- [ ] **Step 6: Commit** `feat(analyzer): keep a folder size tree from the scan`

---

### Task 2: Tab kinds and tab list rules

**Files:**
- Create: `app/src/main/java/dev/strata/files/ui/main/Tabs.kt`
- Modify: `app/src/main/java/dev/strata/files/ui/explorer/ExplorerViewModel.kt` (`Tab` moves to `Tabs.kt`, gains `kind`)
- Test: `app/src/test/java/dev/strata/files/ui/main/TabsTest.kt`

**Interfaces:**
- Produces (in `Tabs.kt`):
  - `enum class TabKind { HOME, FOLDER, RECENT, NETWORK, TOOLS, ANALYZER }`
  - `data class Tab(val id: Long, val kind: TabKind, val dir: VfsPath, val entries: List<VfsEntry> = emptyList(), val loading: Boolean = kind == TabKind.FOLDER, val error: String? = null)` — for ANALYZER `dir` is the scanned root; for other non-folder kinds `dir` is the primary storage root.
  - `fun List<Tab>.focusOrAdd(kind: TabKind, newId: Long, dir: VfsPath): Pair<List<Tab>, Long>` — HOME/RECENT/NETWORK/TOOLS are single-instance (existing one focused); ANALYZER is single-instance but its `dir` is replaced; FOLDER always appends a new tab. Returns the new list and the id to make active.
  - `fun List<Tab>.closing(id: Long, activeId: Long): Pair<List<Tab>, Long>?` — null when it is the last tab; new active = left neighbour, else the new first.
  - `fun swipeAllowed(selectionEmpty: Boolean, textFieldFocused: Boolean): Boolean`
  - `fun initialTabs(home: VfsPath): List<Tab>` = `[Tab(0, HOME, home), Tab(1, FOLDER, home)]`, active id 0.
- `ExplorerViewModel` gains `fun openTab(kind: TabKind, dir: VfsPath = home)`; `open(dir)` on a non-folder active tab opens a new FOLDER tab instead; `load()` skips non-folder tabs; `ExplorerState.visibleOf(tab: Tab): List<VfsEntry>` (today's `visible` becomes `visibleOf(tab)`).

- [ ] **Step 1: Write the failing tests** (`focusOrAdd` single-instance and folder-append cases; `closing` on last tab → null, middle → left neighbour, first → new first; `swipeAllowed(false, false) == false`, `(true, true) == false`, `(true, false) == true`; `initialTabs` shape).

- [ ] **Step 2: Run, expect FAIL** — `./gradlew :app:testDebugUnitTest --tests "dev.strata.files.ui.main.TabsTest"`

- [ ] **Step 3: Implement `Tabs.kt`; switch `ExplorerViewModel` to it** (start with `initialTabs`, `nextTabId = 2`).

- [ ] **Step 4: Run, expect PASS**; `./gradlew :app:compileDebugKotlin` passes.

- [ ] **Step 5: Commit** `refactor(explorer): typed tabs with single-instance rules`

---

### Task 3: Clipboard holds several clips

**Files:**
- Create: `app/src/main/java/dev/strata/files/ui/clipboard/Clips.kt`
- Modify: `app/src/main/java/dev/strata/files/ui/explorer/ExplorerViewModel.kt` (replace `Clipboard`)
- Test: `app/src/test/java/dev/strata/files/ui/clipboard/ClipsTest.kt`

**Interfaces:**
- Produces:
  - `data class Clip(val id: Long, val items: List<VfsPath>, val cut: Boolean, val from: VfsPath)`
  - `fun List<Clip>.adding(clip: Clip): List<Clip>` — newest first; a clip with the same item set and `cut` replaces the older one.
  - `fun List<Clip>.afterPaste(ids: Set<Long>): List<Clip>` — pasted clips are removed (copy and cut alike, as the spec's sheet text says).
  - `fun pasteTarget(active: Tab): VfsPath?` — `active.dir` for FOLDER tabs whose scheme is writable (not `ArchiveFileSystem.SCHEME`), else null.
  - `val List<Clip>.itemCount: Int`
- `ExplorerState.clips: List<Clip>` replaces `clipboard`. VM: `copySelection(cut)` adds a clip; `paste(clipId: Long)`, `pasteAll()`, `removeClip(id: Long)`, `clearClips()`. Paste runs the existing copy/move task per clip.

- [ ] **Step 1: Write the failing tests** (`adding` order and de-dup; `afterPaste` removes only given ids; `pasteTarget` returns null for HOME, NETWORK, TOOLS, RECENT, ANALYZER and archive folders, the dir for a local FOLDER tab; `itemCount` sums items).

- [ ] **Step 2: Run, expect FAIL** — `./gradlew :app:testDebugUnitTest --tests "dev.strata.files.ui.clipboard.ClipsTest"`

- [ ] **Step 3: Implement; update `ExplorerScreen` callers of `state.clipboard`** (FAB shows `"Paste ${clips.itemCount} here"` only when `pasteTarget(state.tab) != null && clips.isNotEmpty()`).

- [ ] **Step 4: Run, expect PASS**; compile passes.

- [ ] **Step 5: Commit** `feat(clipboard): keep several clips until pasted`

---

### Task 4: Folder badge resolution

**Files:**
- Create: `app/src/main/java/dev/strata/files/badges/FolderBadges.kt` (pure)
- Create: `app/src/main/java/dev/strata/files/badges/InstalledApps.kt` (Android: index + icon cache)
- Modify: `app/src/main/java/dev/strata/files/data/Settings.kt` (`folderApps: Map<String, String>`, stored like `folderViews`)
- Test: `app/src/test/java/dev/strata/files/badges/FolderBadgesTest.kt`

**Interfaces:**
- Produces:
  - `enum class SystemFolder { DCIM, DOWNLOAD, PICTURES, MOVIES, MUSIC, RINGTONES, ALARMS, NOTIFICATIONS, PODCASTS, AUDIOBOOKS, RECORDINGS, DOCUMENTS, ANDROID }`
  - `sealed interface FolderBadge { data class System(val folder: SystemFolder) : FolderBadge; data class App(val packageName: String) : FolderBadge }`
  - `class AppIndex(labels: Map<String, String> /* package → label */)` with `fun has(pkg: String): Boolean`, `fun byName(folderName: String): String?` (case-insensitive, ignores spaces, `-`, `_`; matches a label, or a package segment that is not one of `com org net android app apps mobile`).
  - `fun resolveBadge(path: String, storageRoot: String, apps: AppIndex, overrides: Map<String, String>): FolderBadge?`
    Order: override (if the package is installed) → `<root>/Android/{data,media,obb}/<pkg>` with `pkg` installed → system folder name directly under `<root>` (case-insensitive) → direct child of `<root>` matched by `apps.byName` → `KNOWN_APP_FOLDERS[name]` if installed → null.
  - `val KNOWN_APP_FOLDERS: Map<String, String>` — our own short list (lower-case folder name → package): `whatsapp→com.whatsapp`, `telegram→org.telegram.messenger`, `viber→com.viber.voip`, `snapchat→com.snapchat.android`, `kindle→com.amazon.kindle`, `instagram→com.instagram.android`, `signal→org.thoughtcrime.securesms`, `shareit→com.lenovo.anyshare.gps`.
  - `object InstalledApps { fun index(context: Context): AppIndex; suspend fun icon(context: Context, pkg: String): ImageBitmap? }` — index built on IO once and refreshed on `Lifecycle.Event.ON_RESUME`; icons in an `LruCache<String, ImageBitmap>` of 48 entries, rendered at 40 dp.

- [ ] **Step 1: Write the failing tests** — `DCIM` under root → System(DCIM); `Dcim` deeper than root → null; `Android/data/org.telegram.messenger` installed → App; same not installed → null; root child `Telegram` with label "Telegram" installed → App; root child `WhatsApp` with WhatsApp not installed → null (Review Focus 2); `KNOWN_APP_FOLDERS` hit when installed; override beats system name; override to an uninstalled package is ignored.

- [ ] **Step 2: Run, expect FAIL** — `./gradlew :app:testDebugUnitTest --tests "dev.strata.files.badges.FolderBadgesTest"`

- [ ] **Step 3: Implement `FolderBadges.kt`, then `InstalledApps.kt`, then the setting.** Package visibility: reuse the app manager's existing query (see SECURITY.md); no new permission.

- [ ] **Step 4: Run, expect PASS**; compile passes.

- [ ] **Step 5: Commit** `feat(badges): resolve system and app folder badges`

---

### Task 5: Badges on folder tiles, "Link to app…"

**Files:**
- Modify: `app/src/main/java/dev/strata/files/ui/components/FileTile.kt` (`badge: FolderBadge? = null` parameter)
- Create: `app/src/main/java/dev/strata/files/ui/badges/LinkAppDialog.kt`
- Modify: `app/src/main/java/dev/strata/files/ui/explorer/ExplorerScreen.kt` (`ListRow`, `GridCell` pass badges; folder overflow "Link to app…")
- Modify: `app/src/main/java/dev/strata/files/ui/explorer/SelectionToolbar.kt` (menu item for a single selected folder)

**Interfaces:**
- Consumes: Task 4 `resolveBadge`, `InstalledApps`, `AppSettings.folderApps`.
- Produces: `@Composable fun rememberFolderBadge(entry: VfsEntry): FolderBadge?` (local folders only, else null) in `FileTile.kt`; `ExplorerViewModel.linkFolderToApp(folder: VfsPath, pkg: String?)` (null clears).

- [ ] **Step 1: Draw the badge** — 22 dp (14 dp in list, 26 dp in grid) at the tile's bottom-end, offset 4 dp outward, 2 dp ring in `surfaceContainerLowest`. System: `CircleShape`, `primary` fill, glyph in `onPrimary` (DCIM `PhotoCamera`, DOWNLOAD `Download`, PICTURES `Image`, MOVIES `Movie`, MUSIC/RINGTONES/ALARMS/NOTIFICATIONS `MusicNote`, PODCASTS `Podcasts`, AUDIOBOOKS `MenuBook`, RECORDINGS `Mic`, DOCUMENTS `Description`, ANDROID `Android`). App: the icon bitmap clipped to `RoundedCornerShape(30%)`; nothing drawn until the icon loads.
- [ ] **Step 2: "Link to app…" dialog** — searchable list of installed apps (label + icon), "No app" clears. Saves through `linkFolderToApp`.
- [ ] **Step 3: Verify** — `./gradlew :app:assembleDebug`, install on the emulator, open Internal storage: DCIM/Download/Movies/Music/Pictures show system badges; `Android/data` children of installed apps show app icons; link `Papers` to an app and see its icon.
- [ ] **Step 4: Commit** `feat(explorer): system and app badges on folders`

---

### Task 6: Tab host: top bar, tab strip, pager; no bottom bar

**Files:**
- Create: `app/src/main/java/dev/strata/files/ui/main/TabStrip.kt` (moves `TabChips` out of `ExplorerScreen.kt`)
- Modify: `app/src/main/java/dev/strata/files/ui/explorer/ExplorerScreen.kt`
- Modify: `app/src/main/java/dev/strata/files/ui/StrataRoot.kt` (delete `Section`, `NavigationBar`; Analyzer overlay becomes a tab)
- Modify: `app/src/main/res/values/strings.xml` (drop `nav_*` if unused; add `tab_home`, `tab_recent`, `tab_network`, `tab_tools`, `tab_analyzer`, `search_all_storage`)

**Interfaces:**
- Consumes: Task 2 `TabKind`, `focusOrAdd`, `swipeAllowed`, `openTab`, `visibleOf`; Task 3 `pasteTarget`.
- Produces:
  - `ExplorerScreen(..., pageContent: @Composable (Tab, Modifier) -> Unit)` — called for every non-FOLDER tab.
  - `@Composable fun TabStrip(tabs: List<Tab>, activeId: Long, onSwitch: (Long) -> Unit, onClose: (Long) -> Unit, onNew: () -> Unit)` — HOME shows as an icon-only chip; the active chip is filled with icon + close; strip auto-scrolls to the active chip.

- [ ] **Step 1: Header** — keep `SearchPill` (placeholder `Search in <name>` for folders, `search_all_storage` otherwise; grid/list toggle only on FOLDER tabs), then `TabStrip`. Follow the canvas artboards `HomeV2` / `BrowseV2` spacing (12 dp outer padding, 52 dp pill, 36 dp chips, 8 dp gaps).
- [ ] **Step 2: Pager** — `HorizontalPager(state, beyondViewportPageCount = 0, userScrollEnabled = swipeAllowed(...), key = { tabs[it].id })`; FOLDER pages show `PathBar` + `EntryArea` for that tab (`visibleOf(tab)`); others call `pageContent`. Two-way sync: `settledPage` → `vm.switchTab`, active id change → `animateScrollToPage`. The header has no text field (search opens its own screen), so pass `textFieldFocused = false`.
- [ ] **Step 3: StrataRoot** — remove the bottom bar; `pageContent` renders `HomeScreen` (Task 7), `RecentScreen`, `NetworkScreen`, `ToolsScreen`, `AnalyzerScreen(root = tab.dir, ...)` with today's callbacks; `onAnalyze` → `vm.openTab(ANALYZER, path)`; drawer "Network" → `openTab(NETWORK)`; Tools' Analyser entry → `openTab(ANALYZER, primary)`. `AnalyzerScreen`'s `onBack` on SUMMARY closes its tab.
- [ ] **Step 4: Verify** — `./gradlew :app:assembleDebug :app:lintDebug`; on the emulator: no bottom bar, swipe moves through Home → Internal → …, the strip follows, swipe is off while files are selected, Back inside a folder still goes up.
- [ ] **Step 5: Commit** `feat(ui): tabs for every section, swipe between them, no bottom bar`

---

### Task 7: Home tab

**Files:**
- Create: `app/src/main/java/dev/strata/files/ui/home/HomeScreen.kt`
- Create: `app/src/main/java/dev/strata/files/recent/RecentFiles.kt` (MediaStore query extracted from `RecentScreen.kt`, which then uses it)
- Modify: `app/src/main/java/dev/strata/files/ui/search/SearchScreen.kt` (`initialCategories: Set<FileCategory> = emptySet()`)

**Interfaces:**
- Consumes: `StorageRoots.list`, `StatFs`, `RecentFiles.load`, Task 2 `openTab`.
- Produces: `@Composable fun HomeScreen(onOpenFolder: (VfsPath) -> Unit, onOpenFile: (VfsEntry) -> Unit, onSearchCategory: (FileCategory) -> Unit, onTool: (HomeTool) -> Unit, modifier: Modifier = Modifier)`; `enum class HomeTool { ANALYZER, NETWORK, CLOUD, TRASH, APPS, SEND, DOWNLOADS, ALL_TOOLS }`; `object RecentFiles { suspend fun load(context: Context, limit: Int): List<VfsEntry> }`.

- [ ] **Step 1: Build the screen** per artboard `HomeV2`: storage cards (ring = used/total from `StatFs`, "X free of Y"), five categories (Images, Video, Audio, Docs, Apps → `IMAGE, VIDEO, AUDIO, DOCUMENT, APK`; tint from `LocalTypeTints`), Recent (4 newest, thumbnails via `FileTile`, "See all" → `openTab(RECENT)`), Tools grid (8 entries of `HomeTool`). Scrolls vertically.
- [ ] **Step 2: Wire in `StrataRoot`** — category → `Overlay.Search(primary)` with `initialCategories`; ANALYZER/NETWORK → tabs; ALL_TOOLS → `openTab(TOOLS)`; CLOUD/TRASH/APPS/SEND/DOWNLOADS → existing overlays.
- [ ] **Step 3: Verify** on the emulator against the artboard; `./gradlew :app:lintDebug` clean.
- [ ] **Step 4: Commit** `feat(home): Home tab with storage, categories, recent and tools`

---

### Task 8: Clipboard handle and sheet

**Files:**
- Create: `app/src/main/java/dev/strata/files/ui/clipboard/ClipboardSheet.kt`
- Modify: `app/src/main/java/dev/strata/files/ui/explorer/ExplorerScreen.kt`

**Interfaces:**
- Consumes: Task 3 `Clip`, VM `paste`, `pasteAll`, `removeClip`, `clearClips`, `pasteTarget`.
- Produces: `@Composable fun ClipboardHandle(count: Int, onOpen: () -> Unit, modifier: Modifier)`, `@Composable fun ClipboardSheet(clips: List<Clip>, target: VfsPath?, onPaste: (Long) -> Unit, onRemove: (Long) -> Unit, onPasteAll: () -> Unit, onClearAll: () -> Unit, onDismiss: () -> Unit)`.

- [ ] **Step 1: Handle** — 30×76 dp, end edge, vertically centred, `RoundedCornerShape(topStart = 16.dp, bottomStart = 16.dp)`, `primary` fill, clipboard icon + count; shown while `clips` is non-empty on any tab. `Modifier.systemGestureExclusion()` on it. Tap opens; a leftward drag past 24 dp opens.
- [ ] **Step 2: Sheet** — right side panel, 324 dp max (85% of width on small phones), `RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp)`, scrim tap and Back close it. Per clip: type tile, "name and N more", count and size (sizes from entries already listed, else omitted), Copy/Cut tag, "From <folder>", Remove + "Paste here"/"Move here" (disabled when `target == null`). Footer Clear all / Paste all here. Copy text per artboard `ClipboardV2`.
- [ ] **Step 3: Verify** on the emulator with gesture navigation on: copy 2 files in one folder and cut 1 in another, handle shows 3; drag from the right edge over the handle opens the sheet (not Back); drag elsewhere on the right edge still goes Back; paste one clip, it leaves the list.
- [ ] **Step 4: Commit** `feat(clipboard): right-edge handle and clipboard sheet`

---

### Task 9: Analyser "All files" and final checks

**Files:**
- Create: `app/src/main/java/dev/strata/files/ui/analyzer/AllFilesView.kt`
- Modify: `app/src/main/java/dev/strata/files/ui/analyzer/AnalyzerScreen.kt` (`AnalyzerView.ALL_FILES`, summary card "All files")
- Modify: `docs/ROADMAP.md` (v2 UI entry under a new "M6 — redesign" heading with known gaps)

**Interfaces:**
- Consumes: Task 1 `ScanReport.tree`, `FolderNode.find`, `StorageAnalysis.forget(entries)`; Task 5 `rememberFolderBadge`; existing delete path (`tasks/Deletion.kt`) via `TaskManager`.
- Produces: `@Composable fun AllFilesView(tree: FolderNode, volumeUsed: Long, volumeFree: Long, onOpenFile: (VfsEntry) -> Unit, onDeleted: (List<VfsEntry>) -> Unit)`.

- [ ] **Step 1: View** per artboard `AllFilesV2`: breadcrumb from the scan root (tap to pop), back pops a level and keeps each level's scroll position; header bar (this folder vs used vs free); rows = child folders from the tree plus the open folder's files listed from disk on open (size-sorted together, largest first); each row: badge-aware tile, name, size, "N files · M folders" (files: "Video file" etc. from `FileTypes`), percent of the scan root with one decimal, share bar behind the row (`secondaryContainer` at 40% for normal, full for selected). Tap folder drills in; tap file opens; long-press or the round checkbox selects; floating toolbar "N selected · X to free" with Move and Delete.
- [ ] **Step 2: Delete** through the recycle bin task as the other analyser lists do; on success call `forget(entries)` so sizes update in place (Review Focus 3).
- [ ] **Step 3: Full checks**
  - `./gradlew :core:analyzer:test :app:testDebugUnitTest` → all pass
  - `./gradlew :app:assembleDebug :app:lintDebug` → builds, no new lint errors
  - Emulator: open 20 folder tabs, swipe through them, then `adb shell dumpsys meminfo dev.strata.files` — record TOTAL PSS in ROADMAP next to the reference app's ≈205 MB (Review Focus 5)
- [ ] **Step 4: Update the design canvas only if the build differs from the artboards** (note which, in ROADMAP known gaps).
- [ ] **Step 5: Commit** `feat(analyzer): All files view with size drill-down and delete`
