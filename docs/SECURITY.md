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

## Credentials

- Saved passwords and tokens for network locations and cloud drives are encrypted with a key held in the
  Android Keystore. They are never written to logs, `VfsPath` strings, bookmarks or shortcuts.
- OAuth uses the system browser or the provider's SDK, never a WebView that sees the password.

## File access

- All-files access is requested once, with an explanation, and the app works read-only where possible.
- Archive extraction sanitises entry paths (no `..`, absolute paths or drive letters).
- Files given to other apps go through `FileProvider` with per-URI, read-only grants.
- Content from other apps that is opened from a cache copy is shown read-only.
