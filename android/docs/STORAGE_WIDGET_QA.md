# Storage widget launcher acceptance

Run on a disposable API 34+ emulator with the actual Pixel launcher (repeat
size and taps on API 30 with its default launcher). Use an English baseline
and repeat the layout check in Arabic and at least one long-label locale.
Save the exact build SHA, before/after PNGs and results; a preview or a test
host is not a substitute for these checks.

1. Install a clean build, do not open it yet, and add **Storage and cleanup**
   from the launcher widget picker. On a fresh launcher instance, verify the
   empty prompt opens TidyByte. Do not inject an APPWIDGET_UPDATE or overwrite
   the widget cache as a substitute for adding it through the launcher.
2. Complete onboarding with full photo access. On this disposable device seed
   identified test screenshots and one large fixture; record their count and
   byte sizes. Reopen TidyByte to let it capture the initial snapshot. On the
   launcher verify 2x2 headline and storage percentage, then resize to 4x2
   and check screenshot count, large-file count, and the Activity line if
   cleanup has already been credited.
3. Tap the summary, screenshot row, large-file row, and Activity row separately,
   returning Home between taps. Verify each opens its intended destination.
   Repeat after deliberately navigating away in TidyByte to exercise warm
   intents. With TalkBack, focus each visible action and activate it; check
   the summary, percentage and row labels are meaningful and none of the
   target actions is swallowed by a parent action.
4. At 200% font scale, inspect real glyphs on 2x2 and 4x2: the summary and
   storage percentage must fit, and detail links may be absent. Resize to a
   host size of at least 250x220 dp and verify the detail links return. Record
   widget content sizes and font scale. Restore the original font setting.
5. On API 31+, set two solid wallpapers with very different hues in
   **Wallpaper & style** and deliberately select their wallpaper color
   palettes. Keep UI mode constant. Capture the same widget after each
   change without removing/re-adding it or changing snapshot data. Compare
   widget surface and filled progress bar (not wallpaper pixels) to confirm
   their colors actually respond. Separately switch dark mode and confirm
   legibility.
6. Resize to 4x2 at default font scale. Tap the screenshot row, move exactly
   one fixture to Trash through the app and accept the system consent prompt
   if shown. Start timing from confirmed deletion. Return Home, observe
   immediately and poll to at least 20 seconds, logging the first frame
   with the expected count and reduced screenshot bytes. Run the test just
   after initial update (active Glance session) and again after waiting two
   minutes (cold session); also verify Restore puts the fixture back in the
   launcher widget. Never force-reload or resize in lieu of automatic
   refresh. Report observed elapsed times against the existing ~2 s target,
   not just eventual success.
7. Verify external changes separately using an app/API that edits MediaStore
   and times the confirmed change (do not use a shell file removal with
   delayed scanner notification as the only measurement). Keep TidyByte
   process alive and launcher visible. For a cold-process/overnight case,
   report separately; Android's scheduled WorkManager run is not immediate.
