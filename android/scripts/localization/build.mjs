#!/usr/bin/env node
/**
 * Generates Android string resources from the iOS String Catalog and the
 * Android-only `strings/<feature>.json` files.
 *
 * Run from `android/`: node scripts/localization/build.mjs [--check]
 *
 * `--check` writes nothing. It regenerates in memory and fails on drift from
 * the files on disk or on any validation error. See README.md.
 */

import { existsSync, readFileSync, readdirSync, rmSync, writeFileSync, mkdirSync } from 'node:fs';
import { dirname, join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  HEADER,
  LANGUAGES,
  LOCALES,
  androidArgumentCount,
  assignNames,
  convertTranslation,
  iosArgumentCount,
  iosToAndroid,
  isValidName,
  pluralCategoriesFor,
  renderLocalesConfig,
  renderResources,
  sameArguments,
} from './lib.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const ANDROID = join(HERE, '..', '..');
const CATALOG = join(ANDROID, '..', 'ios', 'Tidybyte', 'Resources', 'Localizable.xcstrings');
const RES = join(ANDROID, 'app', 'src', 'main', 'res');
const STRINGS_DIR = join(HERE, 'strings');
const NAMES_PATH = join(HERE, 'ios-names.json');
const IOS_SPECIFIC_PATH = join(HERE, 'ios-specific.json');
const PLURAL_ARGS_PATH = join(HERE, 'plural-args.json');
const FILTERS_PATH = join(HERE, 'locale-filters.txt');
const EN_OVERRIDES_PATH = join(HERE, 'en-overrides.json');
const TRANSLATION_OVERRIDES_PATH = join(HERE, 'translation-overrides.json');

/**
 * Catalog keys with iPhone wording; each must be listed in ios-specific.json.
 * Keys whose iOS concept a pattern cannot catch are listed there by hand.
 */
const IOS_SPECIFIC_PATTERN = new RegExp(
  [
    'iCloud', 'iPhone', 'iPad', 'iOS', 'Siri', 'App Store', 'Apple', 'Recently Deleted', 'Live Photo',
    'Photos app', 'from Photos', 'in Photos', 'Open Photos', 'Photos switch', 'Full Access', 'Limited Access',
    'Screen Time', '\\bRestricted\\b', 'Face ID', 'Touch ID', 'AirDrop', 'Shortcuts app', 'Control Center',
    'Lock Screen', 'Home Screen', 'Dynamic Island', 'Live Activit', 'Haptic Touch', '3D Touch', 'Shared Album',
    'HEIC', 'ProRAW', 'ProRes', '[Ll]ens (?:[Ss]mudge|analysis)', '[Ll]ocal AI', '[Uu]ser [Aa]lbum',
    '[Mm]ail account', 'Mail Account', 'local image', 'local analysis image',
  ].join('|'),
);

/** The design rules ban em dashes in English UI copy. */
const EM_DASH = '—';

const check = process.argv.includes('--check');
const errors = [];
const fail = (message) => errors.push(message);

function readJson(path, fallback) {
  if (!existsSync(path)) return fallback;
  return JSON.parse(readFileSync(path, 'utf8'));
}

/** An iOS localization as `{ value, plural }`; a plural value is `{ category: text }`. */
function iosForms(localization) {
  if (localization?.stringUnit) return { value: localization.stringUnit.value, plural: false };
  const plural = localization?.variations?.plural;
  if (!plural) return null;
  return {
    value: Object.fromEntries(Object.entries(plural).map(([category, unit]) => [category, unit.stringUnit.value])),
    plural: true,
  };
}

const sameList = (a, b) => a.length === b.length && a.every((item, index) => item === b[index]);

// ---------------------------------------------------------------- iOS catalog

const catalog = JSON.parse(readFileSync(CATALOG, 'utf8')).strings;
const catalogKeys = Object.keys(catalog);
const names = assignNames(catalogKeys, readJson(NAMES_PATH, {}));

// ios-specific.json: the keys that must never reach strings_ios.xml.
const iosSpecific = readJson(IOS_SPECIFIC_PATH, []);
const excluded = new Map(iosSpecific.map((entry) => [entry.ios, entry]));
for (const entry of iosSpecific) {
  if (!catalog[entry.ios]) fail(`ios-specific.json: ${JSON.stringify(entry.ios)} is not in the catalog`);
  else if (names[entry.ios] !== entry.name) {
    fail(`ios-specific.json: ${JSON.stringify(entry.ios)} has name ${entry.name}, ios-names.json says ${names[entry.ios]}`);
  }
}
for (const key of catalogKeys) {
  const english = iosForms(catalog[key].localizations?.en);
  const text = [key, ...(english?.plural ? Object.values(english.value) : [])].join('\n');
  if (IOS_SPECIFIC_PATTERN.test(text) && !excluded.has(key)) {
    fail(`${JSON.stringify(key)} has iOS wording; add it to ios-specific.json`);
  }
}

// plural-args.json must cover exactly the plural keys with 2 or more counts.
const pluralArgs = readJson(PLURAL_ARGS_PATH, {});
const multiCountKeys = catalogKeys.filter(
  (key) => iosForms(catalog[key].localizations?.en)?.plural && (key.match(/%(?:\d+\$)?lld/g) ?? []).length >= 2,
);
for (const key of multiCountKeys) {
  if (!(key in pluralArgs)) fail(`plural-args.json: missing ${JSON.stringify(key)} (which count is the quantity?)`);
}
for (const [key, index] of Object.entries(pluralArgs)) {
  const tokens = [...key.matchAll(/%(?:\d+\$)?(@|lld)/g)].map((match) => match[1]);
  if (!multiCountKeys.includes(key)) fail(`plural-args.json: ${JSON.stringify(key)} is not a plural key with 2+ counts`);
  else if (tokens[index - 1] !== 'lld') fail(`plural-args.json: argument ${index} of ${JSON.stringify(key)} is not a count`);
}

// en-overrides.json: Android English for a catalog key; translations stay.
const enOverrides = readJson(EN_OVERRIDES_PATH, {});
for (const key of Object.keys(enOverrides)) {
  const where = `en-overrides.json: ${JSON.stringify(key)}`;
  if (!catalog[key]) fail(`${where} is not in the catalog`);
  else if (excluded.has(key)) fail(`${where} is in ios-specific.json; use strings/platform.json`);
  else if (iosForms(catalog[key].localizations?.en)?.plural) fail(`${where} is a plural; overrides take plain strings only`);
}

// translation-overrides.json: a non-English translation of a catalog key, in Android format, keyed by iOS language.
const translationOverrides = readJson(TRANSLATION_OVERRIDES_PATH, {});
for (const [language, entries] of Object.entries(translationOverrides)) {
  if (!LANGUAGES.includes(language) || language === 'en') fail(`translation-overrides.json: ${language} is not a translated language`);
  for (const [key, value] of Object.entries(entries)) {
    const where = `translation-overrides.json [${language}] ${JSON.stringify(key)}`;
    if (!catalog[key]) fail(`${where} is not in the catalog`);
    else if (excluded.has(key)) fail(`${where} is in ios-specific.json; use strings/platform.json`);
    else if (iosForms(catalog[key].localizations?.en)?.plural) fail(`${where} is a plural; overrides take plain strings only`);
    else if (value.includes(EM_DASH)) fail(`${where} has an em dash`);
  }
}

/** files: relative path -> content */
const files = new Map();
const byLocale = new Map(LOCALES.map((locale) => [locale.ios, []]));
const counts = { strings: 0, plurals: 0, excluded: 0 };

for (const key of catalogKeys) {
  if (excluded.has(key)) {
    counts.excluded += 1;
    continue;
  }
  const localizations = catalog[key].localizations ?? {};
  const english = iosForms(localizations.en);
  if (!english) {
    fail(`${JSON.stringify(key)} has no English value`);
    continue;
  }
  counts[english.plural ? 'plurals' : 'strings'] += 1;
  try {
    const argumentCount = iosArgumentCount(english.plural ? english.value.other : english.value);
    const englishAndroid = english.plural
      ? Object.values(english.value).map((form) => iosToAndroid(form, argumentCount))
      : [iosToAndroid(english.value, argumentCount)];

    for (const { ios: language } of LOCALES) {
      const forms = iosForms(localizations[language]);
      if (!forms || forms.plural !== english.plural) {
        fail(`${JSON.stringify(key)} [${language}] is missing or has the wrong shape`);
        continue;
      }
      let value;
      if (english.plural) {
        const expected = pluralCategoriesFor(language);
        if (!sameList(Object.keys(forms.value), expected)) {
          fail(`${JSON.stringify(key)} [${language}] plural categories ${Object.keys(forms.value)} != CLDR ${expected}`);
          continue;
        }
        value = Object.fromEntries(
          expected.map((category) => [
            category,
            convertTranslation(english.value[category] ?? english.value.other, forms.value[category]),
          ]),
        );
      } else if (language === 'en' && key in enOverrides) {
        value = enOverrides[key];
        androidArgumentCount(value);
      } else if (translationOverrides[language]?.[key] !== undefined) {
        value = translationOverrides[language][key];
        androidArgumentCount(value);
      } else {
        value = convertTranslation(english.value, forms.value);
      }
      for (const form of typeof value === 'string' ? [value] : Object.values(value)) {
        if (!sameArguments(englishAndroid, form)) {
          fail(`${JSON.stringify(key)} [${language}] placeholders differ from English: ${JSON.stringify(form)}`);
        }
        if (language === 'en' && form.includes(EM_DASH)) {
          fail(`${names[key]} (${JSON.stringify(key)}): em dash in English; add it to en-overrides.json`);
        }
      }
      byLocale.get(language).push({ name: names[key], value });
    }
  } catch (error) {
    fail(`${JSON.stringify(key)}: ${error.message}`);
  }
}

for (const locale of LOCALES) {
  files.set(join(locale.folder, 'strings_ios.xml'), renderResources(byLocale.get(locale.ios)));
}

// ------------------------------------------------------- Android-only strings

const ENTRY_FIELDS = new Set(['quantity', 'translatable', 'draft', ...LANGUAGES]);
const jsonNames = new Map(); // name -> file
let drafts = 0;

const featureFiles = existsSync(STRINGS_DIR)
  ? readdirSync(STRINGS_DIR).filter((file) => file.endsWith('.json')).sort()
  : [];

for (const file of featureFiles) {
  const feature = file.slice(0, -'.json'.length);
  if (!/^[a-z][a-z0-9_]*$/.test(feature) || feature === 'ios') {
    fail(`strings/${file}: invalid feature name`);
    continue;
  }
  const entries = JSON.parse(readFileSync(join(STRINGS_DIR, file), 'utf8'));
  const perLocale = new Map(LOCALES.map((locale) => [locale.ios, []]));

  for (const [name, entry] of Object.entries(entries)) {
    const where = `strings/${file}: ${name}`;
    if (!isValidName(name)) fail(`${where}: invalid resource name`);
    if (feature !== 'app' && !name.startsWith(`${feature}_`)) fail(`${where}: name must start with ${feature}_`);
    if (jsonNames.has(name)) fail(`${where}: duplicate of ${jsonNames.get(name)}`);
    jsonNames.set(name, `strings/${file}`);
    const unknown = Object.keys(entry).filter((field) => !ENTRY_FIELDS.has(field));
    if (unknown.length) fail(`${where}: unknown fields ${unknown.join(', ')}`);
    if (entry.en === undefined) {
      fail(`${where}: no en value`);
      continue;
    }

    const translatable = entry.translatable !== false;
    const englishOnly = entry.draft === true || !translatable;
    if (entry.draft === true) drafts += 1;
    if (!translatable && LANGUAGES.some((language) => language !== 'en' && entry[language] !== undefined)) {
      fail(`${where}: translatable=false entries take only en`);
    }

    const missing = LANGUAGES.filter((language) => !englishOnly && entry[language] === undefined);
    if (missing.length) fail(`${where}: missing ${missing.join(', ')} (or mark it "draft": true)`);

    try {
      const englishForms = entry.quantity ? Object.values(entry.en) : [entry.en];
      englishForms.forEach(androidArgumentCount);
      for (const { ios: language } of LOCALES) {
        if (englishOnly && language !== 'en') continue;
        const value = entry[language];
        if (value === undefined) continue;
        if (entry.quantity) {
          const expected = pluralCategoriesFor(language);
          if (typeof value !== 'object' || !sameList(Object.keys(value), expected)) {
            fail(`${where} [${language}]: plural categories must be ${expected} in that order`);
            continue;
          }
        } else if (typeof value !== 'string') {
          fail(`${where} [${language}]: value must be a string`);
          continue;
        }
        for (const form of entry.quantity ? Object.values(value) : [value]) {
          androidArgumentCount(form);
          if (!sameArguments(englishForms, form)) fail(`${where} [${language}]: placeholders differ from en`);
          if (language === 'en' && form.includes(EM_DASH)) fail(`${where}: em dash in English`);
        }
        perLocale.get(language).push({ name, value, translatable, draft: entry.draft === true });
      }
    } catch (error) {
      fail(`${where}: ${error.message}`);
    }
  }

  for (const locale of LOCALES) {
    const items = perLocale.get(locale.ios);
    if (items.length) files.set(join(locale.folder, `strings_${feature}.xml`), renderResources(items));
  }
}

// Every rewritten iOS key needs its Android replacement, with the same arguments.
const platform = readJson(join(STRINGS_DIR, 'platform.json'), {});
for (const entry of iosSpecific) {
  if (entry.drop) continue;
  const where = `strings/platform.json: platform_${entry.name}`;
  const replacement = platform[`platform_${entry.name}`];
  const english = iosForms(catalog[entry.ios]?.localizations?.en);
  if (!replacement) {
    fail(`ios-specific.json: ${entry.name} is not dropped but strings/platform.json has no platform_${entry.name}`);
    continue;
  }
  if (!english || replacement.en === undefined) continue; // reported above
  if (Boolean(replacement.quantity) !== english.plural) {
    fail(`${where}: quantity must match the iOS key (${english.plural ? 'plural' : 'string'})`);
    continue;
  }
  try {
    const count = iosArgumentCount(english.plural ? english.value.other : english.value);
    const iosEnglish = (english.plural ? Object.values(english.value) : [english.value]).map((form) => iosToAndroid(form, count));
    for (const form of replacement.quantity ? Object.values(replacement.en) : [replacement.en]) {
      if (!sameArguments(iosEnglish, form)) fail(`${where}: placeholders differ from the iOS English`);
    }
  } catch (error) {
    fail(`${where}: ${error.message}`);
  }
}

// One namespace for every name.
const allNames = new Map();
for (const [key, name] of Object.entries(names)) {
  if (allNames.has(name)) fail(`duplicate name ${name} for ${JSON.stringify(key)}`);
  allNames.set(name, 'ios-names.json');
}
for (const [name, file] of jsonNames) {
  if (allNames.has(name)) fail(`${file}: ${name} is also in ${allNames.get(name)}`);
}

files.set(join('xml', 'locales_config.xml'), renderLocalesConfig());

const outputs = new Map([...files].map(([path, content]) => [join(RES, path), content]));
outputs.set(NAMES_PATH, `${JSON.stringify(names, null, 2)}\n`);
outputs.set(FILTERS_PATH, `${LOCALES.map((locale) => locale.filter).join('\n')}\n`);

// ---------------------------------------------------------------- disk state

if (existsSync(join(RES, 'values-he'))) fail('res/values-he exists; Hebrew goes in values-iw');

/** Generated strings_*.xml on disk that this run does not produce. */
const stale = existsSync(RES)
  ? readdirSync(RES)
      .filter((folder) => folder.startsWith('values'))
      .flatMap((folder) =>
        readdirSync(join(RES, folder))
          .filter((file) => /^strings_.*\.xml$/.test(file))
          .map((file) => join(RES, folder, file)),
      )
      .filter((path) => !outputs.has(path) && readFileSync(path, 'utf8').startsWith(HEADER))
  : [];

if (errors.length) {
  for (const message of errors) console.error(`FAIL: ${message}`);
  console.error(`\n${errors.length} error(s)`);
  process.exit(1);
}

const rel = (path) => relative(ANDROID, path);

if (check) {
  const drift = [...outputs]
    .filter(([path, content]) => !existsSync(path) || readFileSync(path, 'utf8') !== content)
    .map(([path]) => rel(path));
  drift.push(...stale.map((path) => `${rel(path)} (stale)`));
  if (drift.length) {
    for (const path of drift) console.error(`DRIFT: ${path}`);
    console.error(`\n${drift.length} file(s) differ. Run: node scripts/localization/build.mjs`);
    process.exit(1);
  }
} else {
  for (const [path, content] of outputs) {
    mkdirSync(dirname(path), { recursive: true });
    if (!existsSync(path) || readFileSync(path, 'utf8') !== content) writeFileSync(path, content);
  }
  for (const path of stale) rmSync(path);
}

console.log(
  `strings_ios.xml: ${counts.strings} strings, ${counts.plurals} plurals; ` +
    `${counts.excluded} iOS-specific keys excluded; ${LOCALES.length} locales; ` +
    `${jsonNames.size} Android-only entries (${drafts} draft)` +
    (check ? '; no drift' : ''),
);
