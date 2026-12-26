# Security rules

## Servers on the device (FTP server, HTTP share, Wi-Fi transfer)

The reference app once shipped an unauthenticated HTTP server on port 59777 that let anyone on the
same network read files (CVE-2019-6447). Every server in Strata Files must:

1. Be off by default and start only from an explicit user action.
2. Require authentication: a random per-session password or token shown on screen, never a fixed default.
3. Bind to the Wi-Fi / hotspot interface only, never to mobile data, and show the address it serves on.
4. Limit access to a folder the user chose, read-only unless the user enables writing.
5. Stop when the user stops it, when the network changes, and after an idle timeout.
6. Show an ongoing notification while running.

How M2 implements this: `app/server/ServerManager.kt`, `ShareNetwork.kt`, `ServerService.kt`,
`server/ftp/DeviceFtpServer.kt` and `server/http/HttpShareServer.kt`. FTP: user `strata`, a 12-character
random password and a random port per session, no anonymous login, 3 login attempts per connection, active
mode only back to the client's own address. HTTP share: a 128-bit token as the first path segment (anything
else is a plain 404), GET/HEAD only, no uploads, paths canonicalised and kept inside the folder (symlinks
included), dot-files hidden, `Content-Security-Policy` forbidding scripts. Neither server shows its secret in
the notification. The QR codes on their screens hold the share link, or the FTP address with the user name; the
FTP password is never put in a code.

Quick Settings tiles (M8, `app/server/ServerTiles.kt`) start and stop the same servers through `ServerManager`, so
every rule above holds. A tap on the lock screen asks to unlock first (`unlockAndRun`); the tile's subtitle shows
the FTP address only, never the password or the share link's token. When a server can't start, the tile opens its
screen instead of retrying.

## Media streaming to the built-in players

- Video and music that are not on local storage play through a `StreamServer` bound to the loopback address
  (`127.0.0.1`), never to Wi-Fi. Other apps on the phone can reach loopback, so every file is published under its
  own random 128-bit id and nothing else answers (404); only GET/HEAD exist. The most recent 500 files stay
  reachable (background audio keeps playing after the player closes); older ones are withdrawn and the server
  lives only in the app process. URLs carry the id and file name, never a location's host or credentials.

## Casting and phone-to-phone transfer

- Cast: the TV gets a URL to a `StreamServer` that publishes only that one file under a random 128-bit id, on the
  Wi-Fi address only, GET/HEAD only, stopped when casting stops or the TV stays idle. Network files are read
  through the phone; the TV never gets credentials. Device descriptions are fetched only from the host that answered SSDP, and parsed with DTDs refused.
- Transfer: receiving is on only while the Receive tab is open and stops after 5 minutes without a sender. Each
  connection does a fresh X25519 exchange; both screens show a 4-digit code derived from the transcript and the
  person must confirm it matches before anything is sent, which defeats a machine in the middle. Data travels in
  AES-256-GCM frames (key per direction, counter nonces), so changed, replayed or reordered data stops the
  transfer. Received paths are sanitised and sizes enforced; failed files are deleted.
  Once both people have accepted, a link that stays quiet for 30 s is treated as dropped and the transfer fails:
  on the receiving side a read that waits that long, on the sending side writes that make no progress for that long
  (the other phone stopped reading); the socket is then closed. Cancelling a transfer closes its socket at once.
- FTP pairing: while the FTP server runs, it also advertises a pairing service (`_strataftp._tcp`) on the same Wi-Fi
  address. A phone running Strata connects to it, does the same X25519 exchange and 4-digit code as transfer (under
  its own protocol name), and the server phone's owner must tap Allow, and should do so only if both screens show
  the same code. Only then does the FTP login (port, user, session password) travel, inside the encrypted channel;
  the requesting phone saves it as a server with the password sealed like any other. Typing the code on the
  requesting phone alone would not be enough: a stranger's app sees the same code on its own leg, so approval
  always happens on the server phone. The pairing service stops with the FTP server. The key exchange must finish
  within 10 s; only the wait for the owner's answer gets the longer prompt time. The Allow dialog shows over any
  screen, and a notification ("Allow X to connect?", no code or login in it) brings it up from the background.
- Discovery on the local network: while Receive is open or the FTP server runs, the phone announces itself over
  mDNS/NSD with its device name (Settings › About › Device name, else the model) and a random per-install id, so
  anyone on that Wi-Fi can see the name. The id is a random UUID made on first use, not tied to the hardware or
  account, and only tells phones with the same name apart; it changes after a reinstall.

## App lock

Settings › App lock (M8, `app/security/AppLock.kt`, `app/ui/lock/AppLockUi.kt`) hides the app behind the phone's own
screen lock: `BiometricPrompt` with the PIN, pattern or password as fallback on Android 10+, the system's
confirm-credential screen on 8 and 9. Strata stores no PIN, hash or biometric data; it keeps only the four choices
in SharedPreferences. While locked, the app's screens leave the composition, so no dialog of theirs can show over
the lock. With "Hide content in recent apps" on, Android 13+ gets a blank recents preview
(`setRecentsScreenshotEnabled(false)`) and older versions get `FLAG_SECURE`. Turning the lock on or off asks for the
screen lock first. The only permission it adds is `USE_BIOMETRIC` (normal, for the system prompt). If the phone's screen lock is removed, the app lock turns itself off, since there is nothing left
to check against. The lock is a privacy screen, not encryption: files stay readable by other apps with storage access.

## Vaults

Vaults (M9, `core:vault`, `app/vault/VaultManager.kt`; format in ENCRYPTION.md) keep names and contents encrypted
at rest in their folder. The vault list (SharedPreferences) holds only names and folder paths. A password is typed
into a dialog, passed on as a `CharArray` and cleared once the key is derived; unlocked keys live only in
`VaultFileSystem` and are wiped on lock. Every vault locks when the app lock locks and after five minutes in the
background. Opening a vault file in a viewer or another app makes a decrypted copy in the app's private cache
(`remote-open`, `archive-preview`), deleted whenever the last vault locks; videos and music stream through the
loopback server without a copy. No thumbnails are made for vault files.

## Credentials

- Saved passwords and tokens for network locations and cloud drives are encrypted with a key held in the
  Android Keystore. They are never written to logs, `VfsPath` strings, bookmarks or shortcuts.
- OAuth uses the system browser or the provider's SDK, never a WebView that sees the password. Cloud sign-in is
  AppAuth with PKCE; each account's token state is sealed with the Keystore key (`SecretCipher`, bound to
  `cloud:<account id>`). OAuth client ids come from Gradle properties, never the repository; Box's client secret
  ships in the APK and must be treated as public (docs/CLOUD.md).
- Network paths use the saved location's id as the authority, never `user:password@host`.
- Unknown SSH host keys and untrusted TLS certificates are confirmed by the user and pinned; a changed one is refused.
  Certificate checking is never turned off.
- Network libraries log through SLF4J, which the app binds to a no-op logger.

## S3 storage

S3 locations (M9, `net:s3`) keep the access key ID in the location record and the secret access key in the
Keystore-sealed secret store, like other server passwords. The secret never goes over the network: requests are
signed with AWS Signature Version 4, and uploads carry the SHA-256 of their body in the signature. Uploads are
spooled to the app's private cache (`s3-upload`) to be hashed and are deleted when the upload ends. Redirects are
not followed. Self-signed certificates (MinIO on a NAS) can be pinned as for WebDAV.

## Root

- Root is never needed for anything but the root explorer. It is off by default; turning it on in Settings starts
  libsu's shell, which makes the root manager ask the user, and the switch stays off unless `su` grants access.
- Pickers and normal browsing never use root. With root on, a local folder the app may not list offers "Open as
  root", which only opens the same place in the root explorer when tapped.
- While it is off, `root://` paths fail with "Root access is off" and no `su` process is started.
- Commands are built with every path single-quoted (`shellQuote`); chmod modes must be 3–4 octal digits and
  chown owners/groups must match `[A-Za-z0-9_.-]`, so user input never reaches the shell unquoted.
- Deleting as root is permanent and the dialog says so; remounting is an explicit menu action.

## Encryption and passwords

- File encryption uses AES-256-GCM with a PBKDF2-HMAC-SHA256 key (600,000 iterations, random salt); see
  [ENCRYPTION.md](ENCRYPTION.md). Passwords travel as `CharArray`, are cleared when the task ends, and are never
  stored, logged or put in task titles. "Delete originals" is a permanent delete, not the recycle bin.

## Background work

- Auto-backup jobs store paths only. A network target is a saved-location path (`sftp://<location id>/...`), so
  WorkManager input data holds just the job id; the worker reads credentials from `LocationStore` when it runs.
  Host keys and certificates must already be pinned: an unknown or changed one fails the run.

## App manager and package visibility

- The app manager needs to see every installed app, so the manifest declares `QUERY_ALL_PACKAGES`. Google Play
  only allows it for apps whose core purpose needs it (file managers and device-management tools qualify) and asks
  for a declaration form; F-Droid and direct installs need nothing. A build for a store that refuses it can drop
  the permission: the manifest's launcher `<queries>` entry still lets the app manager list launchable apps.
- `REQUEST_DELETE_PACKAGES` only opens the system uninstall dialog; the user confirms every uninstall.
- `PACKAGE_USAGE_STATS` is granted by the user in system settings and only adds sizes and last-used dates.
- `WRITE_SETTINGS` ("Modify system settings") is special access the user grants in system settings, asked for only
  from "Set as ringtone"; it is used for nothing but setting the default ringtone, notification and alarm sound.
- Installing a backup goes through the system installer or a PackageInstaller session that the system asks the
  user to confirm.

## File access

- All-files access is requested once, with an explanation, and the app works read-only where possible.
- Archive extraction sanitises entry paths (no `..`, absolute paths or drive letters).
- Files given to other apps go through `FileProvider` with per-URI, read-only grants.
- Content from other apps that is opened from a cache copy is shown read-only.
