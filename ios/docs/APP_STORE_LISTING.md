# App Store Connect Listing — TidyByte

> **Status (2026-12-01):** 1.4.1 (build 16) is live. 1.4.2 (build 17) is
> next: scan progress survives leaving cleanup screens, with saved checkpoints
> and automatic resume. Its copy is below and in `docs/appstore/listings.json`.
> The site's `/changelog` is the canonical version history.

Paste-ready copy for App Store Connect. Char-count annotations are inline. Anything marked **TODO** needs a human decision before submission.

> **Bundle ID (confirmed):** The app ships as **`com.sakshammittal.tidybyte`** (widget: `com.sakshammittal.tidybyte.widget`, tests: `com.sakshammittal.tidybyte.tests`). This matches `AppGroupStore.swift`'s App Group (`group.com.sakshammittal.tidybyte.shared`), both `.entitlements` files, and `project.yml`. Use `com.sakshammittal.tidybyte` when creating the App Store Connect app record, registered to Team **HMWGCVU4SV**.

---

## 1. App Name & Subtitle

**App Name** (max 30 chars):

```
TidyByte: Photo Cleaner
```
23 chars. ✅ This keeps the TidyByte brand and adds the high-intent "Photo
Cleaner" phrase. The same title is used across storefront localizations.

**Subtitle options** (max 30 chars each — pick one):

| Option | Text | Chars | Notes |
|---|---|---|---|
| **New** | `Swipe to free up storage` | 24 ✅ | **Approved candidate.** Pairs the swipe loop with the storage outcome. |
| I | `Clean photos, free up storage` | 29 ✅ | Previous subtitle. |
| H | `Photo cleaner, free space` | 25 ✅ | Shortest phrase carrying both intents, but noun-form and weaker on storage. |
| A | `Swipe to clean your photos` | 26 ✅ | Strong on the swipe hook, weak on storage intent. |
| B | `Declutter photos, free space` | 28 ✅ | Balanced. |
| C | `Photo cleaner & storage saver` | 29 ✅ | Names both the cleaner and the storage outcome. |
| E | `Storage cleaner, photo cleaner` | 30 ✅ | At the limit. Leads with the storage problem. |
| D | `Storage cleaner & photo cleaner` | 31 ❌ | Too long by one character. |
| F | `Clean storage & compress images` | 31 ❌ | Too long by one character. |
| G | `Free storage cleaner & compressor` | 33 ❌ | Too long — listed to show the ceiling. |

Character counts above are measured, not estimated: `[...text].length` in JavaScript.
An earlier revision of this table listed E as 31 characters and marked it too long;
it is 30 and fits. D and F were each overstated by one character. The counts are
what App Store Connect enforces, so they are worth re-measuring after any edit.

**Selected candidate:** `TidyByte: Photo Cleaner` / `Swipe to free up storage`.
The English subtitle is 24 characters. All 21 subtitle localizations are
machine-drafted and have not had a native-speaker review. This is a directional
listing change, not a randomized title test; compare performance to the prior
baseline after release.

Neither option fits the word "compressor" alongside "cleaner" within 30
characters, so the App Store keyword field is where that term belongs.

---

## 2. Promotional Text (max 170 chars)

```
Free up gigabytes in minutes. Swipe to delete, find duplicate and blurry photos, and compress big videos. Free, no ads, no account. Your photos stay on your phone.
```
Length: **163 chars** ✅ (Promotional text can be updated without a new version.)

---

## 3. Description

```
Free up gigabytes of iPhone storage in minutes. TidyByte finds duplicate photos, blurry shots, old screenshots and huge videos, and you clear them with a swipe.

Completely free: no ads, no subscription, no account. Your photos stay on your device. Works on iPhone, iPad and iPhone Duo.

"Storage Almost Full" again? Swipe left to delete, swipe right to keep. Review your whole library one photo at a time, like a dating app, and finally finish the cleanup.

Beyond swiping, TidyByte packs a full toolkit of smart cleanup tools that surface exactly what's wasting your space: exact and visual duplicates, near-identical similar shots, blurry or poorly-lit photos, screenshots, screen recordings, chat media saved by messaging apps, burst sequences, and your largest files. Convert Live Photos to stills and compress videos and photos to save even more — without deleting your memories.

Your iPhone photo library stays on your device. TidyByte analyzes and cleans photos on-device with Apple's Vision and Photos frameworks, including local AI search that finds photos from a plain-language description. There is no TidyByte backend or account, no ads, and no tracking. Your iPhone photo library is never uploaded to TidyByte.

TidyByte is free, with no in-app purchases and no paywalls. Every feature is available to everyone.

Features:
• Tinder-style swipe to review photos and videos — swipe to delete or keep
• Duplicate finder — exact (SHA-256) and visually similar duplicates
• Similar photos — group near-identical shots taken close together
• Blurry photo detection — find out-of-focus and poorly-exposed shots
• Screenshot cleaner — round up and clear screenshots
• Screen recording cleaner — clear forgotten screen recordings, largest first
• Chat media cleaner — review what WhatsApp, Telegram and other messengers saved
• Burst cleaner — pick the best from burst sequences
• Smart Categories — sort photos by content type, with on-device AI search in plain words
• Large file finder — surface the biggest files in your library
• Live Photo converter — turn Live Photos into stills to save space
• Video compression — shrink videos while keeping them watchable
• Photo compression — re-encode photos to reclaim space
• Storage dashboard — see what's using your space at a glance
• Activity & savings — track everything you've cleaned and total space freed
• Home Screen widget and Siri shortcuts for one-tap cleanups
• Optional cleanup reminders via local notifications

Free up space. Keep your privacy. Clean with a swipe.
```

All listed features map to shipping tools (see verification at bottom). No fabricated features.

---

## 4. Keywords (max 100 chars, comma-separated, no spaces after commas)

Apple indexes the app name, subtitle and keyword field together, so words already present in the name or subtitle must not be repeated here. The field therefore depends on which subtitle ships.

**Approved candidate: `TidyByte: Photo Cleaner` / `Swipe to free up storage`.**
The name and subtitle already index "tidybyte", "photo", "cleaner", "swipe",
"free", "up", and "storage", so the field targets other intents. 1.2.0 field
in `docs/appstore/listings.json` (99 chars ✅):

```
duplicate,remover,compress,video,screenshot,blurry,delete,space,phone,image,junk,similar,gallery,ai
```

**1.2.0 change (hypothesis, no search-term data).** Apple combines single
words across the name, subtitle and keyword field, so single words cover more
searches than fixed phrases. "image compressor" and "compress video" become
`compress`, `image` and `video`, which also combine with "photo"
("compress photo", "photo video cleaner"). `remover`, `delete`, `space` and
`phone` are added for "duplicate photo remover", "delete photos", "free up
space" and "phone cleaner". `declutter` is dropped. The 20 localized fields are
unchanged in 1.2.0.

The 1.1.x field, for comparison (93 chars):

```
duplicate,image compressor,compress video,screenshot,blurry,declutter,junk,similar,ai,gallery
```

`cleaner` was removed because the new app name indexes it; `gallery` is back in
the field. This is a **hypothesis, not measurement** — no App Store search-term
or ranking data was inspected:

- `gallery` is assumed to be browsing intent rather than cleanup intent, and the
  app is assumed to rank poorly (or not at all) on it.
- Three of the ten apps in TidyByte's own "You Might Also Like" row carry "AI" in
  the name — AI Duplicate Photo Remover, Photo Cleaner - Cleaner AI, and Cleaner
  AI: Free Up Space — which suggests the token matters, but a competitor's name
  is not evidence about this app's ranking.
- TidyByte ships an on-device AI search without naming it anywhere Apple indexes,
  so the token is cheap to try.
- `gallery` may be less valuable than an alternative term; validate with search
  term data before treating this as settled.

The localized keyword fields were adjusted where the new subtitle created an
exact repeated term. The translations and the full keyword strategy still need
a native ASO review per language.

The following field was for the previous subtitle I. It repeated "storage" and
"clean", both already indexed, and is retained here as a historical example:

```
storage,duplicate,image compressor,compress video,screenshot,blurry,declutter,gallery,clean
```

**If a different subtitle ships**, re-derive the field from that subtitle's words:

Subtitle A (`Swipe to clean your photos`) — 95 chars ✅:

```
storage cleaner,duplicate photo,compress video,image compressor,screenshot,blurry,free up space
```

Subtitle B (`Declutter photos, free space`) — 98 chars ✅:

```
storage cleaner,duplicate photo,image compressor,compress video,screenshot,blurry,clean up,gallery
```

Subtitle C (`Photo cleaner & storage saver`) — the words "photo", "cleaner", "storage" and "saver" are already indexed, so the field targets the remaining intents. 91 chars ✅:

```
duplicate,image compressor,compress video,screenshot,blurry,free up space,declutter,gallery
```

Subtitle H (`Photo cleaner, free space`) — "photo", "cleaner", "free" and "space" are already indexed. 91 chars ✅:

```
storage,duplicate,image compressor,compress video,screenshot,blurry,declutter,gallery,clean
```

**What changed from the previous 93-char field.** `cleaner` moved into the app
name, and `gallery` returned to the field. The current subtitle indexes
`swipe`, `free`, `up`, and `storage`; the remaining terms are candidates, not
measured winners.

**TODO (human):** final keyword tuning is an ASO call. Validate against your App Store Connect search-term data before shipping, and re-check the character count after any subtitle change: 100 characters is a hard limit, and spaces after commas waste them.

**Caveat on localized keywords.** The strict validator removes exact name/subtitle
overlaps. It does not infer stemming, transliteration, or how each storefront
tokenizes a script, so these machine-drafted fields still need native ASO review.

---

## 5. Categories

- **Primary: Utilities** — recommended.
- **Secondary: Photo & Video** — recommended.

**Reasoning:** TidyByte's core value is freeing up device storage and decluttering — a maintenance/utility job — which aligns with how comparable "phone cleaner / storage" apps are categorized and ranked. Photo & Video is the natural secondary since the app operates entirely on the photo library and includes compression/conversion. If ASO data later shows the app ranks better under Photo & Video, the two can be swapped; Utilities is the safer primary for discoverability of cleanup intent.

---

## 6. URLs

| Field | Value | Required? |
|---|---|---|
| Support URL | `https://tidybyte.yord.si/support` | Required |
| Marketing URL | `https://tidybyte.yord.si` | Optional |
| Privacy Policy URL | `https://tidybyte.yord.si/privacy` | **Required** |
| Terms of Service (EULA) link | `https://tidybyte.yord.si/terms` | Required |

The Terms of Service page incorporates Apple's standard EULA by reference for App Store downloads. Leave App Store Connect's custom EULA fields empty (select "Apple's standard EULA"); the link satisfies the "public terms of service" field.

The production site is live at `https://tidybyte.site`. Support and privacy
routes were checked after deployment; verify the terms route before submitting
a new app version. Search Console and Bing sitemap submission were not checked.

---

## 7. Age Rating

**Recommended rating: 4+** (no objectionable content).

Answer the App Store Connect age-rating questionnaire as follows (all "None"/"No"):

- Cartoon or Fantasy Violence: **None**
- Realistic Violence: **None**
- Sexual Content or Nudity: **None**
- Profanity or Crude Humor: **None**
- Alcohol, Tobacco, or Drug Use: **None**
- Mature/Suggestive Themes: **None**
- Horror/Fear Themes: **None**
- Gambling, Contests: **None / No**
- Unrestricted Web Access: **No**
- User-generated content / messaging: **No**

This yields a **4+** rating. Note: the app displays the user's own photos, which may include personal content, but the app itself ships no objectionable content — 4+ is correct.

---

## 8. App Privacy — "Data Not Collected"

In **App Store Connect → your app → App Privacy**:

1. Under "Data Collection," select **"Data is not collected from this app."**
2. This produces a **"Data Not Collected"** privacy label with no data-type details required.

**Rationale (truthful and verifiable):**
- TidyByte has **no backend**. Nothing goes to the developer, and nothing from the iPhone library leaves the device. The optional Google Photos source is hidden in builds without a Google OAuth client ID, which includes 1.2.0.
- All photo analysis (Vision feature prints, blur/exposure detection, SHA-256 hashing) and all cleanup run **100% on-device**.
- There is **no account/login, no analytics SDK, no ad SDK, and no tracking**.
- This is reflected in `Tidybyte/Resources/PrivacyInfo.xcprivacy`: `NSPrivacyTracking = false`, empty `NSPrivacyTrackingDomains`, and an **empty `NSPrivacyCollectedDataTypes` array**. (The file declares only required-reason API usage: DiskSpace, UserDefaults, and FileTimestamp — these are API-usage declarations, not data collection.)

---

## 9. Export Compliance

- The app uses **no encryption** beyond what is exempt (standard OS/HTTPS usage).
- `INFOPLIST_KEY_ITSAppUsesNonExemptEncryption` is set to **`NO`** in `project.yml`, so the value is baked into the build's Info.plist. App Store Connect should **not** show a "Missing Compliance" prompt.
- If a compliance question does appear, answer: **"No"** (the app does not use non-exempt encryption). No CCATS / self-classification report is needed.

---

## 10. App Review Notes

Paste into the **App Review Information → Notes** field:

```
TidyByte cleans up the device photo library. To review it properly:

- Use a PHYSICAL iPhone with REAL photos and videos in the library. The iOS Simulator has a small fake photo library and will not exercise most tools meaningfully.
- On first launch, the app requests Photo Library access — please grant FULL access (read & write). Without it, the Swipe screen and Cleanup tools have nothing to operate on.
- Optionally, the app requests Notifications permission only if "Cleanup Reminders" is enabled in Settings; it is not required to review the app.
- No TidyByte account or login is needed.
- The app is free with no in-app purchases. All processing is on-device. 1.2.0 has no Google Photos UI (no OAuth client ID is set), so the review notes need no test Google account. When a client ID is added, the Cleanup tab shows an "iPhone / Google Photos" switch, and the review notes then need a test Google account from the OAuth test-user list.
- Write actions (deleting photos, saving compressed videos/converted Live Photos) go through the standard iOS PhotoKit confirmation prompts.
```

---

## 11. Screenshots

**Current assets:** `docs/screenshots/iphone/` and `docs/screenshots/ipad/`, seven PNGs each, regenerated by `npm run screenshots`. The legacy flat `docs/screenshots/*.png` files (1206 × 2622, RGBA) are superseded and must not be uploaded — they carry an alpha channel App Store Connect rejects.

**Requirements (verified against Apple, 2026-10):** App Store Connect requires **one iPhone screenshot for "iPhone with Dynamic Island (medium display)"** — accepted sizes **1179 × 2556** or **1206 × 2622** portrait. The 6.9" set (1320 × 2868) is accepted but **optional**; Apple scales the medium set down for larger displays. Because the app ships iPad (`TARGETED_DEVICE_FAMILY: "1,2"`), an **iPad 13-inch screenshot is also mandatory** — accepted sizes **2064 × 2752** or **2048 × 2732** portrait. Minimum 1, maximum 10 screenshots per device size. PNG/JPEG only, and **no alpha channel** — `simctl` output is RGBA and must be flattened. Regenerate with `npm run screenshots`, which writes `docs/screenshots/<iphone|ipad>/` at the exact accepted sizes with alpha stripped and prints a verification table. Source: <https://developer.apple.com/help/app-store-connect/reference/app-information/screenshot-specifications>

Suggested upload order, per device (from `docs/screenshots/<device>/`): `01-swipe-home`, `02-cleanup-tools`, `06-storage-dashboard`, `03-cleanup-duplicates`, `07-activity-savings`, then `04-cleanup-screenshots` and `05-cleanup-blurry-photos`. Up to 10 allowed per device size. The legacy `05-swipe-session`, `06-album-picker` and `07-session-complete` shots need manual taps to reach and are not produced by the automated pipeline.

**iPhone Duo (foldable, shipping 23 October 2026 with iOS 27.1):** App Store Connect grades the two Duo displays as **one row** — a single "iPhone Duo" entry that carries both displays' sizes under one heading — and supplying it earns the **"optimized for iPhone Duo" badge** on the product page. The default model is therefore one Duo row with one group id, `IPHONE_DUO_PROFILE`.

| Row | Accepted sizes (portrait) | Accepted sizes (landscape) | Captured to |
|---|---|---|---|
| iPhone Duo (one row, both displays) | **1398 × 2034** (outer) and **2007 × 2853** (inner) | 2034 × 1398 (outer), 2853 × 2007 (inner) | `docs/screenshots/duo-outer/` and `docs/screenshots/duo-inner/` |

Both are fixed sizes — the 1179-vs-1206 slack the iPhone row allows does not apply — and both are exactly 3× the display's point size. Capture with `node scripts/growth/shoot-screenshots.mjs --duo`, which needs the **iOS 27.1 simulator runtime** (the `--duo` flag checks for it before building), writes the two directories above with alpha stripped, and verifies the dimensions. Both directories feed the single Duo row; capture stays per display, the upload collapses both into one row. Same rules as every other row: PNG/JPEG, no alpha channel, 1-10 per row.

**Status: captured; upload pending the 1.1.1 submission.** Both directories exist — 5 PNGs at 1398 × 2034 and 5 at 2007 × 2853, captured 2026-10-18 on the iOS 27.1 runtime. The App Store Connect group id for the single Duo row is **`IPHONE_DUO_PROFILE`**, read from the live catalog by `npm run publish:verify`; `plan.mjs` pins it as the default, so `npm run publish:media -- --duo` needs no environment variable. A two-group split — setting both `TIDYBYTE_DUO_OUTER_GROUP_ID` and `TIDYBYTE_DUO_INNER_GROUP_ID`, one directory each — remains a **fallback only**, for the case where the catalog really does show two `APP_SCREENSHOT` groups; the published spec says one and the live catalog agrees, so one is the default. Setting only one of the two now throws rather than silently falling back to the single group. See `docs/duo-readiness.md` for the claims ledger and the open items. From **April 2027** the Duo screenshots become **mandatory** for apps built with the iOS 27.1 SDK, so this row stops being optional then.

---

## 12. What's New (v1.4.2 release notes)

```
Scan progress now survives leaving a cleanup screen. Duplicates, Similar Photos, Blurry Photos, Smart Categories, and Text Photos resume from saved checkpoints, including limited Photos access. Start Over lets you discard a saved scan and begin again. Everything still runs on your device: no account, no ads, no subscription.
```
Length: 326 chars. The English note is updated for 1.4.2. Existing localized notes remain from 1.4.1 until native translations are reviewed.

### v1.4.1 release notes, for the record

```
When you compare photos in Duplicates and Similar Photos, they are now sharp, the same as in the full-screen view. In Duplicates, a new Select button on each group marks every copy except the one you keep. Everything still runs on your device: no account, no ads, no subscription.
```
Length: 280 chars. Translated into all 21 storefront locales by `scripts/localization/translations/_notes-1.4.1.mjs`. Duplicates, Similar Photos and Select use the app's own translations.

### v1.4.0 release notes, for the record

```
Long jobs now survive leaving the app: Live Photo conversion and video and photo compression keep running in the background on iOS 26, and on earlier versions they continue when you come back. Swipe sessions remember your place and your marked photos until you reset them in Settings, and the Cleanup tools keep their last scan and your picks. Undo now sits under the photo, and the new Reduce Swipe Motion setting keeps the cards calm. Everything still runs on your device: no account, no ads, no subscription.
```
Length: 511 chars. Translated into all 21 storefront locales by `scripts/localization/translations/_notes-1.4.0.mjs`. The notes name no swipe direction, because right and left swap in Arabic and Hebrew.

### v1.3.0 release notes, for the record

```
Review Live Photos with swipes, then convert the ones you pick to stills in one go, with a single iOS prompt. The new Text Photos tool finds old notes, tickets and receipts full of text that are likely out of date. Cleanup tools can now sort by size, date and more, and the Swipe tab has a new Largest First deck. Everything still runs on your device: no account, no ads, no subscription.
```
Length: 388 chars. Translated into all 21 storefront locales by `scripts/localization/translations/_notes-1.3.0.mjs`. The notes name no swipe direction, because right and left swap in Arabic and Hebrew.

### v1.2.1 release notes, for the record

```
Much faster with large photo libraries. TidyByte now remembers what it has measured, so after the first scan, Storage and Cleanup open in about a second, even with tens of thousands of photos and videos. They no longer get stuck loading when iCloud or an album changes. A photo you swipe past stops downloading from iCloud at once, and the exact duplicate scan reads far fewer files. Everything still runs on your device: no account, no ads, no subscription.
```
Length: 458 chars. Translated into all 21 storefront locales by `scripts/localization/translations/_notes-1.2.1.mjs`. The fix behind it is described in `docs/large-library-performance.md`.

### v1.2.0 release notes, for the record

```
Swipe cards now show the whole photo, so wide shots are no longer cropped. Video and photo compression is more reliable, and when an item cannot be compressed, the full reason now shows under it. Deletes are safer: if you cancel the iOS delete prompt, nothing is counted as freed. Cleanup screens now fit large text sizes without cutting off words. Plus many small fixes and better translations. Everything still runs on your device: no account, no ads, no subscription.
```
Length: 470 chars. Translated into all 21 storefront locales by `scripts/localization/translations/_notes-1.2.0.mjs`.

### v1.1.3 release notes, for the record

```
Faster on large libraries: the first swipe card now appears in about a second, photos load while the app scans, and Storage and Cleanup open much sooner. If your photos did not load, or albums looked empty, TidyByte now tells you why. When iOS shares no photos with the app, or a permission is stuck, you get the exact steps to fix it, with buttons for Settings, choosing photos, and trying again. The Recently Deleted notice no longer hides under the tab bar. Everything still runs on your device: no account, no ads, no subscription.
```
Length: 535 chars. Translated into all 21 storefront locales by `scripts/localization/translations/_notes-1.1.3.mjs`, which reuses the 1.1.2 photo-access text verbatim.

### v1.1.2 release notes, never shipped

1.1.2 (build 9) was withdrawn from review before review started, and the version was renamed to 1.1.3. These notes are kept because 1.1.3 reuses them.

```
If your photos did not load, or albums looked empty, TidyByte now tells you why. When iOS shares no photos with the app, or a permission is stuck, you get the exact steps to fix it, with buttons for Settings, choosing photos, and trying again. Everything still runs on your device: no account, no ads, no subscription.
```
Length: 318 chars. Translated into all 21 storefront locales by `scripts/localization/translations/_notes-1.1.2.mjs`.

### v1.1.1 release notes, for the record

```
Now built for iPhone Duo: same cleanup, adapted to both displays. This update also fixes what a full review found: in Arabic and Hebrew a swipe could show Keep while deleting the photo, switching language mid-session could discard deletions you had not confirmed, and several labels stayed in English. Everything still runs on your device: no account, no ads, no subscription.
```
Length: 376 chars (well under the 4000-char release-notes limit). Translated into all 21 storefront locales by `scripts/localization/translations/_notes-1.1.1.mjs`.

### v1.1.0 release notes, for the record

What users on 1.1.0 can actually see. The Duo sentence in the 1.1.0 draft never went live: build 7 was uploaded before the Duo work landed, so 1.1.0 shipped the language release and nothing else.

```
TidyByte now speaks 20 languages, with full right-to-left layout for Arabic and Hebrew. Dates, sizes and counts follow your region, and Siri shortcuts work in your language. Everything still runs on your device: no account, no ads, no subscription.
```
Length: 268 chars. Source: `scripts/localization/translations/_notes-1.1.0.mjs`.

---

## 12b. Version history for App Store Connect

| Version | Build | Release notes source |
|---|---|---|
| 1.5.0 | 22 | `listings.json` `whatsNew` (from `_notes-1.5.0.mjs`). Organize into Albums (#96), video trimming (#97), Home Screen quick actions (#93). Build 21 was uploaded without the trim ledger fix and never submitted. |
| 1.4.4 | 20 | `listings.json` `whatsNew` (from `_notes-1.4.4.mjs`). Scans resume on very large libraries, 15 new storefront languages, swipe arrow-key and edited-thumbnail fixes. Build 19 was rejected in review; build 20 also removes the Buy Me a Coffee link from Settings. |
| 1.4.2 | 17 | §12 above. Scan progress survives leaving cleanup screens, with saved checkpoints, automatic resume, limited-access scope checks, and Start Over. |
| 1.4.1 | 16 | §12 above. The Compare screen (Duplicates) and Review Group screen (Similar Photos) load a sharp photo at the card's pixel size; before, they showed PhotoKit's fast thumbnail, often a small degraded copy (#44). Select in each Duplicates group header marks every copy but the keeper (#45). |
| 1.4.0 | 15 | §12, "v1.4.0 release notes, for the record". Build 14 was uploaded but never submitted; build 15 adds #42. Batches survive leaving the app (BGContinuedProcessingTask on iOS 26, resume on return before; Stop deletes originals again), saved swipe sessions (Swipe tab, Cleanup review and Live Photo decks) with Keep for Later, Start Over on finished saved decks (not Not Swiped Yet or Largest First), Undo in the button row, Reduce Swipe Motion, and saved scans and picks in the Cleanup tools. |
| 1.3.0 | 13 | §12, "v1.3.0 release notes, for the record". Live Photo swipe review (marked photos convert in one batch, one iOS delete prompt), the Text Photos tool, sort options in every Cleanup tool, and the Largest First swipe deck. |
| 1.2.1 | 12 | §12, "v1.2.1 release notes, for the record". Large-library loading fix: the 1.2.0 regression from #27 cleared the resource cache on most library changes; the cache is now kept, stored on disk, and refreshed a slice at a time. Also cancels PhotoKit loads when a card or cell goes away. See `docs/large-library-performance.md`. |
| 1.2.0 | 11 | §12 above. Delete-prompt fixes (#24), whole-photo swipe cards, compression, accessibility-layout and data-safety fixes (#27). Google Photos stays hidden (no OAuth client ID). |
| 1.1.3 | 10 | §12 above. The photo-access recovery (#11), the large-library speed fixes (#6-#8), the Storage first-load fix (#9) and the Recently Deleted notice fix (#10). |
| 1.1.2 | 9 | Never shipped. Withdrawn from review and renamed to 1.1.3; build 9 is unused. |
| 1.1.1 | 8 | §12 (for the record). The iPhone Duo work and the review fixes, neither of which build 7 carried. |
| 1.1.0 | 7 | The 20-language release: RTL, region-aware formatting, localized Siri phrases. Build 7 is what is live; build 8 was never uploaded for this version. |
| 1.0.5 | 6 | On-device AI search, Screen Recordings tool, Chat Media tool, smarter reminders. |
| 1.0.4 | — | Cleanup tools refresh: UI, honest savings numbers, keep-choices preserved across scans. (1.0.3 was skipped.) |
| 1.0.2 | — | Storage dashboard redesign, cross-tab deep links, cleanup-tool fixes. |
| 1.0.1 | — | Native iPad support, album picker fix, settings layout. |
| 1.0 | 1 | Initial release. |

The same table appears on the site at `https://tidybyte.site/changelog`, which is the canonical version history. `MARKETING_VERSION` and `CURRENT_PROJECT_VERSION` in `project.yml` are the source of truth for the app binary.

---

## 13. Website landing pages (per-feature URLs)

The marketing site now has one landing page per cleanup tool, each targeting its own search intent. Use these as the Marketing URL for App Store Connect promotional links, or in review notes, rather than linking everything to the home page:

| Tool | URL |
|---|---|
| All cleanup tools (hub) | https://tidybyte.site/photo-cleaner |
| Storage cleaner | https://tidybyte.site/storage-cleaner |
| Duplicate photos | https://tidybyte.site/duplicate-photo-cleaner |
| Similar photos | https://tidybyte.site/similar-photo-cleaner |
| Screenshots | https://tidybyte.site/screenshot-cleaner |
| Screen recordings | https://tidybyte.site/screen-recording-cleaner |
| Chat media | https://tidybyte.site/chat-media-cleaner |
| Blurry photos | https://tidybyte.site/blurry-photo-cleaner |
| Large files | https://tidybyte.site/large-file-cleaner |
| Burst photos | https://tidybyte.site/burst-photo-cleaner |
| Live Photo converter | https://tidybyte.site/live-photo-converter |
| Video compression | https://tidybyte.site/video-compression |
| Image compression | https://tidybyte.site/image-compression |
| Photo organizer | https://tidybyte.site/photo-organizer |
| AI photo search | https://tidybyte.site/on-device-ai-photo-search |
| Free, no subscription | https://tidybyte.site/free-photo-cleaner-no-subscription |

---

## Verification Summary

| Item | Limit | Value | Count | OK |
|---|---|---|---|---|
| App Name | 30 | `TidyByte` | 8 | ✅ |
| Subtitle A | 30 | `Swipe to clean your photos` | 26 | ✅ |
| Subtitle B | 30 | `Declutter photos, free space` | 28 | ✅ |
| Subtitle C | 30 | `Photo cleaner & storage saver` | 29 | ✅ |
| Subtitle H | 30 | `Photo cleaner, free space` | 25 | ✅ |
| Promotional Text | 170 | (see §2) | 157 | ✅ |
| Keywords (any subtitle) | 100 | (see §4) | 90–98 | ✅ |

**Shipping cleanup tools** (verified against `Tidybyte/Features/Cleanup/CleanupTool.swift` enum + view directories): Duplicates, Similar Photos, Screenshots, Screen Recordings, Chat Media, Blurry Photos, Smart Categories, Large Files, Burst Photos, Live Photos, Video Compression, Photo Compression — twelve tools, plus on-device AI photo search inside Smart Categories, the Swipe review flow, the Storage dashboard, and the Activity & Savings ledger. **RecentlyDeleted was removed and is intentionally NOT listed.**

**Every claim in §3 maps to shipped functionality.** The "on-device AI search" line describes `Tidybyte/Services/LocalPhotoIntelligence.swift`: FoundationModels when available, keyword label matching otherwise, both local. The "chat media" line describes `ChatAlbumSelection` in `Tidybyte/Features/Cleanup/ChatAlbumSelection.swift`. If a future release removes either, update §3 and the site's tool pages together.

---

## 14. Localized listings

The machine-readable copy lives in **`docs/appstore/listings.json`**, with one entry
per planned storefront locale. The expansion adds Traditional Chinese, Indonesian,
Vietnamese, Thai, Turkish, Polish, Dutch, Ukrainian, Malay, Romanian, Czech, Greek,
Swedish, Urdu, and Odia. Mexican Spanish is another storefront entry only; it uses the
app's existing Spanish translation. The 37 storefront entries are not a count of
live or in-app languages.

The scaffold, validator, and publisher use one storefront mapping in
`scripts/localization/app-store-locales.mjs`. Apple's [metadata shortcodes](https://developer.apple.com/documentation/appstoreconnectapi/managing-metadata-in-your-app-by-using-locale-shortcodes)
differ from the app's locale keys for Dutch (`nl-NL`), Urdu (`ur-PK`), and Odia (`or-IN`).

| Command | Purpose |
|---|---|
| `node scripts/localization/make-listings.mjs` | Regenerates `listings.json` from the English copy in this document. Run it after editing §1–§4 or §12. |
| `node scripts/localization/check-listings.mjs` | Validates every field: character limits, empty values, keyword hygiene (no space after a comma, no term repeated from the name or subtitle), and a shared name across storefronts. |
| `node scripts/localization/check-listings.mjs --strict` | The same, but also fails while any language is untranslated. CI uses this mode. |

**Subtitle and keywords carry the ASO weight:**

1. **Subtitle** — the selected candidate is `Swipe to free up storage` (24 chars).
   Each storefront has authored local copy in `listings.json`; native-speaker
   review is still needed for the new entries. Apple indexes the app name, subtitle,
   and keyword field together, so a subtitle change can make keyword terms
   redundant.
2. **Keywords** — tuned against the selected candidate, but not against App Store
   search-term data. See §4 for the hypothesis and review caveats. The new entries
   fit both Apple's 100-character guidance and [100-byte platform limit](https://developer.apple.com/help/app-store-connect/reference/app-information/platform-version-information);
   previously published copy was left intact.

**What is deliberately *not* localized:**

- `name` stays `TidyByte: Photo Cleaner` in every storefront to keep the brand and
  shared English search phrase consistent. The subtitle, promotional text, and
  description are localized; those machine-drafted translations still need review.
- **Screenshots** are captured in English only (`npm run screenshots`). App Store Connect
  accepts a localized set per language, but Apple does not require one: if a localization
  has no screenshots, the next best available language is shown. Localized screenshots
  remain a design task rather than a translation one — see §11.
- **Growth assets are localized.** In-App Events, Custom Product Pages, Asset Library
  creatives, Product Page Optimization treatments, and the header/search creatives are all
  rendered in all 20 languages by `npm run growth`. That is a hard requirement, not a
  choice: Apple requires text inside a creative asset to be localized for every language
  the app supports. See §15.

**Release gate:** prepare and inspect the rollout with
`npm run publish:prepare -- --dry-run`. Native-review the copy and capture localized
screenshots for the priority markets. Submit a version that contains the corresponding
app translations; do not show new languages on the live storefront ahead of the supporting
binary. Spanish (Mexico) copy does not require a separate Spanish app bundle. Media for the
new storefronts is not generated by the listing scaffold.
