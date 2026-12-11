# Cloud drives: setting up the OAuth apps

Strata Files talks to Google Drive, OneDrive, Dropbox and Box through their official APIs. Each service needs an
OAuth app registration that belongs to whoever builds and ships the APK. The repository holds no client ids or
secrets: they come from Gradle properties, so each build owner uses their own.

A provider with no client id still shows on the Cloud screen, greyed out as "Not set up in this build".

## Where the values go

Put them in `~/.gradle/gradle.properties` (not in the project), or pass them with `-P` on the command line or as
CI secrets:

```properties
strata.oauth.google.clientId=1234567890-abc.apps.googleusercontent.com
strata.oauth.microsoft.clientId=00000000-0000-0000-0000-000000000000
strata.oauth.dropbox.appKey=abcdefghijklmno
strata.oauth.box.clientId=abcdefghijklmnopqrstuvwxyz012345
strata.oauth.box.clientSecret=...
```

The app's redirect URI for every provider is:

```
dev.strata.files:/oauth2redirect
```

Sign-in uses the authorization-code flow with PKCE in the system browser (AppAuth), so the app never sees passwords.
Tokens are stored sealed with an Android Keystore key, per account (docs/SECURITY.md).

## Google Drive

1. Google Cloud console: create a project, enable the **Google Drive API**.
2. OAuth consent screen: add the scope `https://www.googleapis.com/auth/drive`. Until the app is verified by
   Google, only listed test users can sign in.
3. Credentials › Create OAuth client ID › **Android**: package `dev.strata.files` and the SHA-1 of your signing key.
   Under the client's advanced settings, allow the custom URI scheme (Google turns this off for new clients).
4. Use the client id as `strata.oauth.google.clientId`.

## OneDrive (Microsoft)

1. Microsoft Entra admin center › App registrations › New registration. Supported account types: personal and
   work/school accounts.
2. Authentication › Add a platform › **Mobile and desktop applications**, redirect URI `dev.strata.files:/oauth2redirect`.
3. API permissions (delegated): `Files.ReadWrite.All`, `User.Read`, `offline_access`.
4. Use the Application (client) ID as `strata.oauth.microsoft.clientId`. No secret is needed.

## Dropbox

1. Dropbox App Console › Create app › Scoped access › Full Dropbox.
2. Permissions: `files.metadata.read`, `files.metadata.write`, `files.content.read`, `files.content.write`,
   `account_info.read`.
3. Settings › OAuth 2 › Redirect URIs: add `dev.strata.files:/oauth2redirect`; allow public clients (PKCE).
4. Use the App key as `strata.oauth.dropbox.appKey`. The app secret is not needed.

## Box

1. Box Developer Console › Create Platform App › User Authentication (OAuth 2.0).
2. Redirect URI: `dev.strata.files:/oauth2redirect`. Scopes: read and write all files and folders.
3. Box's token endpoint requires the client secret, so set both `strata.oauth.box.clientId` and
   `strata.oauth.box.clientSecret`. Anything shipped in an APK can be extracted: treat this secret as public and
   rotate it if it is abused.

## Limits

- Google Docs, Sheets and Slides are listed but can't be downloaded as files (they only exist inside Google's apps).
- Box uploads over 50 MB need Box's chunked upload API, which is not implemented yet.
- Deleting moves items to each service's own trash.
- Cloud files are not streamed: viewers and other apps get a downloaded copy, as for network locations.
