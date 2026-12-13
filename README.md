# TidyByte

[![CI](https://github.com/YORDINDIA/tidybyte/actions/workflows/ci.yml/badge.svg)](https://github.com/YORDINDIA/tidybyte/actions/workflows/ci.yml)
[![Android APK](https://github.com/YORDINDIA/tidybyte/actions/workflows/android-apk.yml/badge.svg)](https://github.com/YORDINDIA/tidybyte/actions/workflows/android-apk.yml)
[![Mac app](https://github.com/YORDINDIA/tidybyte/actions/workflows/macos.yml/badge.svg)](https://github.com/YORDINDIA/tidybyte/actions/workflows/macos.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

TidyByte is a free, open-source cleaner for iPhone, Android, and desktop.
It finds space you can reclaim and removes it only after you approve.
Everything runs on your device. This repository holds every part of it.

| Folder | Product | Built with | Get it |
|---|---|---|---|
| [`ios/`](ios/) | TidyByte for iPhone and iPad. Swipe through the photo library to keep or delete, and clean duplicates, screenshots, and large videos. | Swift, SwiftUI, iOS 17+ | [App Store](https://apps.apple.com/app/id6775769763) |
| [`android/`](android/) | TidyByte for Android. Review photos and videos, clean duplicates and large files, and send approved deletions to the system trash. | Kotlin, Jetpack Compose, Android 11+ | [Download the latest APK](https://github.com/YORDINDIA/tidybyte/actions/workflows/android-apk.yml) |
| [`macos/`](macos/) | Tidybyte for Mac. Caches, developer files, large and old files, duplicates, and apps with their leftovers. Files go to the Trash, and History can restore them. | Swift 6, SwiftPM, macOS 26+ | [Mac release status](https://tidybyte.site/mac) |
| [`website/`](website/) | The marketing site, in 21 languages. | Astro, Tailwind | [tidybyte.site](https://tidybyte.site) |

See [the platform guide](docs/platforms.md) for download links and build details.

Each folder builds on its own. Run its commands from inside it:

```bash
(cd ios && xcodegen generate && npm ci)      # then see ios/README.md
(cd macos && swift build && swift test)      # see macos/README.md
(cd android && source scripts/env.sh && ./gradlew assembleStandardDebug) # see android/README.md
(cd website && npm ci && npm run dev)        # http://localhost:4321
```

### Android APK

Open [Android APK workflow runs](https://github.com/YORDINDIA/tidybyte/actions/workflows/android-apk.yml),
open the newest successful run, and download the `tidybyte-android-apk` artifact.

Releases: iOS tags are `v*` (for example `v1.1.3`), and Mac tags are `mac-v*`
(for example `mac-v1.0.0`).

## Contributing

Contributions are welcome. Read [CONTRIBUTING.md](CONTRIBUTING.md) for setup, the
CI checks, and how to send a pull request.

- New here? Start with a
  [`good first issue`](https://github.com/YORDINDIA/tidybyte/labels/good%20first%20issue).
- Questions and ideas go to
  [Discussions](https://github.com/YORDINDIA/tidybyte/discussions).
- Found a bug? Use the
  [bug report form](https://github.com/YORDINDIA/tidybyte/issues/new/choose).
- Security problems: follow [SECURITY.md](SECURITY.md).

This project follows a [Code of Conduct](CODE_OF_CONDUCT.md).

## Support the project

TidyByte is free, with no ads, accounts, or subscriptions. If it saves you
space, you can support its development:

- [Sponsor on GitHub](https://github.com/sponsors/saksham1991999)
- Star the repository
- Rate the app on the [App Store](https://apps.apple.com/app/id6775769763)

## License

This project is licensed under the MIT License. See the [LICENSE](LICENSE) file
for details.
