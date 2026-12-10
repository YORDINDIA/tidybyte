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
function loadAndSeedTranslations(allMacKeys, entries, plurals, prompts, previous) {
  mkdirSync(TRANSLATIONS_DIR, { recursive: true });
  const literals = Object.fromEntries((entries.literalKeys ?? []).map(key => [key, key]));
  function englishOverride(target, key) {
    const entry = entries[target][key];
    const metadata = typeof entry === 'string' ? entries.entryTemplates[entry] : entry;
    return metadata?.english?.value;
  }

  function normalized(key, value) {
    return positionalize(englishOverride('MacOSCleanerAppKit', key) ?? englishOverride('MacOSCleanerCore', key) ?? key, value);
  }

  const grouped = new Map();
  for (const name of ['_scan-findings.json', '_media-cleanup.json', '_monitor.json', '_review.json', '_release-safety.json']) {
    const path = join(TRANSLATIONS_DIR, name);
    const group = JSON.parse(readFileSync(path, 'utf8'));
    let changed = false;
    for (const [key, values] of Object.entries(group)) {
      if (grouped.has(key)) throw new Error(`Repeated translation key in ${name}: ${key}`);
      grouped.set(key, values);
      for (const [language, value] of Object.entries(values)) {
        const text = normalized(key, value);
        if (text !== value) {
          values[language] = text;
          changed = true;
        }
      }
    }
    if (changed) writeFileSync(path, JSON.stringify(group, null, 2) + '\n');
  }

  for (const language of LANGUAGES) {
    if (language === 'en') continue;
    const macFile = translationFile(TRANSLATIONS_DIR, language);
    const macStrings = { ...literals, ...macFile.infoPlist, ...macFile.strings };
    const macPlurals = { ...(macFile.plurals ?? {}) };

    let seededCount = 0;
    const iosPath = join(IOS_TRANSLATIONS_DIR, `${language}.json`);
    if (existsSync(iosPath)) {
      const iosFile = readJSON(iosPath, {});
      const iosStrings = iosFile.strings ?? {};
      const iosPlurals = iosFile.plurals ?? {};

      for (const key of allMacKeys) {
        const macTranslation = macStrings[key] ?? grouped.get(key)?.[language];
        if (!macTranslation && typeof iosStrings[key] === 'string' && iosStrings[key].length > 0) {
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
      macStrings[key] = normalized(key, translation);
    }
    for (const [key, forms] of Object.entries(macPlurals)) {
      if (!Object.hasOwn(plurals, key)) continue;
      for (const [category, translation] of Object.entries(forms)) {
        forms[category] = positionalize(plurals[key][category] ?? plurals[key].other, translation);
      }
    }

    // Permission approvals are keyed by the exact English text. A refreshed
    // Xcode catalog can supply a missing approval for that same prompt only.
    const approved = {};
    for (const { key, english } of prompts) {
      const localizations = previous[key]?.localizations;
      const prior = localizations?.en?.stringUnit?.value === english ? localizations[language]?.stringUnit : null;
      const translation = macStrings[english] || macFile.infoPlist?.[english] || grouped.get(english)?.[language];
      if (typeof translation === 'string' && translation.length > 0) {
        approved[english] = translation;
      } else if (prior?.state === 'translated' && prior.value) {
        approved[english] = prior.value;
      }
    }

    const sortedStrings = Object.fromEntries(
      Object.entries(macStrings)
        .filter(([key, value]) => !Object.hasOwn(approved, key) && (!Object.hasOwn(literals, key) || value !== key))
        .sort(([a], [b]) => a.localeCompare(b)),
    );
    const sortedPlurals = Object.fromEntries(
      Object.entries(macPlurals).sort(([a], [b]) => a.localeCompare(b)),
    );

    const nextFile = { strings: sortedStrings };
    if (Object.keys(approved).length) nextFile.infoPlist = approved;
    if (Object.keys(sortedPlurals).length > 0) {
      nextFile.plurals = sortedPlurals;
    }

    const outPath = join(TRANSLATIONS_DIR, `${language}.json`);
    const nextJSON = JSON.stringify(nextFile, null, 2) + '\n';
    const prevJSON = existsSync(outPath) ? readFileSync(outPath, 'utf8') : null;
    if (prevJSON !== nextJSON || seededCount > 0) {
      writeFileSync(outPath, nextJSON);
    }
  }
}

function infoPlistEntries(prompts, previous, entries) {
  function metadata(key, english, comment) {
    return [key, { english, comment: previous[key]?.comment ?? entries[key]?.comment ?? comment }];
  }
  return Object.fromEntries([
    metadata('CFBundleDisplayName', 'Tidybyte', 'CFBundleDisplayName. Kept as the brand name in every language.'),
    ...prompts.map(({ key, english }) => metadata(key, english, `${key} — macOS permission prompt.`)),
  ]);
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
  const previous = readJSON(INFO_PLIST_CATALOG_PATH, {})?.strings ?? {};
  loadAndSeedTranslations(keys, entries, plurals, infoPlist, previous);
  entries.InfoPlist = infoPlistEntries(infoPlist, previous, entries.InfoPlist ?? {});
  writeFileSync(ENTRIES_PATH, JSON.stringify(entries, null, 2) + '\n');
  execFileSync('python3', [join(HERE, 'render-catalog.py'), 'InfoPlist', INFO_PLIST_CATALOG_PATH]);
  console.log(`InfoPlist catalog written: ${Object.keys(entries.InfoPlist).length} keys`);
}

main();
