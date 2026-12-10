# Clean-room rules

Strata Files reproduces the *feature set* of an existing Android file explorer, not its code or identity.

## Allowed

- Reading the reference app's manifest, resource names and observed behaviour to list features
  (this is what [FEATURE_INVENTORY.md](FEATURE_INVENTORY.md) records).
- Looking at decompiled code only to answer a behaviour question ("what happens on a name conflict?").
  Write down the behaviour in plain words, then implement it independently.
- Using open-source libraries under their own licences (listed in `gradle/libs.versions.toml`).

## Not allowed

- Copying decompiled code, even renamed or reformatted.
- Using the reference app's name, logo, icons, artwork, strings, layouts or colour scheme.
- Committing the reference APK or anything extracted from it. `*.apk` is in `.gitignore`.
- Re-adding ad, tracking or account SDKs found in the reference app.
