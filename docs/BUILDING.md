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
`.github/workflows/build.yml` runs `:core:test`, builds the release APK and uploads it as an artifact. Add repository secrets
`FSC_KEYSTORE_B64` (base64 of the .jks), `FSC_KEYSTORE_PASSWORD`, `FSC_KEY_ALIAS`, `FSC_KEY_PASSWORD` to get a stably signed APK.
