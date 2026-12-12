# TidyByte for Android: Feature Tracker

This is the story list for the Android port. Each row is one story (`AND-xx`). The status column records test results. The spec for each story is in `docs/android-prd.md`. The parity table at the end maps every iOS feature to a story or to the Dropped table.

**Status legend:**
- Not tested: the story has no QA result yet.
- Pass: every acceptance test of the story passes on the QA lane.
- Fail: an acceptance test fails. Record the bug ID in the status note.
- Partial: the story works with a known gap. Record the gap in the status note.

**Columns:**
- **iOS source.** Paths are relative to `ios/Tidybyte/`. A path that starts with `ios/` is relative to the repository root. A bare `:line` refers to the last full path before it in the same cell.
- **Android package.** All packages are under `com.sakshammittal.tidybyte.`.
- **Wave.** The wave and the agent lane (A, B or C) from the approved build plan (2026-12-04). Wave 0 is the serial scaffold that the lead runs.
- **Size.** S is less than 4 h, M is 4-12 h, L is 12-24 h of agent work.
- **Deps.** The stories that must merge first.
- **iOS refs.** The regression IDs that iOS code and tests use.

---

## Changelog

- **2026-12-04 (orchestrator decisions)**: A fingerprint mismatch drops the mark or the queued move, with one notice (SAFE-07, SAFE-14, new test `MoveApplyTest.fingerprintMismatchDropped`). In-app restores write a `restored` ledger row with negative values (SAFE-20, new test `CleanupLedgerTest.restoreWritesNegativeRow`). Unknown sizes show "Size unknown". `reminderWeekday` uses ISO days. `chatAlbumIDs` and `recentAlbumIds` hold `RELATIVE_PATH` values. All rows stay Not tested.
- **2026-12-04**: Tracker created from the port research and the approved build plan. 50 stories, all Not tested. AND-49 (LiteRT embedder) and AND-50 (Recently deleted screen) added by the plan. Parity table added.

---

## Stories

| ID | Title | iOS source | Android package | Wave | Size | Deps | Acceptance tests | iOS refs | Status |
|---|---|---|---|---|---|---|---|---|---|
| AND-01 | Scaffold: Gradle, flavors, theme, nav shell, deep links, AppContainer, app start | `ios/Tidybyte/App/`, `App/RootView.swift`, `App/DeepLink.swift`, `App/TidybyteApp.swift` | app root, core.platform, core.designsystem (theme) | 0 | M | none | NavShellTest, DeepLinkTest | APP-01..16 | Not tested |
| AND-02 | Frozen contracts, fakes, Room v1, strings pipeline | `ios/Tidybyte/Models/` | `*.api`, core.data.db | 0 | M | 01 | SchemaExportTest, StringsPipelineTest | none | Not tested |
| AND-03 | Media query, asset key and fingerprint, version re-map, detection rules | `Services/PhotoLibraryService.swift`, `Services/SavedFromAppMarkers.swift` | core.media | 1 A | L | 02 | DetectionRulesTest, AssetKeyTest, FingerprintRemapTest | SWIPE-03, SHARED-02 | Not tested |
| AND-04 | Trash engine: chunking, fingerprint check, re-query, restore | `Services/PhotoLibraryService.swift:880-932`, `Features/Cleanup/CleanupDeletion.swift` | core.media.trash | 1 A | M | 03 | SAFE-03/04/07/08/09/20 | SWIPE-08 | Not tested |
| AND-05 | Move queue: apply, reverse, banner state | `Features/Swipe/SwipeSessionViewModel.swift:592-638`, `Features/Swipe/AlbumPickerSheet.swift` | core.media.move | 2 A | M | 03, 07 | SAFE-14, MoveApplyTest.fingerprintMismatchDropped | SWIPE-06 | Not tested |
| AND-06 | Permissions, partial access, MANAGE_MEDIA, limited-library picker auto-open | `Shared/Utilities/PhotoAccessRecovery.swift`, `Shared/Utilities/PhotoPermissionHandler.swift`, `Shared/Components/LimitedLibraryBanner.swift`, `Shared/Components/PhotoPermissionView.swift`, `App/RootView.swift` | core.media.access | 2 A | S | 03 | AccessStateTest, SAFE-17 | SWIPE-09 | Not tested |
| AND-07 | Stores: deck, records, ledger, preferences, saved scans, save on background | `Models/SwipeDeckEntry.swift`, `Models/SwipeRecord.swift`, `Models/CleanupActivityRecord.swift`, `Shared/Utilities/CleanupLedger.swift`, `Shared/Utilities/AppPreferences.swift`, `Shared/Utilities/SavedScanStore.swift` | core.data | 1 B | L | 02 | DeckDaoTest, CleanupLedgerTest, CleanupLedgerTest.restoreWritesNegativeRow, SavedScanStoreTest, PreferencesDefaultsTest | SHARED-03, 05-08 | Not tested |
| AND-08 | Compression journal | `Shared/Utilities/CompressionJournal.swift`, `Models/CompressionRecord.swift` | core.data.journal | 1 B | M | 02 | SAFE-11 (U part) | COMP-01, 03-06 | Not tested |
| AND-09 | Library change monitor and epoch | `Services/LibraryChangeMonitor.swift`, `Features/Cleanup/CleanupTool.swift:226` | core.media.monitor | 1 C | S | 03 | LibraryChangeMonitorTest.debounces500ms | none | Not tested |
| AND-10 | Image primitives: Laplacian, exposure, aHash and dHash, SHA-256 | `Services/VisionAnalysisService.swift`, `Services/DuplicateDetectionService.swift` | core.analysis.image | 1 C | M | 02 | LaplacianTest, ExposureTest, HashTest, Sha256StreamTest | DUP-01..02 | Not tested |
| AND-11 | ML Kit wrappers: labels, faces, text | `Services/VisionAnalysisService.swift:77-91`, :350-372 | core.analysis.ml | 2 C | M | 10 | LabelMapTest, TextHeavyTest | none | Not tested |
| AND-12 | Quality score, review reason, keyword search | `Services/LocalPhotoIntelligence.swift` | core.analysis.quality | 2 C | M | 10, 11 | QualityScoreTest, ReviewReasonTest, KeywordQueryTest | none | Not tested |
| AND-13 | Design system components | `ios/Tidybyte/Shared/Components/` | core.designsystem | 1 C | M | 01 | ComponentsRenderTest (R) | none | Not tested |
| AND-14 | Swipe home and filters | `Features/Swipe/SwipeHomeView.swift`, `Features/Swipe/SwipeSessionRoute.swift`, `Features/Swipe/SwipeAlbumPickerSheet.swift` | feature.swipe.home | 2 B | M | 03, 07 | SwipeHomeTest | SWIPE-03 | Not tested |
| AND-15 | Card deck: gestures, motion, stamps, zoom, keys, a11y, player | `Features/Swipe/SwipeCardDeck.swift`, `Features/Swipe/CardView.swift`, `Features/Swipe/ZoomState.swift`, `Shared/Extensions/View+Animations.swift` | feature.swipe.deck | 2 B | L | 13 | SAFE-01, SAFE-02, SwipeMotionSpecTest | SWIPE-01, 07 | Not tested |
| AND-16 | Session: mark, keep, skip, undo, commit | `Features/Swipe/SwipeSessionViewModel.swift` | feature.swipe.session | 3 A | L | 04, 05, 07 | SAFE-03/13/16, SwipeSessionTest | SWIPE-05, 08 | Not tested |
| AND-17 | Album picker and queued move UI | `Features/Swipe/AlbumPickerSheet.swift`, `Features/Swipe/AlbumSheetState.swift` | feature.swipe.album | 4 A | M | 05 | AlbumPickerTest, SAFE-14 (I) | SWIPE-06 | Not tested |
| AND-18 | Completion screen, exit gate, session toolbar, deep-link parking | `Features/Swipe/SessionCompletionView.swift`, `Features/Swipe/SwipeSessionView.swift` | feature.swipe.completion | 4 A | M | 16 | SAFE-15, CompletionScreenTest | SWIPE-02 | Not tested |
| AND-19 | Saved sessions and Start Over | `Features/Swipe/SwipeSessionViewModel.swift:380-433`, :520-553 | feature.swipe.session | 3 A | M | 07, 16 | SavedSessionTest | none | Not tested |
| AND-20 | Worst Shots and Largest First decks | `Features/Swipe/SwipeSessionViewModel.swift:435-538` | feature.swipe.decks | 5 B | M | 12 | WorstShotsTest, SAFE-19 | none | Not tested |
| AND-21 | Cleanup common: selection, keeper, delete flow, filters, scan runner, group comparison pager | `Features/Cleanup/SharedSelection.swift`, `Shared/Utilities/BestAssetSelector.swift`, `Features/Cleanup/CleanupDeletion.swift`, `Features/Cleanup/MediaAssetFilter.swift`, `Features/Cleanup/ScanSupport.swift`, `Shared/Components/GroupComparisonView.swift` | feature.cleanup.common | 2 A | M | 04, 07 | SAFE-05, SAFE-06, KeeperLadderTest, CleanupDeleteFlowTest | SHARED-* | Not tested |
| AND-22 | Cleanup home, badges, Start here label and reclaimable hero card | `Features/Cleanup/CleanupTool.swift`, `Features/Cleanup/CleanupHomeView.swift`, `Features/Cleanup/CleanupHomeViewModel.swift`, `Shared/Components/ReclaimableHeroCard.swift` | feature.cleanup.home | 3 B | M | 21 | CleanupHomeTest | none | Not tested |
| AND-23 | Duplicates | `Services/DuplicateDetectionService.swift`, `Features/Cleanup/Duplicates/DuplicateFinderViewModel.swift` | feature.cleanup.duplicates | 3 C | L | 10, 21, 49 | DuplicateScanTest | DUP-01..12 | Not tested |
| AND-24 | Similar Photos | `Features/Cleanup/Similar/SimilarPhotosViewModel.swift` | feature.cleanup.similar | 4 B | L | 10, 21, 49 | SimilarClusterTest | none | Not tested |
| AND-25 | Blurry Photos | `Features/Cleanup/BlurryPhotos/BlurryPhotosViewModel.swift` | feature.cleanup.blurry | 4 B | M | 10, 21 | BlurryScanTest | none | Not tested |
| AND-26 | Large Files and share | `Features/Cleanup/LargeFiles/LargeFilesViewModel.swift`, `Shared/Components/ShareSheet.swift` | feature.cleanup.largefiles | 3 B | S | 21 | LargeFilesTest | LF-01..07, 09, 10, 12, 13 | Not tested |
| AND-27 | Bursts and Auto-Clean | `Features/Cleanup/Bursts/BurstCleanerViewModel.swift`, `Features/Cleanup/Bursts/BurstSelectionPolicy.swift` | feature.cleanup.bursts | 3 C | M | 03, 21 | BurstGroupingTest | none | Not tested |
| AND-28 | Screen Recordings | `Services/PhotoLibraryService.swift:356-359`, `Features/Cleanup/MediaCleanerViewModel.swift` | feature.cleanup.screenrecordings | 3 B | S | 21 | ScreenRecordingsTest | none | Not tested |
| AND-29 | Screenshots | `Features/Cleanup/Screenshots/ScreenshotCleanerViewModel.swift` | feature.cleanup.screenshots | 3 B | S | 21 | ScreenshotsTest | none | Not tested |
| AND-30 | Text Photos | `Features/Cleanup/TextPhotos/TextPhotosViewModel.swift` | feature.cleanup.textphotos | 4 C | M | 11, 21 | TextPhotoPolicyTest | none | Not tested |
| AND-31 | Smart Categories and keyword search | `Services/PhotoCategorizationService.swift`, `Features/Cleanup/SmartCategories/SmartCategoriesViewModel.swift` | feature.cleanup.smartcategories | 5 A | M | 11, 12, 21 | SmartCategoriesTest | none | Not tested |
| AND-32 | Chat Media | `Features/Cleanup/MediaCleanerView.swift`, `Features/Cleanup/ChatAlbumSelection.swift` | feature.cleanup.chatmedia | 5 C | M | 21 | ChatBucketTest | none | Not tested |
| AND-33 | Compression runner and worker | `Shared/Utilities/CompressionBatchRunner.swift`, `Shared/Components/ReplaceOriginalsNotice.swift` | core.work.compression | 4 C | M | 08 | SAFE-10, SAFE-18, CompressionRunnerTest | COMP-12, 14 | Not tested |
| AND-34 | Motion photo converter and swipe review | `Features/Cleanup/LivePhotos/LivePhotosConverterViewModel.swift`, `Features/Cleanup/LivePhotos/LivePhotoSwipeReview.swift` | feature.cleanup.motionphotos | 5 C | L | 33 | MotionPhotoStripTest, MotionPhotoConvertTest (I) | none | Not tested |
| AND-35 | Video Compression and compression history | `Services/VideoCompressionService.swift`, `Features/Cleanup/VideoCompression/VideoCompressionViewModel.swift`, `Features/Cleanup/VideoCompression/CompressionHistoryView.swift` | feature.cleanup.videocompression | 5 A | L | 33 | VideoCompressionTest | COMP-07, 08, 10, 16, 17 | Not tested |
| AND-36 | Photo Compression | `Services/PhotoCompressionService.swift`, `Features/Cleanup/PhotoCompression/PhotoCompressionPolicy.swift`, `Features/Cleanup/PhotoCompression/PhotoCompressionViewModel.swift` | feature.cleanup.photocompression | 5 B | L | 33 | PhotoCompressionTest, SAFE-19 | COMP-07, 08, 09, 11 | Not tested |
| AND-37 | Storage dashboard | `Features/Storage/StorageDashboardView.swift`, `Features/Storage/StorageDashboardViewModel.swift`, `Models/MediaLibraryStats.swift` | feature.storage | 6 A | L | 03, 07 | StorageBucketerTest, StorageDashboardTest | none | Not tested |
| AND-38 | Storage and widget snapshots, daily scan | `Shared/Utilities/WidgetSnapshotCoordinator.swift`, `Models/StorageSnapshot.swift` | core.work.snapshot | 2 C | S | 07 | SnapshotWorkerTest | none | Not tested |
| AND-39 | Activity and savings | `Features/Activity/ActivityView.swift`, `Features/Activity/ActivityViewModel.swift`, `Shared/Utilities/CleanupActivitySummary.swift` | feature.activity | 6 A | M | 07 | ActivitySummaryTest | COMP-01 | Not tested |
| AND-40 | Settings: language override, appearance, haptics toggle, Reset Swipe Sessions, Clear Saved Scans | `Features/Settings/SettingsView.swift`, `Shared/Localization/AppLanguage.swift`, `Shared/Localization/AppAppearance.swift` | feature.settings | 6 B | M | 07 | SettingsTest | none | Not tested |
| AND-41 | Reminders: weekly worker and notification | `Services/NotificationService.swift` | core.work.reminder (worker); the toggle ships in AND-40 | 4 C | S | 07 | ReminderScheduleTest | none | Not tested |
| AND-42 | Review prompt, share, rate, feedback email, support link | `Shared/Utilities/AppPreferences.swift:270-275`, `Shared/Components/HappyPathPromptCard.swift`, `Shared/Components/HappyPathCelebrationModifier.swift`, `Features/Settings/SettingsView.swift` | feature.settings | 6 B | S | 18 | ReviewMilestoneTest | none | Not tested |
| AND-43 | Onboarding and Swipe Guide | `Features/Onboarding/OnboardingView.swift` | feature.onboarding | 4 A | S | 06 | OnboardingTest | none | Not tested |
| AND-44 | Glance widget | `ios/TidybyteWidget/` | widget | 6 B | M | 38 | WidgetSnapshotTest, WidgetRenderTest | none | Not tested |
| AND-45 | Launcher shortcuts | `AppIntents/CleanupIntents.swift`, `AppIntents/TidybyteShortcuts.swift` | widget (`res/xml/shortcuts.xml`) | 6 B | S | 01 | ShortcutsTest | none | Not tested |
| AND-46 | Google Photos and media source switch | `ios/Tidybyte/Features/GooglePhotos/`, `ios/Tidybyte/Services/Google/` | feature.googlephotos | 6 C | L | 10, 21, 49 | GooglePhotosGateTest, GooglePhotosScanTest | none | Not tested |
| AND-47 | Localization (21 languages) and RTL pass | `Resources/Localizable.xcstrings` | `res/values-*/` | 7 A | M | all | LocaleCoverageTest, RtlLayoutTest (I) | none | Not tested |
| AND-48 | Release hardening: no-network manifest, R8, signed AAB, Play listing, permission declaration, Payments policy check | `ios/docs/APP_STORE_LISTING.md` | build config, `android/docs/PLAY_LISTING.md` | 7 B | S | all | SAFE-12 | none | Not tested |
| AND-49 | LiteRT embedder and threshold calibration | `Services/DuplicateDetectionService.swift:434`, `Features/Cleanup/Similar/SimilarPhotosViewModel.swift:100` | core.analysis | 1 C | M | 10 | EmbedderCalibrationTest | none | Not tested |
| AND-50 | Recently deleted screen | `Shared/Components/RecentlyDeletedNotice.swift`, `Features/Storage/StorageDashboardView.swift` | feature.storage | 6 A | M | 04 | RecentlyDeletedTest, TrashRestoreTest | none | Not tested |

Wave 7 agent C is the bug buffer. It owns no story. It works on every row that is Partial or Fail.

---

## Dropped

These iOS features have no Android story. The parity table points here.

| ID | iOS feature | Android | Reason |
|---|---|---|---|
| DROP-01 | iCloud badge, iCloud download and the iCloud-only skip | None. `IS_PENDING` rows are excluded. | MediaStore lists only local files. |
| DROP-02 | iCloud Status card on Storage | None. | MediaStore lists only local files. |
| DROP-03 | Lens Smudge tab and smudge review reason | None. | No model in the approved libraries. |
| DROP-04 | Camera Formats card (Cinematic and Spatial video) | None. | Android has no such formats. |
| DROP-05 | Foundation Models natural-language search | Keyword search over stored labels (AND-31). | On-device language models are not in the approved libraries. |
| DROP-06 | Siri phrases (`Resources/AppShortcuts.xcstrings`) | Launcher shortcuts (AND-45). | No equivalent. |
| DROP-07 | Free Space answer-in-place intent | The widget shows the figure (AND-44). | No equivalent. |
| DROP-08 | Burst user pick | The OEM cover frame is the keeper. | Android has no user pick. |
| DROP-09 | ResourceCache (`Services/PhotoLibraryService.swift:1695`) | None. | `SIZE` is a MediaStore column. |
| DROP-10 | App Group store and the widget pending route (`Shared/Widget/AppGroupStore.swift`) | The widget opens deep links directly (AND-44). | The Glance widget runs in the app process. |
| DROP-11 | Keychain token storage | None. | `AuthorizationClient` keeps no refresh token (AND-46). |
| DROP-12 | Hidden flag on copies | None. | No MediaStore column. |
| DROP-13 | "Restricted" permission state | None. | No equivalent. |

---

## Parity table

Every item of the iOS feature inventory maps to one story or one Dropped row. The items are the numbered inventory sections (1.1-1.8, 2.1-2.12, 3.0-3.13, 4.1-4.4, 6.1-6.6), the 11 persistence rows of inventory section 5 (5.1-5.11, in table order), and the named sub-features of those sections. A sub-feature has a three-part ref, such as 3.4.1.

| Ref | iOS feature | Maps to | Android note |
|---|---|---|---|
| 1.1 | App entry, database fallback, daily scan on activate, cache clear on memory warning | AND-01 | Room with in-memory fallback. The daily scan is AND-38. `onTrimMemory` clears the thumbnail cache. |
| 1.2 | Four tabs, one navigation stack each, iPad sidebar | AND-01 | `NavigationSuiteScaffold`: bottom bar on phones, rail on tablets. |
| 1.3 | Media source switch (iPhone / Google Photos) | AND-46 | "This phone" / "Google Photos" segmented button, `google` flavor only. |
| 1.4 | Photo permission gate and limited access | AND-06 | Partial access on API 34+. |
| 1.4.1 | Limited-library picker auto-open, once per launch | AND-06 | Opens the system picker when partial access has no selection. |
| 1.4.2 | Permission status and buttons in Settings | AND-40 | Includes the `MANAGE_MEDIA` status on API 31+. |
| 1.5 | Onboarding, three pages | AND-43 | |
| 1.5.1 | Swipe Guide: reopen onboarding from Settings | AND-43 | |
| 1.6 | Deep links and pending routes | AND-01 | `tidybyte://` intent filter. |
| 1.6.1 | Link held while swipe deletions are unconfirmed | AND-18 | Parked until the exit gate resolves. |
| 1.6.2 | Widget route through the App Group | AND-44 | Direct deep-link intents. See DROP-10. |
| 1.6.3 | Reminder notification tap opens Cleanup | AND-41 | |
| 1.7 | Save on background (flush saved scans) | AND-07 | `ProcessLifecycleOwner` ON_STOP. |
| 1.8 | Language, RTL layout and Reduce Motion default | AND-47 | |
| 1.8.1 | Language override in the app | AND-40 | `AppCompatDelegate.setApplicationLocales`. |
| 1.8.2 | Reduce Swipe Motion follows the system setting until set | AND-15 | Reads the animator duration scale. |
| 2.1 | Swipe home and seven filter cards | AND-14 | |
| 2.1.1 | Photos Before a Date sheet with presets | AND-14 | |
| 2.1.2 | Specific Album list with search | AND-14 | Folders by `BUCKET_ID`. |
| 2.1.3 | "N items marked for deletion" on each card | AND-14 | |
| 2.2 | Deck contents and default order | AND-03 | MediaStore queries. |
| 2.2.1 | Not in Any User Album filter | AND-03 | Default-folder rule. |
| 2.2.2 | Bursts collapse to one card | AND-19 | |
| 2.2.3 | Not Swiped Yet excludes swiped items and bursts | AND-19 | |
| 2.2.4 | Largest First deck | AND-20 | |
| 2.2.5 | Worst Shots deck | AND-20 | Heuristic Q replaces the aesthetics score. |
| 2.2.6 | Tool decks keep the tool's order (custom ID list) | AND-16 | Deck key `null`. |
| 2.2.7 | Detail window 40, prefetch 10 | AND-15 | |
| 2.3 | Gestures, thresholds, stamps, stack, haptics | AND-15 | |
| 2.4 | Card display: zoom, video, badges | AND-15 | |
| 2.4.1 | One-time zoom hint | AND-15 | Key `hasSeenZoomHint`. |
| 2.4.2 | iCloud badge and iCloud download failure state | DROP-01 | |
| 2.4.3 | Live Photo playback on the card | AND-15 | Motion photo playback with Media3. |
| 2.5 | Five action buttons: Delete, Skip, Undo, Album, Keep | AND-16 | |
| 2.5.1 | Album sheet: search, New Album, recents, Keep Without Album | AND-17 | |
| 2.5.2 | Add to album | AND-05 | Queued move to `Pictures/<Album>/`. |
| 2.6 | Undo stack | AND-16 | |
| 2.7 | Delete later, confirm once | AND-16 | Trash engine in AND-04. |
| 2.8 | Completion screen and batch review | AND-18 | |
| 2.8.1 | Review Marked Items grid | AND-18 | |
| 2.8.2 | Exit dialog: Delete, Keep for Later, Keep All Items, Cancel | AND-18 | |
| 2.8.3 | Session toolbar: N of M, Exit, trash count | AND-18 | |
| 2.8.4 | Share TidyByte after a deletion | AND-18 | `ACTION_SEND` chooser. |
| 2.8.5 | Recently Deleted notice | AND-50 | Restore snackbar and the Recently deleted screen. |
| 2.8.6 | Empty states: All Photos Reviewed, All Caught Up | AND-19 | |
| 2.9 | Saved sessions and Start Over | AND-19 | |
| 2.9.1 | Reset Swipe Sessions | AND-40 | Disabled while a move is queued. |
| 2.10 | Reduce Swipe Motion | AND-15 | |
| 2.11 | AI review reason | AND-12 | Rule-based, first match. |
| 2.12 | VoiceOver actions and keyboard shortcuts | AND-15 | TalkBack custom actions. Arrow keys mirror in RTL. |
| 3.0 | Cleanup home: three groups, badges | AND-22 | |
| 3.0.1 | Cleanup "Start here" label and reclaimable hero card | AND-22 | |
| 3.0.2 | Scans keep running after leaving the screen | AND-21 | App-scoped scan runner. |
| 3.0.3 | Shared delete flow | AND-21 | |
| 3.0.4 | Shared selection: toggle, keeper, group, suggested | AND-21 | |
| 3.0.5 | Shared filters and sorts | AND-21 | |
| 3.0.6 | Saved scans with resume | AND-07 | JSON in `filesDir`. |
| 3.1 | Duplicates: exact and visual | AND-23 | |
| 3.1.1 | Group comparison pager | AND-21 | Shared by duplicates, similar and bursts. |
| 3.1.2 | Visual match with the feature print | AND-49 | LiteRT embedder, SP8 threshold. |
| 3.2 | Similar Photos | AND-24 | |
| 3.3 | Blurry, Too Dark, Overexposed | AND-25 | |
| 3.3.1 | Lens Smudge tab | DROP-03 | |
| 3.4 | Large Files | AND-26 | |
| 3.4.1 | Large Files share | AND-26 | `ACTION_SEND_MULTIPLE` of content URIs, no export. |
| 3.5 | Bursts | AND-27 | Filename and time-window grouping. |
| 3.5.1 | Burst Auto-Clean | AND-27 | |
| 3.6 | Screen Recordings | AND-28 | |
| 3.7 | Screenshots | AND-29 | |
| 3.8 | Text Photos | AND-30 | |
| 3.9 | Smart Categories | AND-31 | |
| 3.9.1 | Natural-language search | DROP-05 | Keyword search ships in AND-31. |
| 3.10 | Chat Media | AND-32 | New notice text. |
| 3.11 | Live Photos converter | AND-34 | Motion Photos. |
| 3.11.1 | Live Photo swipe review | AND-34 | Deck `motionPhotos`. |
| 3.12 | Video Compression | AND-35 | |
| 3.12.1 | Compression history screen | AND-35 | |
| 3.12.2 | Background run and end-of-batch delete | AND-33 | WorkManager foreground worker. |
| 3.13 | Photo Compression | AND-36 | HEIF or JPEG (D6). |
| 3.13.1 | Max-size mode and Check Result Sizes | AND-36 | |
| 3.13.2 | Replace-originals notice and Delete Originals toggle | AND-33 | |
| 4.1 | Storage dashboard | AND-37 | |
| 4.1.1 | "You Could Free" card | AND-37 | |
| 4.1.2 | Your Savings card | AND-37 | Opens Activity. |
| 4.1.3 | Recently Deleted shortcut (`photos-redirect://`) | AND-50 | In-app Recently deleted screen. |
| 4.1.4 | Library Breakdown donut | AND-37 | |
| 4.1.5 | Device Storage and Open Settings | AND-37 | |
| 4.1.6 | Where Your Storage Goes | AND-37 | |
| 4.1.7 | iCloud Status card | DROP-02 | |
| 4.1.8 | Library Size trend | AND-37 | Snapshots come from AND-38. |
| 4.1.9 | Camera Formats card | DROP-04 | |
| 4.1.10 | Pull to refresh | AND-37 | |
| 4.2 | Activity | AND-39 | |
| 4.3 | Settings | AND-40 | |
| 4.3.1 | Permissions section | AND-40 | |
| 4.3.2 | Language override | AND-40 | |
| 4.3.3 | Appearance setting | AND-40 | |
| 4.3.4 | Haptics toggle | AND-40 | |
| 4.3.5 | Swipe settings: default filter, Reduce Swipe Motion | AND-40 | |
| 4.3.6 | Cleanup settings: time window, blur, category, large threshold | AND-40 | |
| 4.3.7 | Compression settings | AND-40 | |
| 4.3.8 | Reminders setting | AND-41 | The toggle is in the AND-40 screen. |
| 4.3.9 | Reset Swipe Sessions | AND-40 | |
| 4.3.10 | Clear Saved Scans | AND-40 | |
| 4.3.11 | Swipe Guide | AND-43 | |
| 4.3.12 | Feedback email: Report a Bug, Request a Feature | AND-42 | `ACTION_SENDTO` mailto. |
| 4.3.13 | Rate on the App Store | AND-42 | Rate on Google Play (`market://`). |
| 4.3.14 | Share with Friends | AND-42 | `ACTION_SEND` chooser. |
| 4.3.15 | Buy Me a Coffee tips | AND-42 | Three Play Billing consumables (`tip.small`, `tip.medium`, `tip.large`). Not tested on a device: needs the products in Play Console. |
| 4.3.16 | About: version, build, acknowledgements | AND-40 | |
| 4.4 | Google Photos source | AND-46 | `google` flavor only. |
| 4.4.1 | Storage mode: quota and insights | AND-46 | |
| 4.4.2 | Cleanup mode: picker scan | AND-46 | |
| 4.4.3 | Review sheet and Open Google Photos | AND-46 | No delete API. |
| 4.4.4 | Sign-in with PKCE | AND-46 | `AuthorizationClient` (D2). |
| 5.1 | SwipeRecord store | AND-07 | Room `swipe_record`. |
| 5.2 | SwipeDeckEntry store | AND-07 | Room `swipe_deck_entry`. |
| 5.3 | CompressionRecord store | AND-08 | Room `compression_record`. |
| 5.4 | StorageSnapshot store | AND-38 | Room `storage_snapshot`. |
| 5.5 | CleanupActivityRecord store | AND-07 | Room `cleanup_activity`. |
| 5.6 | CleanupLedger totals | AND-07 | DataStore cache. |
| 5.7 | ResourceCache | DROP-09 | |
| 5.8 | SavedScanStore | AND-07 | |
| 5.9 | AppPreferences | AND-07 | DataStore with the iOS key names. |
| 5.10 | App Group store | DROP-10 | |
| 5.11 | Keychain tokens | DROP-11 | |
| 6.1 | Home screen widget | AND-44 | Glance. |
| 6.2 | Siri and Shortcuts actions | AND-45 | 4 static launcher shortcuts. |
| 6.2.1 | Siri phrases | DROP-06 | |
| 6.2.2 | Free Space answer in place | DROP-07 | |
| 6.2.3 | Find Duplicates and Compress Videos actions | AND-01 | Deep link only. |
| 6.3 | Weekly reminder | AND-41 | |
| 6.4 | Review prompt | AND-42 | Play In-App Review, `market://` fallback (D3). |
| 6.5 | Tips and support links | AND-42 | See 4.3.15. |
| 6.6 | In-app purchases and paywall | AND-48 | iOS has none. Release hardening checks that no billing library ships. |
