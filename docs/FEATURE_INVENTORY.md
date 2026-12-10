# Feature inventory — reference APK

Source: `com.estrongs.android.pop` 4.4.3.9 (versionCode 10355), minSdk 19, targetSdk 30, compileSdk 34.
APK SHA-256: `6cd4d5f25043275c50d5c2fcb4694d2bf356f2baa0fa4c86e6da2599eb09053a`.

Method: static only. REA archive inventory (evidence `ev_e6d14258a2f4a0d5039f7e84cf5b51497dc9eed14d9b0d647fbbd8652fc3f706`),
binary manifest decoded with a local AXML parser, keyword counts over `resources.arsc`.
No DEX code was decompiled (JADX/Java not installed). The APK was not run.

This file is a **behavioural spec**. The rebuild is a clean-room implementation: no code, art,
strings, icons or brand from the reference APK are copied.

Labels: **O** = observed in manifest/inventory, **I** = inferred from names/keywords, **?** = unknown, needs runtime look.

## 1. Core file manager

| Feature | Evidence | Label |
|---|---|---|
| Main explorer, multi-tab windows | `view.FileExplorerActivity`, `navigation.MultiWindowActivity`, "Window" ×107 | O/I |
| Left navigation drawer, customisable | `leftnavigation.LeftNaviManagerActivity` | O |
| Default window / home settings | `app.DefaultWindowSetting` | O |
| File picker for other apps | `FileChooserActivity`, actions `PICK_FILE`, `PICK_DIRECTORY`, `GET_CONTENT` | O |
| "Save to" target for shares | `FileSaveToActivity`, `SaveToESActivity`, `SEND`, `SEND_MULTIPLE`, `SAVE_TO_FILE` | O |
| Ringtone / wallpaper chooser | `ESRingtoneChooserActivity`, `ESWallPaperChooserActivity`, `RINGTONE_PICKER`, `SET_WALLPAPER` | O |
| Content provider for sharing files | `app.FileContentProvider` | O |
| Hidden file list | `HideListActivity` | O |
| Open-with / file-type association editing | `DocumentExtModifyList`, `OpenRecommActivity` | O |
| Recycle bin | "Recycle" ×41 | I |
| Search | `SEARCH` action, "Search" ×72 | O/I |
| Bookmarks | "Bookmark" ×3 | I |
| Clipboard (copy/cut/paste queue) | "Clipboard" ×8 | I |
| Background task manager with notification | `ui.notification.ESTaskService` | O |
| Gestures | `GestureManageActivity` | O |
| Themes (colour, folder icons) | `ui.theme.ThemeActivity`, `ThemeColorActivity`, `ThemeFolderActivity`, `ModifyThemeActivity` | O |
| Tablet layout | `preference.TabletSettingsActivity` | O |
| Home-screen shortcuts | `CREATE_SHORTCUT`, `INSTALL_SHORTCUT` permission | O |
| USB OTG mount detection | `UsbMonitorActivity`, `USB_DEVICE_ATTACHED/DETACHED` | O |
| Root explorer | `ACCESS_SUPERUSER`, "Root Explorer" ×19 | O/I |
| Media-store / file indexing | `scanner.service.FileScannerService`, `FileMonitorService`, `ESMediaStoreContentJob` | O |

## 2. Archives

| Feature | Evidence | Label |
|---|---|---|
| Compress / extract | `compress.CompressionActivity` | O |
| Formats opened | MIME: zip, zipx, rar, 7z, tar, gzip, bzip2, cab | O |
| Encrypted zip | "Encrypt" ×13, "Password" ×31 | I |

## 3. Network and remote storage

| Feature | Evidence | Label |
|---|---|---|
| LAN / SMB browsing | `jcifs/` bundled (SMB1/2 client), "SMB" ×244, "LAN" ×501 | O |
| FTP / FTPS / SFTP client | URL schemes `ftp`, `sftp`; "SFTP" ×34, "FTPS" ×1 | O |
| WebDAV | "WebDAV" ×4 | I |
| FTP server on device ("Remote manager") | `ftp.ESFtpService`, `ESFtpShortcut`, `preference.FtpServerPreference` | O |
| Bluetooth OBEX FTP | `bt.OBEXFtpServerService`, `START_OBEX_FTP_SERVER` | O |
| Cloud drives (OAuth) | `CreateOAuthNetDisk`, `PcsThirdPartOAuth`, `drive.FullScreenDriveAuthActivity`; keywords Google Drive, OneDrive, Dropbox, Box, Yandex, MEGA, Baidu | O/I |
| Network manager / Wi-Fi hotspot | `network.EsNetworkActivity`, "Hotspot" ×32 | O/I |
| Wi-Fi file transfer between devices ("Sender") | `filetransfer.*` (send, receive, select, process), `transferstation.*` | O |
| Local file sharing over HTTP | `LocalFileSharingActivity`, `FileSharingNotificationActivity` | O |
| DLNA / cast to TV, Chromecast | `dlna.core.DlnaUpnpService`, `PopChromecastPlayer`, `RequestCastScreenToTVActivityDialog` | O |
| Download manager | `DownloaderActivity`, `BrowserDownloaderActivity` | O |

## 4. Viewers and editors

| Feature | Evidence | Label |
|---|---|---|
| Image viewer, crop, set wallpaper | `imageviewer.ViewImage21`, `CropImage`, `Wallpaper`; remote `PopRemoteImageBrowser` | O |
| Audio player + background service, playlists | `PopAudioPlayer`, `AudioPlayerService`, media button receiver, `audio/x-mpegurl` | O |
| Video player, streaming | `videoplayer.M3PlayerActivity`, `StreamingMediaPlayer`, `libffmpegJNI.so` | O |
| Text / code editor | `editor.PopNoteEditor`, `SimplePopNoteEditor`, ACE editor in `assets/ace/` | O |
| Office templates (new docx/xlsx/pptx) | `assets/templates/` | O |
| Video editor (trim, crop, rotate, speed, music, captions) | `com.esfile.screen.recorder.videos.edit.*` | O |

## 5. Tools

| Feature | Evidence | Label |
|---|---|---|
| Storage analyser (large/duplicate/junk/new files) | `analysis.AnalysisResultDetailActivity`, `daily.NewFileDailyActivity`, `SHOW_DISK_USAGE` | O |
| App manager (backup APK, uninstall, update check) | `SHOW_APP_MGR`, `AppCheckUpdateList`, `REQUEST_DELETE_PACKAGES`, `QUERY_ALL_PACKAGES` | O |
| Auto backup of folders | `ui.autobackup.activity.*` | O |
| Cache cleaner / "accelerate" | `PerformanceAccelerateService`, `CLEAR_APP_CACHE`, `KILL_BACKGROUND_PROCESSES` | O |
| Install / uninstall monitor | `InstallMonitorReceiver`, `UninstallMonitorActivity` | O |
| ADB controller | `AdbControllerActivity` | O, behaviour ? |

## 6. Excluded from the rebuild (monetisation, telemetry, accounts)

Ad SDKs and trackers in the APK: Pangle/TT (`libpangle*`), Kuaishou (`ksad*`), GDT, Baidu ads (`bdxadsdk.jar`), JD ads (`jad_*`),
Huawei ads/HMS, Umeng, Bugly, yfanads, Firebase/FCM. Plus splash ads, premium/VIP screens,
`ADUnlockActivity`, account login, WeChat pay, message box, "scene" pop-ups.

All of these are dropped. Every functional feature ships without a paywall.

## 7. Known security issue to avoid

ES File Explorer ≤ 4.1.9.7.4 ran an unauthenticated HTTP server on port 59777 (CVE-2019-6447).
Any on-device server in the rebuild (FTP, HTTP share, transfer) must be off by default,
bind only when the user starts it, require a per-session token or password, and stop on exit.
