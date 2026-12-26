# Strata Files: notes for agents

Kotlin + Jetpack Compose Android file manager. Read `docs/ARCHITECTURE.md` first; milestones are in
`docs/ROADMAP.md`; follow `docs/CLEAN_ROOM.md` and `docs/SECURITY.md`.

## Commands

```sh
./gradlew :core:vfs:test :core:archive:test :core:analyzer:test :core:root:test :core:backup:test \
  :core:crypto:test :core:gesture:test :core:syntax:test :core:templates:test :core:office:test :core:rename:test :core:compare:test :core:vault:test :net:common:test :net:ftp:test :net:sftp:test \
  :net:smb:test :net:webdav:test :net:s3:test :server:ftp:test :server:http:test \
  :net:download:test :net:upnp:test :net:transfer:test :net:cloud:test :net:update:test   # JVM tests, no Android SDK needed
./gradlew :app:assembleRelease                 # R8; add keep/-dontwarn rules for new libraries
./gradlew :app:assembleDebug :app:lintDebug   # needs Android SDK platform android-37.1
```

- `app` uses `compileSdk { version = release(37) { minorApiLevel = 1 } }`: AndroidX libraries in the
  Compose BOM require 37.1.
- AGP 9 compiles Kotlin itself: do not apply `org.jetbrains.kotlin.android` in `app`.
  JVM modules apply `kotlin.jvm` and target Java 17 bytecode (no toolchain: build on any JDK 17+).
- Dependency versions live only in `gradle/libs.versions.toml`. Credit a new library in `ui/about/OpenSource.kt`
  (Settings › About; `OpenSourceTest` fails otherwise).
- Cloud OAuth client ids come from Gradle properties `strata.oauth.*` (docs/CLOUD.md); never commit them. JitPack is allowed only for libsu, through
  `exclusiveContent` in `settings.gradle.kts`.

## Conventions

- Storage backends implement `VfsProvider` in `core:vfs` style; put non-Android backends in JVM modules
  with unit tests. Register them in `AppContainer` (`StrataApplication.kt`). Network backends extend
  `RemoteFileSystem` (`net:common`); paths use the saved location id as authority, never credentials.
- JVM modules run on Android minSdk 26: avoid Java 9+ library APIs (`readNBytes`, `skipNBytes`,
  `URLEncoder.encode(String, Charset)`, `List.removeLast()`...). Lint does not check JVM modules.
- Long operations go through `TaskManager.start` so they get progress, cancellation and conflict prompts.
- New screens: design them on the Claude design canvas first, Material You, using `LocalTypeTints` and
  `MaterialTheme` colours (no hard-coded colours in screens).
- User-facing errors are `VfsException` messages; keep them short and plain.
- Root is optional and off by default: nothing outside the root explorer may call `su`.
- Never put credentials or passwords in WorkManager data, task titles, logs or files; pass ids and look secrets up.
- Commit after each working step with a Conventional Commits message. Never commit `*.apk`,
  `local.properties` or credentials.
