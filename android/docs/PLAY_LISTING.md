# Google Play listing and policy text (AND-48)

This document holds the Play Console copy for the `standard` flavor, and the answers for the policy forms. The copy is in English. The text states only features that are in the tracker. Run the checks in the last section before each upload.

## Owner decisions

These items need an answer from the owner before the listing is submitted.

1. **Support link.** Decided: Buy Me a Coffee uses Google Play Billing, not a link. See section 6.
2. **Target audience.** This draft says 18 and over, and not designed for children. Confirm it.
3. **Signing certificate subject.** Check the subject of the `upload` certificate before the first upload. See `docs/RELEASE_AUDIT.md`, O2.
4. **Feature filter.** Every row in `FEATURE_TRACKER.md` reads "Not tested", so no row has the status Done or Partial. This copy uses the stories that are merged on `feat/android`. Confirm that this is the right filter.
5. **Play services telemetry.** The release dex still creates a Play services client from ML Kit classes. The R8 check does not prove that no telemetry is sent. Confirm the data safety answers after the SP7b device recheck.

## 1. Store listing

**App name** (30 characters maximum)

```
TidyByte: Photo Cleaner
```

**Short description** (80 characters maximum)

```
Swipe to free up storage. Clean duplicate, blurry and large files on your phone.
```

**Full description** (4000 characters maximum)

```
Free up storage in minutes. TidyByte finds duplicate photos, blurry shots, screenshots, screen recordings and large files. You clear them with a swipe.

SWIPE TO CLEAN
Review your library one photo at a time. Swipe left to mark a photo for delete. Swipe right to keep it. Nothing is deleted until you confirm. Deleted items go to the trash first, where you can restore them.

CLEANUP TOOLS
- Duplicates: exact and visually similar copies
- Similar photos: near-identical shots taken close together
- Blurry photos: out-of-focus and poorly exposed shots
- Screenshots and screen recordings
- Chat media: images and videos saved by messaging apps
- Bursts: pick the best shot from a burst
- Text photos: photos that contain text
- Large files: the biggest files in your library
- Smart categories: sort photos by what they show, and search by words
- Motion photos: convert motion photos to still photos
- Video compression: make videos smaller and keep them watchable
- Photo compression: re-encode photos to save space

STORAGE AND PROGRESS
- Storage dashboard: see what uses your space
- Activity: see what you cleaned and the space you freed
- Home screen widget with your storage figures
- Launcher shortcuts for the most common cleanups
- Optional weekly cleanup reminder

PRIVACY
Your photos stay on your phone. TidyByte has no account, no ads and no analytics. Photo analysis runs on your device. The app does not request internet access.

FREE
TidyByte has no ads and no subscription. Every feature is free. Optional Buy Me a Coffee tips support development and unlock nothing.
```

## 2. Photo and video permission declaration

Play asks for a declaration for `READ_MEDIA_IMAGES` and `READ_MEDIA_VIDEO`. Use the text below.

**Core functionality.** TidyByte finds and removes unwanted photos and videos across the whole device library. The app needs to read every image and video to detect duplicate, similar and blurry items, and to find the largest files. Without this access, the main functions do not work.

**Why the Photo Picker does not fit.** The Photo Picker returns only the items that the user picks, one selection at a time. It does not give the app access to the library for a full scan. It cannot find duplicates or similar photos across the library. It cannot move items to an album or send items to the trash in bulk after the user confirms them.

**Partial access.** The app supports partial access on Android 14 and later. If the user selects some photos, the app works with those photos. A banner offers to select more photos. The app does not treat a photo that it cannot see as deleted.

**Demo steps for the reviewer.** Use a device with at least 50 photos and two or three duplicate or blurry photos. The labels come from the English string resources. The screen paths are not yet confirmed on a device.
1. Open the app. On the Android permission prompt, choose "Allow all" for full access.
2. On the Swipe tab, tap Start. Swipe left on a photo to mark it for delete, and swipe right to keep it.
3. Tap DELETE at the end of the session, and confirm. The items go to the trash.
4. Open the Cleanup tab, then Duplicates. Select a group, then tap DELETE and confirm.
5. For partial access, reinstall the app. On the Android prompt, choose the option to select photos. The system wording varies by Android version. Then open the Swipe tab. A banner offers Add More Photos.

**MANAGE_MEDIA (optional).** Without this permission, each trash or move batch shows a system confirmation. The app explains the permission and offers to grant it. The app works without it. Demo: Settings, then the "Media management" row (API 31+). Its text explains the permission, and a tap opens the system page that grants it.

**ACCESS_MEDIA_LOCATION.** The app reads the original file so that a compressed copy keeps the location data. The location is not shown or sent anywhere.

**POST_NOTIFICATIONS.** The app asks for this permission only when the user turns on the weekly cleanup reminder in Settings. Demo: Settings, then Cleanup Reminders, then turn on the reminder.

**Foreground services (`FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PROCESSING`).** The compression jobs run as a foreground service while they process media. A notification shows the progress.

## 3. Data safety form

Answer the form as follows. Confirm the answers after the SP7b recheck (owner decision 5).

- **Does the app collect or share any of the required user data types?** No.
- **Is all user data encrypted in transit?** Not applicable. The app has no network permission.
- **Can users request that data be deleted?** Not applicable. The app holds no user data off the device. Users can clear the app's saved data in Android settings.

These answers depend on the following facts. Each fact has a check.

| Fact | Check |
|---|---|
| The `standard` build has no `INTERNET` permission. | `scripts/check-manifest.sh --apk`, and `scripts/check-boundary.sh --apk` (SAFE-12) |
| No network API is used outside the `google` source set. | `scripts/check-boundary.sh` rule 1 |
| No analytics, advertising or crash-reporting SDK is a dependency. | `scripts/check-boundary.sh` rule 3 (approved libraries only) |
| The face detector depends on the Play services ML Kit face module (a transitive artifact). | The runtime dependency report (`release-deps.txt`). |
| ML Kit does not call the Play services telemetry method (`TelemetryLoggingClient.log`). Static result: no ML Kit class calls it in the release dex. Two ML Kit classes still create the Play services client, so this is not a full proof. | `dexdump -d` on the release dex (see `docs/RELEASE_AUDIT.md`, Network and data). Runtime proof: the SP7b recheck on the plain release build (QA). |
| Deletes go to the MediaStore trash only. | `scripts/check-no-permanent-delete.sh` (SAFE-04) |
| No billing library is on the runtime classpath. | `scripts/check-manifest.sh --deps` |

If the `google` flavor is published, its Data safety answers change. Google sign-in and the Google Photos source send data to Google. The `google` flavor needs its own form. Do not reuse these answers for it.

## 4. Content rating

Use the IARC questionnaire with these answers.

- Violence, sexual content, profanity, drugs, gambling: none.
- User-generated content or chat: no. The app shows the user's own media and shares nothing.
- Users can interact or exchange information: no.
- Shares the user's location: no.
- Digital purchases: yes. Optional consumable tips that unlock nothing.

The app shows the user's own photos. The app itself contains no objectionable material.

## 5. Target audience and ads

- Target audience: 18 and over. Not designed for children. (Owner decision, see the top of this document.)
- Ads: the app contains no ads.

## 6. In-app products

Buy Me a Coffee sells three consumable in-app products through Google Play Billing (`com.android.billingclient:billing-ktx`). A tip unlocks nothing. The app consumes each purchase, so the user can tip again. The app has no external payment link.

| Product ID | Name | Description | Price (USD) |
|---|---|---|---|
| `tip.small` | Small Coffee | A one-time tip that supports TidyByte. | 0.99 |
| `tip.medium` | Medium Coffee | A one-time tip that supports TidyByte. | 2.99 |
| `tip.large` | Large Coffee | A one-time tip that supports TidyByte. | 4.99 |

Create the products in Play Console, **Monetize with Play > Products > One-time products**, after a build with the `BILLING` permission is uploaded to a test track. Set them to Active. Add license testers to test a purchase. The app reads the name from its own strings and the price from Play.

## 7. Screenshots

Do not generate screenshots for the listing. Capture them from a device or an emulator with real or sample photos. Use the same screens in light and dark themes.

| Order | Screen | Phone | 7-inch tablet | 10-inch tablet |
|---|---|---|---|---|
| 1 | Swipe home (filters and the Start action) | light, dark | light, dark | light, dark |
| 2 | Swipe deck with the keep and delete stamps | light, dark | light, dark | light, dark |
| 3 | Cleanup home | light, dark | light, dark | light, dark |
| 4 | Duplicates, with a group open for comparison | light, dark | light, dark | light, dark |
| 5 | Blurry photos | light, dark | light, dark | light, dark |
| 6 | Storage dashboard | light, dark | light, dark | light, dark |
| 7 | Activity and savings | light, dark | light, dark | light, dark |
| 8 | Settings | light, dark | not required | not required |

Notes:
- Phone screenshots are required. Tablet screenshots are optional in Play. This list includes them because the layout changes on tablets (navigation rail).
- Check the current Play Console size rules before upload. This document did not verify them.
- Do not add text overlays that claim features outside section 1.

## 8. Before each upload

Run these checks from `android/`:

1. `scripts/release.sh` (gate, signed AAB, jarsigner, alias, INTERNET, version).
2. `scripts/check-manifest.sh --apk app/build/outputs/apk/standard/release/app-standard-release.apk --deps <deps file>`.
3. Confirm the title is 30 characters or fewer, the short description is 80 or fewer, and the full description is 4000 or fewer.
4. Confirm the copy has no em dash and no Google Photos claim.
