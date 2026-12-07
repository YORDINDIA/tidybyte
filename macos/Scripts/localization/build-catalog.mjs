#!/usr/bin/env node
/** Refresh the per-target catalog keys, normalized translations and Info.plist. */

import { execFileSync } from 'node:child_process';
import { readFileSync, writeFileSync, existsSync, mkdirSync } from 'node:fs';
import { join, dirname, relative } from 'node:path';
import { fileURLToPath } from 'node:url';
import { LANGUAGES } from './plural-categories.mjs';
import { positionalize } from './format-placeholders.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const ROOT = join(HERE, '..', '..');
const ENTRIES_PATH = join(HERE, 'catalog-entries.json');
const INFO_PLIST_CATALOG_PATH = join(ROOT, 'Configuration/InfoPlist.xcstrings');
const BUILD_APP_PATH = join(ROOT, 'Scripts/build-app.sh');
const TRANSLATIONS_DIR = join(HERE, 'translations');
const IOS_TRANSLATIONS_DIR = join(ROOT, '..', 'ios/scripts/localization/translations');

const prune = process.argv.includes('--prune');

function readJSON(path, fallback) {
  try {
    return JSON.parse(readFileSync(path, 'utf8'));
  } catch {
    return fallback;
  }
}

function translationFile(dir, language) {
  const path = join(dir, `${language}.json`);
  if (!existsSync(path)) return {};
  const file = readJSON(path, undefined);
  if (file === undefined) {
    throw new Error(
      `${relative(ROOT, path)} exists but is not valid JSON; fix it before building the catalog`,
    );
  }
  return file;
}

function readInfoPlistDescriptions() {
  if (!existsSync(BUILD_APP_PATH)) return [];
  const script = readFileSync(BUILD_APP_PATH, 'utf8');
  const found = [];
  const pattern = /<key>(\w*UsageDescription)<\/key>\s*<string>([^<]+)<\/string>/g;
  let match;
  while ((match = pattern.exec(script)) !== null) {
    found.push({ key: match[1], english: match[2] });
  }
  return found;
}

/**
 * Seeds matching translations from `../ios/scripts/localization/translations/`
 * for any key present in Mac sources/catalogs, without overwriting existing
 * Mac translations.
 */
function loadAndSeedTranslations(allMacKeys, entries, plurals) {
  mkdirSync(TRANSLATIONS_DIR, { recursive: true });
  const byLanguage = new Map();
  const literals = Object.fromEntries((entries.literalKeys ?? []).map(key => [key, key]));
  function englishOverride(target, key) {
    const entry = entries[target][key];
    const metadata = typeof entry === 'string' ? entries.entryTemplates[entry] : entry;
    return metadata?.english?.value;
  }

  for (const language of LANGUAGES) {
    if (language === 'en') continue;
    const macFile = translationFile(TRANSLATIONS_DIR, language);
    const macStrings = { ...literals, ...macFile.strings };
    const macPlurals = { ...(macFile.plurals ?? {}) };

    let seededCount = 0;
    const iosPath = join(IOS_TRANSLATIONS_DIR, `${language}.json`);
    if (existsSync(iosPath)) {
      const iosFile = readJSON(iosPath, {});
      const iosStrings = iosFile.strings ?? {};
      const iosPlurals = iosFile.plurals ?? {};

      for (const key of allMacKeys) {
        if (!macStrings[key] && typeof iosStrings[key] === 'string' && iosStrings[key].length > 0) {
          macStrings[key] = iosStrings[key];
          seededCount += 1;
        }
        if (Object.hasOwn(plurals, key) && !macPlurals[key] && iosPlurals[key]) {
          macPlurals[key] = iosPlurals[key];
          seededCount += 1;
        }
      }
    }

    // Keep the argument positions in the translation source so the SwiftPM
    // renderer can use it directly in a clean, offline build.
    for (const [key, translation] of Object.entries(macStrings)) {
      const english = englishOverride('MacOSCleanerAppKit', key) ?? englishOverride('MacOSCleanerCore', key) ?? key;
      macStrings[key] = positionalize(english, translation);
    }
    for (const [key, forms] of Object.entries(macPlurals)) {
      if (!Object.hasOwn(plurals, key)) continue;
      for (const [category, translation] of Object.entries(forms)) {
        forms[category] = positionalize(plurals[key][category] ?? plurals[key].other, translation);
      }
    }

    const sortedStrings = Object.fromEntries(
      Object.entries(macStrings)
        .filter(([key, value]) => !Object.hasOwn(literals, key) || value !== key)
        .sort(([a], [b]) => a.localeCompare(b)),
    );
    const sortedPlurals = Object.fromEntries(
      Object.entries(macPlurals).sort(([a], [b]) => a.localeCompare(b)),
    );

    const nextFile = { strings: sortedStrings };
    if (Object.keys(sortedPlurals).length > 0) {
      nextFile.plurals = sortedPlurals;
    }

    const outPath = join(TRANSLATIONS_DIR, `${language}.json`);
    const nextJSON = JSON.stringify(nextFile, null, 2) + '\n';
    const prevJSON = existsSync(outPath) ? readFileSync(outPath, 'utf8') : null;
    if (prevJSON !== nextJSON || seededCount > 0) {
      writeFileSync(outPath, nextJSON);
    }

    byLanguage.set(language, {
      strings: macStrings,
      plurals: sortedPlurals,
    });
  }

  return byLanguage;
}

function stringUnit(value, state = 'translated') {
  return { stringUnit: { state, value } };
}

function buildInfoPlistCatalog(infoPlistItems, translations) {
  const existing = readJSON(INFO_PLIST_CATALOG_PATH, { sourceLanguage: 'en', strings: {}, version: '1.0' });
  const existingStrings = existing.strings ?? {};
  const strings = {};

  // Keep CFBundleDisplayName as literal brand name across all 21 languages.
  const displayNameLocalizations = {};
  for (const language of LANGUAGES) {
    displayNameLocalizations[language] = stringUnit('Tidybyte');
  }
  strings.CFBundleDisplayName = {
    comment: existingStrings.CFBundleDisplayName?.comment ?? 'CFBundleDisplayName. Kept as the brand name in every language.',
    extractionState: 'manual',
    localizations: displayNameLocalizations,
  };

  for (const item of infoPlistItems) {
    const existingEntry = existingStrings[item.key];
    const existingEn = existingEntry?.localizations?.en?.stringUnit?.value;
    const englishUnchanged = existingEn === item.english;
    const localizations = {
      en: stringUnit(item.english),
    };

    for (const language of LANGUAGES) {
      if (language === 'en') continue;
      const translation = translations.get(language)?.strings?.[item.english];
      const existingLang = englishUnchanged ? existingEntry?.localizations?.[language] : null;
      if (typeof translation === 'string' && translation.length > 0) {
        localizations[language] = stringUnit(translation);
      } else if (existingLang?.stringUnit?.state === 'translated' && existingLang.stringUnit.value) {
        localizations[language] = stringUnit(existingLang.stringUnit.value);
      } else {
        localizations[language] = stringUnit(item.english, 'needs_review');
      }
    }

    strings[item.key] = {
      comment: existingEntry?.comment ?? `${item.key} — macOS permission prompt.`,
      extractionState: 'manual',
      localizations,
    };
  }

  mkdirSync(dirname(INFO_PLIST_CATALOG_PATH), { recursive: true });
  writeFileSync(
    INFO_PLIST_CATALOG_PATH,
    JSON.stringify({ sourceLanguage: 'en', strings, version: '1.0' }, null, 2) + '\n',
  );
  console.log(`InfoPlist catalog written: ${Object.keys(strings).length} keys`);
}

function main() {
  const foundPath = join(HERE, 'strings.found.json');
  if (!existsSync(foundPath)) execFileSync(process.execPath, [join(HERE, 'extract.mjs')], { stdio: 'inherit' });
  const found = JSON.parse(readFileSync(foundPath, 'utf8'));
  const entries = JSON.parse(readFileSync(ENTRIES_PATH, 'utf8'));
  const plurals = JSON.parse(readFileSync(join(TRANSLATIONS_DIR, '_plural-keys.json'), 'utf8'));
  const infoPlist = found.infoPlist?.length ? found.infoPlist : readInfoPlistDescriptions();
  const core = new Set(found.coreKeys);
  const appKit = new Set(found.appKitKeys);
  for (const key of Object.keys(plurals)) {
    if (!core.has(key)) appKit.add(key);
  }
  for (const [target, live] of [['MacOSCleanerCore', core], ['MacOSCleanerAppKit', appKit]]) {
    const previous = entries[target];
    if (!prune) for (const key of Object.keys(previous)) live.add(key);
    entries[target] = Object.fromEntries([...live].sort().map(key => [key, previous[key] ?? {}]));
  }
  const keys = new Set([...core, ...appKit, ...infoPlist.map(item => item.english)]);
  const translations = loadAndSeedTranslations(keys, entries, plurals);
  writeFileSync(ENTRIES_PATH, JSON.stringify(entries, null, 2) + '\n');
  buildInfoPlistCatalog(infoPlist, translations);
}

main();
