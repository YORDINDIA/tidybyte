# TidyByte for Android

TidyByte finds photos and videos that you can remove or shrink, and changes nothing until you
confirm. Deleted items go to the system trash, so you can restore them. This is the native Android
port of [TidyByte for iPhone and iPad](https://apps.apple.com/app/tidybyte/id6775769763): Kotlin,
Jetpack Compose and Material 3. It is in development and is not on Google Play yet.

Everything runs on the phone. The release build (`standard`) has no network permission.

## Download

Open the [latest successful Android APK workflow run](https://github.com/YORDINDIA/tidybyte/actions/workflows/android-apk.yml),
then download the `tidybyte-android-apk` artifact. This is an unsigned release APK for Android 11
or newer. Enable installation from the source you use to open the downloaded APK.

This folder is `android/` in the monorepo. It builds on its own. Run every command from inside it.

## Requirements

- macOS on Apple silicon (the scripts also run on Linux in CI).
- JDK 21. `source scripts/env.sh` selects it with `/usr/libexec/java_home -v 21`. Gradle runs its
  daemon on JDK 21 (`gradle/gradle-daemon-jvm.properties`).
- The Android SDK with `platforms;android-37.1` and build-tools 36.0.0. `scripts/env.sh` uses
  `$ANDROID_HOME`, or `/opt/homebrew/share/android-commandlinetools` when it is not set, and writes
  `local.properties` with that path.
- Node 26 for the strings pipeline. CI uses the same major, because the plural rules come from
  Node's ICU data.
- No Gradle install. Use `./gradlew`.

## Build and run

```sh
source scripts/env.sh                       # once per shell
scripts/gate.sh                             # strings, boundary, delete checks, build, lint, unit tests

./gradlew assembleStandardDebug             # app/build/outputs/apk/standard/debug/app-standard-debug.apk
./gradlew installStandardDebug              # install on the connected device or emulator
adb shell am start -n com.sakshammittal.tidybyte/.app.MainActivity

./gradlew assembleStandardRelease bundleStandardRelease   # release APK and AAB (see Signing)
```

The two flavors:

| Flavor | Network | What it adds | Build |
|---|---|---|---|
| `standard` | None. The merged manifest has no `INTERNET` | The release build | `./gradlew assembleStandardDebug` |
| `google` | `INTERNET` | The Google Photos source | `./gradlew assembleGoogleDebug -PGOOGLE_OAUTH_CLIENT_ID=<client ID>` |

The `google` build fails when `GOOGLE_OAUTH_CLIENT_ID` is empty. You can also put
`GOOGLE_OAUTH_CLIENT_ID=<client ID>` in `local.properties`. Because of this rule, a Gradle task for
every variant (`assembleDebug`, `test`, `lint`, `build`) fails without the client ID. Use the
`Standard` tasks.

## Signing

A release build is signed only when `android/keystore.properties` exists. Without it, the release
APK and AAB are unsigned. CI has no keystore and never signs.

`keystore.properties` is in `.gitignore`. Never commit it, and never print its values. It has
these keys:

```properties
storeFile=
storePassword=
keyAlias=
keyPassword=
```

## Structure

| Path | Contents |
|---|---|
| `app/src/main/` | Code and resources for both flavors |
| `app/src/standard/`, `app/src/google/` | Flavor manifests and code. Network code goes only in `google` |
| `app/src/test/` | JVM tests (JUnit 4, Robolectric) |
| `app/schemas/` | Exported Room schemas. Commit them |
| `gradle/libs.versions.toml` | The version catalog. Only approved libraries |
| `scripts/gate.sh` | The gate that agents and CI run |
| `scripts/check-boundary.sh` | No network outside `google`, feature boundaries, approved libraries, `--apk` permission check |
| `scripts/check-no-permanent-delete.sh` | Deletes go to the trash only |
| `scripts/localization/` | Generates the string resources from the iOS catalog |

## More

- [`AGENTS.md`](AGENTS.md): rules for agents and contributors: the gate, ownership, frozen files,
  network and dependencies, safety, strings and tests.
- [`../docs/android-prd.md`](../docs/android-prd.md): what the app does, and the safety contract.
- [`FEATURE_TRACKER.md`](FEATURE_TRACKER.md): the stories, their status, and the iOS parity table.
- [`scripts/localization/README.md`](scripts/localization/README.md): the strings pipeline.
- License: MIT, see [`../LICENSE`](../LICENSE).
