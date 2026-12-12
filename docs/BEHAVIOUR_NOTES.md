# Behaviour notes — reference app, round 2

Second look at the reference APK (SHA-256 `6cd4d5f2…b09053a`, see FEATURE_INVENTORY.md), for the features
the owner named as priorities. Written under [CLEAN_ROOM.md](CLEAN_ROOM.md): behaviour in plain words only.
No code, strings, icons, layouts or data from the reference app go into Strata Files.

Method (2026-12-12):
- Static: REA with the JADX provider (evidence `ev_1f758f63…`, `ev_25a505b1…`), plus JADX run locally on selected
  packages. Read to answer behaviour questions, then discarded; nothing extracted is kept in the repository.
- Runtime: the reference app installed by the owner on an Android 16 (API 36.1) emulator, driven over adb with
  screenshots. Gesture navigation was on.

Labels: **S** = seen in decompiled code, **R** = seen running, **D** = our design decision.

## 1. Archives

| Behaviour | Label |
|---|---|
| zip, 7z, rar (including RAR5), tar and compressed tars are read through a native 7-Zip library over JNI (one ~5 MB `.so` per ABI) | S |
| Read formats: 7z, zip, rar, xz, bz2, gz, zstd, lz4, tar, tar.xz/bz2/gz/zst/lz4; split sets `.7z.001`, `.zip.001`, `.part1.rar` | S |
| Create formats: 7z, zip, xz, bz2, gz, zst, lz4, tar and the compressed tars (not rar) | S |

**D:** replace junrar with our own JNI wrapper over the upstream 7-Zip source (LGPL + unRAR restriction, shipped as
a separate shared library) so RAR5 and encrypted RAR open. Keep the Kotlin readers for zip/tar where they already
work. Temporary copies of opened entries go into one per-session cache folder that is deleted when the viewer
closes, and swept on app start.

## 2. Storage analyser — "All Files"

| Behaviour | Label |
|---|---|
| The analyser opens as its own tab. Summary page: ring of used space, legend by type (pictures, audio, video, documents, apps, others), then cards: All Files, Recently created, Junk, Duplicates, and more | R |
| All Files is a drill-down list over the scan result held in memory; it does not rescan when you open a folder. Back and the breadcrumb pop levels; scroll position is kept per level | S/R |
| Each row: folder or file icon, name, size, share of the volume as a percentage (two decimals) drawn as a faint bar behind the row, and "files / folders" counts | S/R |
| Rows are sorted by size, largest first | R |
| Long-press starts selection with checkboxes; toolbar Select all / Select range; bottom actions Move to and Delete | R |
| Footer strip: total, used and available space of the volume | S/R |
| Folder icons in the list carry the same system/app badges as the explorer | S/R |

**D:** add an "All files" view to our analyser on the same idea: a size tree built during the scan (folder nodes
only; files of the open folder loaded on demand to keep memory low), drill-down, sorted by size, share bars,
multi-select delete through the recycle bin.

## 3. Folder icons

| Behaviour | Label |
|---|---|
| A fixed list of well-known folders gets a badge drawn inside the folder glyph: DCIM (camera), Download (arrow), Movies (play), Music and Ringtones (note), Pictures (image), Android (gear), plus the app's own folders | S/R |
| Other folders are linked to apps through a bundled folder-to-package database (crowd-sourced, refreshed from the vendor's server), a user-editable override table, and the rule `Android/data/<package>` | S |
| A linked folder shows the installed app's icon over the folder; folders of uninstalled apps are reported as "remnant" folders | S |

**D:** we do not use the reference database. Our sources: `Android/data|media|obb/<package>`; a top-level folder
whose name matches an installed app's label or package segment (e.g. a folder named like the app); a short list we
write ourselves for common apps; and a user override ("Link to app…"). Icons come from `PackageManager` at run
time, cached in a small LRU. Our own badge glyphs, drawn from Material Symbols.

## 4. Swipe between tabs

| Behaviour | Label |
|---|---|
| A horizontal swipe on the file list moves to the next or previous tab (window); the tab strip scrolls to follow | R |

**D:** a `HorizontalPager` over the open tabs, with vertical list scroll left alone.

## 5. Clipboard panel

| Behaviour | Label |
|---|---|
| The right-hand drawer is the clipboard. After Copy/Cut, a small handle appears at the right edge, mid-screen, and the bottom bar shows Paste / New / Cancel | S/R |
| The drawer lists each clip (thumbnail, name) with Clear and Paste; its footer has Clear all and Paste all. Several clips can wait at once | R |
| With Android gesture navigation, a drag from the right edge is taken by the system Back gesture and does not open the drawer; the handle is what works | R |

**D:** right-side clipboard sheet with a visible handle while clips exist. Open it by tapping or dragging the
handle; exclude the handle's area from system gestures (`systemGestureExclusion`, under the 200 dp limit) so a
drag from the edge there opens the sheet instead of Back.

## 6. Memory

Reference app on the emulator, explorer open after browsing and one analyser run: total PSS ≈ 205 MB,
RSS ≈ 378 MB, Java heap ≈ 21 MB, native heap ≈ 85 MB (`dumpsys meminfo`). Much of the native heap comes from
the ad, analytics and player SDKs it bundles. Strata Files should come in well under this; we will measure it the
same way.
