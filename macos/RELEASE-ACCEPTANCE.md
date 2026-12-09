# TidyByte Mac: direct-release acceptance

The first direct release targets Apple silicon on macOS 26 or later. Developer ID
and notarization are publisher-side steps, not Mac App Store review. Do not
mark a release verified solely because the CI candidate starts or is ad-hoc
signed. The owner signs the final candidate and publishes it after the checks
below pass on the exact release revision. Do not commit, attach or pass signing
credentials into review jobs.

## What to verify

| Area | Exercise on a clean profile | Required evidence |
| --- | --- | --- |
| First launch and permissions | Install from a downloaded DMG on the minimum supported macOS and the latest macOS. Test folder-only, Photos denied/limited, and Full Disk Access off then on. | The app opens from Applications without Gatekeeper overrides. Readable areas work; unavailable areas say Unknown or explain permission requirements. Cancel changes no files. |
| Cleanup and review | Use synthetic folders and an isolated Photos test library: byte duplicates, near images, Live Photos, blurs, bursts and videos. Move a folder after bookmarking and retest after relaunch. | Explain exact vs similar; retain originals and a keeper. Missing/stale paths are not acted on. Photos is isolated from real personal libraries. |
| Restore and compression | Trash then restore a synthetic file, fold exact APFS copies and undo, replace a compressed fixture, and interrupt/relaunch. | Verify bytes, safe fallbacks, Trash or Recently Deleted, and History after restart. Transient storage must never make an undoable action silently lose its recovery record. |
| Protected and irreversible actions | Try protected descendants, a replaced file at the same path and a mixed success/failure batch in scratch fixtures. | Destructive actions are explicit, confirm counts/targets, refuse changed/unsafe paths, and show actual outcomes. Don't test on real files. |
| System-wide tools | Run sample scan/Space Explorer, Monitor, app-uninstall and leftover review, menu bar, localization, accessibility/keyboard, notifications, and MCP dry run. | Check permissions, no background deletions, correct review-only findings, keyboard access and truthful recapture/retry states. Launch GUI for Vision and notifications; headless tests skip those platform-sensitive suites. |
| Signed package and updater | Verify the exact disk image, drag-install, launch and test Sparkle from an older signed app against the exact final release update. | Notarized/stapled DMG and app, expected Developer ID and arm64, SHA-256, successful fresh install and in-place test update. Keep a valid legacy update route for builds that already point there. |

Record the revision, app/build version, operating system, architecture, DMG
SHA-256 and pass/fail per row. If there is no earlier public Mac release, build
an older signed test candidate to exercise Sparkle before activating the first
public feed. Never disable platform checks to make a fixture pass.

## Website and handoff

1. Follow the [local release command](README.md#release) on the trusted signing Mac.
2. On the [TidyByte GitHub Releases page](https://github.com/YORDINDIA/tidybyte/releases),
   attach the exact verified `Tidybyte-<version>.dmg` and checksum to
   `mac-v<version>`. The current website release record resolves to that asset
   name; avoid pointing customers to a CI ZIP or using a different filename.
   Publish the separate Sparkle appcast and update ZIP at the URLs recorded by
   the signing workflow. Test the exact public DMG without a signed-in GitHub
   account and check its digest from a separate clean Mac.
3. Follow the [website deployment checklist](../website/DEPLOY_CHECKLIST.md).
   Keep the Mac release record empty and the download unavailable until the
   final install and update evidence is recorded. Deploy the gated site first
   if production still advertises a stale file. Test the deployed `/mac` and
   both feed hostnames if applicable; passing site CI is not a deployment.

## Competitor priorities

Sources reviewed December 9, 2026. These are product comparisons, not parity
claims or tests of competitors inside a signed build.

| Reference | Benchmark | TidyByte direction |
| --- | --- | --- |
| [PhotoSweeper](https://overmacs.com/) | Similar/edited/time-series grouping, locked sources, review tools and external photo catalogs. | Verify the existing synchronized side-by-side view, quality-ranked keepers and Photos/folder access. Add reference-only source protection before expanding automatic marks or catalog access. |
| [Gemini 2](https://macpaw.com/support/gemini/faq), [Nektony](https://nektony.com/knowledge/duplicate-file-finder-overview), [dupeGuru](https://dupeguru.voltaicideas.net/help/en/folders.html) | Recovery, duplicate monitoring or reference folders, depending on product. | Prefer a protected folder invariant and recoverable approval to permanent deletion or background removal. Preserve manual review for perceptual matches. |
| [Dup](https://getdup.app/) and [Apple Photos](https://support.apple.com/en-gb/guide/photos/pht5a3157c1d/mac) | Perceptual cross-encoding video comparison, and native library deduplication/recovery, respectively. | Verify exact video and Live Photo behavior first; do not label file hashes or size matching as perceptual video parity. Keep future perceptual previews separate from automatic removal or APFS folding. |
| [CleanMyMac](https://macpaw.com/support/cleanmymac/knowledgebase/smart-care), [DaisyDisk](https://daisydiskapp.com/specs), [AppCleaner](https://freemacsoft.net/appcleaner/), [iStat Menus](https://bjango.com/mac/istatmenus/) | System cleanup guidance, disk views, drag-to-uninstall and monitoring. | Verify existing overlap in a native GUI. Do not add malware claims, privileged fan control, background permanent deletion, or cloud file management just to match a checklist. |
