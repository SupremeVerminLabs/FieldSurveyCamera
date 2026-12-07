# Building

Requirements: JDK 17, Android SDK platform 36 + build-tools (Android Studio installs these). Gradle wrapper 8.14.3 is included.

```
./gradlew :core:test                 # unit tests
./gradlew :app:assembleDebug         # dist/FieldSurveyCamera-v0.1.0-1-debug.apk
./gradlew :app:assembleRelease       # dist/FieldSurveyCamera-v0.1.0-1-release.apk
```

APK names are versioned from `appVersionName` / `appVersionCode` at the top of `app/build.gradle.kts`. Bump both for every release you want to keep.

## Signing (important for updates)
Android refuses to update an app signed with a different key, and uninstalling deletes the app-private photos.
So: **always sign releases with the same key**, and back that key up outside the repository.

Provide the key via `keystore.properties` in the project root (git-ignored) or environment variables:

```
storeFile=/absolute/path/to/fsc-release.jks
storePassword=...
keyAlias=fsc
keyPassword=...
```
Env equivalents: `FSC_KEYSTORE_FILE`, `FSC_KEYSTORE_PASSWORD`, `FSC_KEY_ALIAS`, `FSC_KEY_PASSWORD`.
Without a key the release build falls back to the machine-local debug key (installs, but a later build elsewhere cannot update it).
Never commit keystores or passwords; `.gitignore` excludes `*.jks`, `*.keystore` and `keystore.properties`.

## CI
`.github/workflows/build.yml` has two independent jobs:
* `build` - `:core:test`, then `:app:assembleRelease`; uploads artifact `FieldSurveyCamera-apk` (`dist/FieldSurveyCamera-v<name>-<code>-release.apk`) and `core-test-reports`.
* `emulator-tests` - `:app:connectedDebugAndroidTest` on an API 34 emulator; uploads `androidTest-reports`.

Download the APK from the run page (Actions -> the latest run -> Artifacts). Add repository secrets `FSC_KEYSTORE_B64` (base64 of the .jks),
`FSC_KEYSTORE_PASSWORD`, `FSC_KEY_ALIAS`, `FSC_KEY_PASSWORD` to get a stably signed APK; without them the APK is debug-signed with a runner-specific key.
Dependency pins (AGP 8.13.2, Kotlin 2.2.21, compileSdk 36, Compose 1.9.0, lifecycle 2.9.1) are in `gradle/libs.versions.toml`; newer Compose/lifecycle need AGP 9.1+ and compileSdk 37.

## Versioning and in-app updates
CI builds use `versionName 0.2.<run>` and `versionCode <run>+1` (local builds: `0.2.0-local`, code 1), so every CI build is newer.
On pushes to `main` the build job also publishes the APK and `version.json` to a rolling GitHub release tagged `latest`.
The app's *Settings › Updates* downloads from `https://github.com/SupremeVerminLabs/FieldSurveyCamera/releases/download/latest/`.
Requirements: (1) the repository must be **public** (private release assets need a login); (2) every build must be signed with the
**same key**: set the four `FSC_*` secrets. Until then each CI run is signed with a fresh debug key and Android refuses the update (the app
detects this and says so). After the key is set, uninstall once and install the newly signed APK; **export or archive your photos first**,
because uninstalling deletes the app-private photo folder.
