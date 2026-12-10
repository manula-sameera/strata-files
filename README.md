# Strata Files

Original open file manager for Android, written in Kotlin and Jetpack Compose.
Its feature set is modelled on a well-known Android file explorer (see `docs/FEATURE_INVENTORY.md`),
re-implemented from scratch: no third-party code, artwork or branding is reused.

## Build

Requirements: JDK 17+ (Android Studio's bundled JBR works), Android SDK with platform `android-37.1`.

```powershell
.\gradlew.bat :core:vfs:test :app:assembleDebug
```

The APK lands in `app/build/outputs/apk/debug/`.

## Layout

- `core/vfs`: backend-independent file system API and the local provider.
- `app`: Android app.
- `docs/ROADMAP.md`: milestones and status.
