# UI redesign v2: Home as a tab

Date: 2026-12-12. Mockups: design canvas, page "v2 · Home as a tab"
(https://claude.ai/artifact/PDkgRzN2oC8iwrSesRGLfR): Home tab, Browse, Clipboard sheet, Analyser All files.
Behaviour reference: [BEHAVIOUR_NOTES.md](../../BEHAVIOUR_NOTES.md).

## Why

The owner dislikes the bottom navigation bar and wants a modern look. They also want three things the reference
app has and they use daily: swiping between tabs, a clipboard that slides in from the right, and folder icons that
show what a folder is (system folder or an app's folder). The storage analyser needs an "All files" view that
shows each folder's size and lets them delete.

## Goals

- No bottom bar. Every screen gets the full height for content.
- One navigation model: everything is a tab, and a horizontal swipe moves between tabs.
- Right-side clipboard sheet with several clips waiting at once.
- Folder badges for system folders and app-linked folders, with the real app icon.
- Analyser "All files": drill-down by size, share bars, multi-select delete.

## Non-goals

- New features beyond the list above (archives/RAR5 and RAM work are separate plans).
- A tablet layout change (the dual-pane tablet design stays as on page v1).

## Anti-goals

- Swipe that fights vertical scrolling or the system Back gesture.
- Badges that cost noticeable memory or slow folder listing.
- Anything that looks like the reference app (its layout, icons or colours).

## Approaches considered

- **A. Home as a tab (chosen by the owner).** Top bar (menu, search pill, more) above a tab strip. Home, folders,
  Network, Tools and the Analyser are tabs; swiping moves through all of them. Everything is one tap from Home.
- B. Drawer only. Main screen is files; everything else in the side drawer. Cleaner, but tools sit two taps deep.
- Rejected: top section tabs (Files / Recent / …), because a second swipeable row conflicts with tab swipe.

## Design

**Top bar.** One rounded search-pill row: drawer button, "Search in <place>", context actions (grid/list on
folders, rescan on the analyser), more. Under it, the tab strip: chips, the current one filled with an icon and a
close button; a Home chip; "+" for a new tab. The strip scrolls to keep the current tab visible.

**Tabs.** A tab has a kind: Home, Folder (any VFS path, including network/cloud/archive), Analyser, Network or
Tools. One-off screens (settings, editors, viewers, dialogs, app manager, recycle bin…) stay full screen over the
tabs, as today's overlays do. Tabs persist across restarts as today. Nested horizontal scrollers (breadcrumb, tab
strip) keep their own drags; the pager takes the rest.

**Swipe.** A `HorizontalPager` over the tabs. Only the current page and its neighbours are composed
(`beyondViewportPageCount = 0`, light neighbours) so memory stays flat with many tabs. Swiping is off while a
selection is active or a text field has focus.

**Home tab.** Storage cards (ring, free of total) per volume; categories (Images, Video, Audio, Docs, Apps);
Recent strip (4 latest); Tools grid (Analyser, Network, Cloud, Recycle bin, Apps, Send, Downloads, All tools).

**Browse.** As today minus the bottom bar: breadcrumb, rounded list, FAB. FAB is "New" normally and
"Paste N here" while the clipboard holds items.

**Folder badges.** A small badge on the folder tile's corner: round with a glyph for system folders (DCIM,
Download, Pictures, Movies, Music, Ringtones, Documents, Android…), rounded-square app icon for app folders.
App links come from: `Android/data|media|obb/<package>`; a folder name matching an installed app's label or a
package segment; a short list we write ourselves; and a user override ("Link to app…" in the folder menu). Icons
load from `PackageManager` off the main thread into a small LRU cache (size-capped).

**Clipboard.** After Copy/Cut, a handle appears on the right edge at mid height with the clip count. Tap or drag
it to open a right sheet: each clip (icon, "name and N more", size, Copy/Cut tag, source) with Remove and
Paste/Move here; footer Clear all and Paste all here. The handle's rect is excluded from system gestures so a drag
from the edge there opens the sheet instead of Back. Clips live in memory for the session (paths only).

**Analyser All files.** Opened from the analyser summary. Breadcrumb; a bar showing this folder's share of used
space; rows sorted by size, largest first, each with a faint share bar behind it, size, "files · folders" counts
and percent; app badges as in Browse. Tap a folder to drill in (no rescan); long-press or the round checkbox to
select; floating dark toolbar "N selected · X to free" with Move and Delete (Delete goes through the recycle bin
where possible, through `TaskManager`). The scan keeps a tree of folder nodes only (name, size, counts, children);
a folder's files are listed from disk when it is opened.

**Look.** Unchanged Material You tokens (Roboto Flex, blue tonal palette, dynamic colour on Android 12+). Colours
come from `MaterialTheme`/`LocalTypeTints`; the mockups' hexes stand in for theme roles.

## Constraints

- minSdk 26; Compose only; no new heavy libraries.
- CLEAN_ROOM.md: no reference assets, folder database or layouts.
- Long operations through `TaskManager.start`; errors as short `VfsException` messages.

## Left to the builder

- Exact tab persistence format and migration from today's tab list.
- Animation details (strip scroll, sheet spring), within Material motion defaults.
- Which full screens beyond Network, Tools and the Analyser are worth turning into tabs.
- The self-written app-folder list (start small: messaging, camera, music, reader apps).
