# macOS Localization Pipeline

Tidybyte for Mac ships 25 locales. The authoritative list and plural categories are in `plural-categories.json`; every locale is also available in Tidybyte’s language picker. The English regional catalogs inherit the English source, and Canadian French inherits the French translations. Their checked-in files contain only regional copy differences.

## Catalogs

The SwiftPM build plugin expands the Core and AppKit catalogs and compiles them with Xcode’s `xcstringstool`. On a clean or incremental build, the plugin writes both table types for every language. A table type with no compiler output becomes an empty property list, so removing a plural also removes its old translations.

| Catalog | Source | Output |
|---|---|---|
| Core | `Sources/MacOSCleanerCore` (+ MCP targets) | Core bundle’s `<language>.lproj` tables |
| AppKit | `Sources/MacOSCleanerAppKit` (+ `MacOSCleaner`) | AppKit bundle’s `<language>.lproj` tables |
| Info.plist | Permission prompts from `Scripts/build-app.sh` and the per-language approvals | App bundle’s `<language>.lproj/InfoPlist.strings` tables |

Both SPM resource bundles (`Tidybyte_MacOSCleanerCore.bundle` and `Tidybyte_MacOSCleanerAppKit.bundle`) are embedded in `Tidybyte.app/Contents/Resources/` by `Scripts/build-app.sh`, and their `.lproj` tables are also merged into `Contents/Resources/<lang>.lproj/` alongside compiled `InfoPlist.strings`.

At runtime, `L10n` (`Sources/MacOSCleanerCore/Localization/MacL10n.swift`) searches `Bundle.main`, `Tidybyte_MacOSCleanerCore.bundle`, and `Tidybyte_MacOSCleanerAppKit.bundle` so lookups work identically across `.app`, `swift run`, `swift test`, and `xcodebuild test`.

## Commands

Run from `macos/`. After editing Swift strings or translation JSON, refresh and commit the catalog entries and translations together. Refresh also exports the Info.plist catalog at its historical Xcode path, `Configuration/InfoPlist.xcstrings`. A clean app build generates its own copy from the same checked-in inputs.

```sh
# Regenerate catalogs, seed shared translations from ios/, and validate
./Scripts/localization/refresh.sh

# Strict audit (after all Swift UI/Core strings are localized and translated)
node Scripts/localization/extract.mjs --check
node Scripts/localization/check.mjs --strict

# Prune obsolete catalog keys no longer referenced by Swift sources
./Scripts/localization/refresh.sh --prune
```

The native app-bundle smoke check compares every packaged module table with a fresh `xcstringstool` compilation and checks the merged app tables and every localized permission prompt and display name. Run `python3 Scripts/localization/check-compiled-catalogs.py .build/Tidybyte.app` after building the app. A comparison of expanded source JSON or a SwiftPM fixture with a substitute compiler verifies earlier stages only.

## Files

| Script / File | Purpose |
|---|---|
| `extract.mjs` | Scans Swift sources (`String(localized:)`, SwiftUI `Text`/`Label`/`Button`/..., `L10n.*`) and `Scripts/build-app.sh`, flags `(s)`, `L10n.*(rawValue)`, nested literals, and bare display properties |
| `build-catalog.mjs` | Seeds matching translations from `../ios/scripts/localization/translations/*.json`, records target keys and normalizes format arguments, then builds the Info.plist catalog |
| `catalog-entries.json` | Target keys, Xcode metadata, English overrides and `literalKeys` whose full text is shared across languages. A language’s `strings` dictionary can override a shared literal. |
| `render-catalog.py` | Expands the same inputs for the build plugin and for the audit. To inspect a catalog, run `python3 Scripts/localization/render-catalog.py MacOSCleanerCore -`. |
| `plural-categories.json` | Expected ICU categories for each shipped language, in stable output order |
| `check.mjs` | Verifies 21-language coverage, placeholder parity, ICU CLDR plural rules, and `InfoPlist.xcstrings` parity |
| `plural-categories.mjs` | Derives CLDR plural categories per language from `Intl.PluralRules` |
| `format-placeholders.mjs` | Positional placeholder validator and rewriter |
| `translations/<lang>.json` | Per-language translation dictionaries (`strings`, `infoPlist` and `plurals`) |
| `translations/_scan-findings.json` | Scan findings and explanations from the cleanup rules, system scanner, package-manager scanner and application footprint scanner. Each English key has an editable language-to-translation map. An entry in `<lang>.json` overrides that language’s wording. |
| `translations/_media-cleanup.json` | Labels, instructions and notices for media cleanup tools, review, compression controls, settings and activity. Each English key lists its translations. |
| `translations/_monitor.json` | Labels and messages for the Monitor dashboard, processes, device sensors, alerts and monitoring settings. |
| `translations/_review.json` | Scan planning, action review, execution and undo messages. |
| `translations/_release-safety.json` | Mac release safety prompts and read-only comparisons. |
| `translations/_glossary.json` | Terminology rules and keep-literal tokens |
| `translations/_plural-keys.json` | English `one`/`other` pairs for counted plural keys |

In `catalog-entries.json`, a target key may name an `entryTemplates` record when it shares Xcode metadata with other keys. Use an inline object for a key with its own comment, English override or symbol settings.

Each English key belongs to one grouped table. Edit the language beside the key, or override it in the ordinary per-language `strings` dictionary. The grouped tables are explicit SwiftPM build inputs.

The `InfoPlist` entries record the English prompts and Xcode comments independently of `build-app.sh`. Each locale’s `infoPlist` dictionary holds approved translations keyed by the full English prompt. These values are also available to Core and AppKit. An ordinary `strings` translation wins immediately and refresh records it as the approval. Refresh can recover a missing approval from a previously exported catalog when the English matches and Xcode marks that value translated. New English wording needs its own translation.
