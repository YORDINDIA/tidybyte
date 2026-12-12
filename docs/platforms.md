# TidyByte platforms

TidyByte is available on three platform groups.

| Platform | App | Distribution |
|---|---|---|
| iPhone and iPad | Native SwiftUI app for photo-library cleanup | [App Store](https://apps.apple.com/app/id6775769763) |
| Android | Native Kotlin and Jetpack Compose app for photo and video cleanup | [Download the latest APK](https://github.com/YORDINDIA/tidybyte/actions/workflows/android-apk.yml) |
| Desktop | Native Swift app for macOS storage cleanup | [Mac page](https://tidybyte.site/mac) |

All apps process data locally. TidyByte does not require an account, ads, or a subscription.
The Android `standard` build has no network permission. The optional Android `google` flavor adds
the Google Photos source and is not the downloadable APK.

## Android download

The Android APK workflow runs for changes to `android/` on `main` and can also run manually.
To download the current build, open the [workflow runs](https://github.com/YORDINDIA/tidybyte/actions/workflows/android-apk.yml),
select the newest successful run, and download `tidybyte-android-apk` from its Artifacts section.
