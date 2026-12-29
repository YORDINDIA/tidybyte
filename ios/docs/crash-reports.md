# Crash reports

How to get from "the app crashed" to a file and a line.

## 1. Xcode Organizer first

Open Xcode > Window > Organizer > Crashes, pick TidyByte and a version.
`npm run archive` puts the symbols in the exported IPA (`uploadSymbols` in
`scripts/ExportOptions-export.plist`), and `npm run publish:build` uploads that
IPA, so Xcode shows function names and lines without more work. It covers users who agreed to share analytics with
developers, including people who never open the app again after a crash.

Memory-limit kills are not listed under Crashes. Look at Terminations and Memory
in the Organizer for those.

## 2. A report from a feedback email

The app also receives crash, hang, CPU and disk-write reports through MetricKit
(`Tidybyte/Shared/Utilities/CrashDiagnostics.swift`). It keeps the last 20 in
`Application Support/Diagnostics` and uploads nothing. When the user opens a
feedback email, up to three are in the message body, crashes first, where the user
can read or remove them before sending.

Save the message text to a file and run, on a Mac with Xcode, from `ios/`:

```sh
npm run symbolicate -- report.txt
npm run symbolicate -- report.txt --dsym path/to/Tidybyte.xcarchive
```

The rest of the email and `>` quote marks are ignored. The script exits with 1 and
prints the UUID if it cannot find the dSYM of a TidyByte binary.

### How the dSYM is found

By UUID only, never by name or version, because a wrong dSYM gives wrong lines
that look right. The order is:

1. the path after `--dsym` (a `.dSYM`, an `.xcarchive`, or a folder of them)
2. the folder where `npm run archive` keeps the dSYMs of each build
3. Spotlight (`mdfind`), which knows the archives in Xcode's own folder

`npm run archive` overwrites `build/archive`, so it first copies the dSYMs to
`~/Library/Application Support/TidyByte/dSYMs/<version>-<build>/`.
`TIDYBYTE_DSYM_DIR` changes the parent folder. A second archive of the same
version and build with other UUIDs goes to `<version>-<build>-<UUID>/`; nothing is
overwritten. With the same UUIDs, the first copy is kept.
Back this folder up. A build archived before this existed is only in Xcode's
archives, if it is anywhere.

### How to read the result

- In a crash, frame 0 is the code that was running and each next frame is its
  caller. In a hang, CPU or disk report the order is not documented, so the script
  prints `payload-order`.
- `inlined into` lines belong to the frame above them.
- Frames of Apple's libraries stay as `binary + offset`.
- `signal` and `type` are the Unix signal and the Mach exception. Signal 5 (type
  6) is usually a Swift runtime trap, such as a forced nil or an index out of
  range. Signal 6 is usually an uncaught Objective-C exception; see `objc-name`
  and `objc-format`. Signal 11 is a bad memory access.
- `termination` gives the reason when iOS ended the app. `0x8badf00d` is the
  watchdog (the main thread was blocked). `0xdead10cc` is a file or database lock
  held while the app was suspended.
- `tree unparsed` means that the call stack could not be read, for example because
  it was extremely deep (endless recursion). The other lines are still valid.
- `date` is the end of the MetricKit reporting period, not the time of the crash.

## 3. What is kept, and what is not

Kept: binary names and UUIDs, offsets, counts and codes, app and iOS version,
build, device model, the termination reason (at most 300 characters), and the
name, class and format string of an Objective-C exception.

Never read: the composed exception message and its arguments, because they can
contain file names or other user text. Keep it so.

## 4. Changing the format

`Tidybyte/Shared/Utilities/DiagnosticReportText.swift` writes the text and
`scripts/crash/symbolicate.mjs` reads it. Change both, and the fixture that
`TidybyteTests/CrashReportTests.swift` and `scripts/crash/symbolicate.test.mjs`
share. `npm run check:crash` runs the script tests with fake tools and needs no Mac.

## 5. Checking on a device

MetricKit delivers only on a real device. Install a build, stop the debugger (it
catches the crash instead of iOS), crash the app, open it again, and write a
feedback email. Then symbolicate that text with the dSYM of the same build.
