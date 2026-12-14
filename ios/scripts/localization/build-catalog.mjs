#!/usr/bin/env node
/**
 * Builds `Localizable.xcstrings` from three inputs:
 *
 * 1. The live app and widget keys in catalog-keys.json, refreshed from the compiler
 *    and the Swift source scanner.
 * 2. Per-language translations and plural forms in translations/.
 *
 * Run: node scripts/localization/build-catalog.mjs
 *
 * Deterministic and idempotent: running it twice produces the same file, and
 * re-running after adding a string only adds that string. It never invents a
 * translation — a key with no translation for a language is written with the
 * English text and marked `needs_review`, which Xcode surfaces as untranslated
 * so it cannot ship silently.
 */

import { readFileSync, writeFileSync, renameSync, rmSync, mkdirSync, existsSync, realpathSync } from 'node:fs';
import { join, dirname, basename, relative } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { randomUUID } from 'node:crypto';
import { LANGUAGES, pluralCategories } from './plural-categories.mjs';
import { positionalize } from './format-placeholders.mjs';

const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..', '..');
const CATALOG_KEYS = join(ROOT, 'scripts/localization/catalog-keys.json');
const CATALOG_PATH = join(ROOT, 'Tidybyte/Resources/Localizable.xcstrings');
const APP_SHORTCUTS_CATALOG_PATH = 'Tidybyte/Resources/AppShortcuts.xcstrings';
const TRANSLATIONS_DIR = join(ROOT, 'scripts/localization/translations');

/**
 * Plural categories each language actually uses, per CLDR.
 *
 * Derived from ICU — see `plural-categories.mjs` for why the hand-written table
 * this replaced was a trap: it was duplicated in `check.mjs`, so both the
 * builder and the validator were wrong in the same way and no gate could catch
 * a missing category.
 */
const PLURAL_CATEGORIES = pluralCategories();

function readRequired(path) {
  const text = readFileSync(path, 'utf8');
  try {
    return JSON.parse(text);
  } catch (error) {
    throw new Error(`${relative(ROOT, path)} is not valid JSON: ${error.message}`);
  }
}

/**
 * The translations file for one language.
 *
 * A file that is absent is normal (a language not started yet) and yields `{}`.
 * A file that is present but does not parse is fatal: swallowing it produced
 * exactly the same `{}`, so a trailing comma in `translations/ml.json` rewrote
 * all 500-odd keys for Malayalam as `needs_review` and looked like a language
 * nobody had translated. `check.mjs` cannot see the difference either, because
 * the catalog it reads was already built wrong.
 */
function translationFile(language) {
  const path = join(TRANSLATIONS_DIR, `${language}.json`);
  return existsSync(path) ? readRequired(path) : {};
}

// A sparse overlay is valid only for explicitly related regional variants.
export const REGIONAL_BASE = Object.freeze({ 'en-AU': 'en', 'en-CA': 'en', 'en-GB': 'en', 'fr-CA': 'fr' });

function loadTranslations() {
  const byLanguage = new Map();
  for (const language of LANGUAGES) {
    if (language === 'en') continue;
    const file = translationFile(language);
    const parent = existsSync(join(TRANSLATIONS_DIR, `${language}.json`)) ? REGIONAL_BASE[language] : undefined;
    const base = parent && parent !== 'en' ? translationFile(parent) : {};
    const plurals = { ...base.plurals };
    for (const [key, forms] of Object.entries(file.plurals ?? {})) {
      plurals[key] = { ...plurals[key], ...forms };
    }
    byLanguage.set(language, {
      strings: { ...base.strings, ...file.strings },
      plurals,
      inheritEnglish: parent === 'en',
    });
  }
  return byLanguage;
}

/**
 * The English `one`/`other` forms for every counted string.
 *
 * Authored by hand rather than derived: English plural rules are trivial but
 * the *word* changes ("1 item" / "2 items", "1 photo" / "2 photos"), and the
 * per-language files are translated against these exact pairs.
 */
function loadPlurals() {
  return readRequired(join(TRANSLATIONS_DIR, '_plural-keys.json'));
}

// Preserve mtimes on unchanged builds. A reader can only observe a complete catalog.
function writeIfChanged(path, contents) {
  const staging = process.env.CATALOG_STAGING_DIR;
  if (staging) mkdirSync(staging, { recursive: true });
  if (existsSync(path) && readFileSync(path, 'utf8') === contents) return;
  const temporary = staging ? join(staging, basename(path) + '.tmp') : join(dirname(path), '.' + randomUUID() + '.tmp');
  try {
    writeFileSync(temporary, contents);
    renameSync(temporary, path);
  } finally {
    rmSync(temporary, { force: true });
  }
}

function stringUnit(value, state = 'translated') {
  return { stringUnit: { state, value } };
}

/**
 * Builds one key's `localizations` object.
 *
 * `plural` carries the base English `one`/`other` forms when the key is a
 * counted string; without it a key is a plain string in every language.
 */
function localizationsFor(key, pluralForms, translations) {
  const localizations = {};

  const englishPlural = pluralForms?.[key];
  const isPlural = Boolean(englishPlural);

  for (const language of LANGUAGES) {
    if (language === 'en') {
      if (isPlural) {
        const categories = {};
        for (const category of PLURAL_CATEGORIES.en) {
          // `one` and `other` are the two English needs; any other required
          // category falls back to `other`.
          const value = englishPlural[category] ?? englishPlural.other;
          if (value) categories[category] = stringUnit(value);
        }
        localizations.en = { variations: { plural: categories } };
      } else {
        localizations.en = stringUnit(key);
      }
      continue;
    }

    const translation = translations.get(language) ?? { strings: {}, plurals: {} };

    if (isPlural) {
      const forms = translation.plurals?.[key];
      const categories = {};
      for (const category of PLURAL_CATEGORIES[language]) {
        const value = forms?.[category] ?? (translation.inheritEnglish ? englishPlural[category] ?? englishPlural.other : undefined);
        if (value) {
          // Positionalize against the matching English category, so a
          // reordered plural form is pinned to the right arguments too.
          const englishForm = englishPlural[category] ?? englishPlural.other ?? key;
          categories[category] = stringUnit(positionalize(englishForm, value));
        }
      }
      if (Object.keys(categories).length > 0) {
        localizations[language] = { variations: { plural: categories } };
        continue;
      }
      // No plural forms supplied yet: fall through so the key still resolves
      // (to English) instead of disappearing from the catalog.
    }

    const translated = translation.strings?.[key] ?? (translation.inheritEnglish ? key : undefined);
    if (typeof translated === 'string' && translated.length > 0) {
      localizations[language] = isPlural
        ? { variations: { plural: { other: stringUnit(positionalize(key, translated)) } } }
        : stringUnit(positionalize(key, translated));
    } else if (!localizations[language]) {
      // Present but untranslated: Xcode shows this as a language needing work
      // instead of silently dropping the key.
      localizations[language] = stringUnit(key, 'needs_review');
    }
  }

  return localizations;
}

/**
 * Writes `AppShortcuts.xcstrings` — the catalog Siri phrases resolve through.
 *
 * This is a separate file from `Localizable.xcstrings`, and that separation is
 * the whole point. App Intents looks phrases up in a table named `AppShortcuts`,
 * which the compiler emits into `ExtractedAppShortcutsMetadata.stringsdata`.
 * Keys written into the app catalog instead are never looked up: the catalog
 * then reports 100% coverage for strings nothing can reach, and Siri speaks
 * English in every language. That is not hypothetical — it is the bug this
 * function exists to prevent.
 *
 * The shape is a `stringSet`, not a `stringUnit`. Each key carries a `values`
 * array holding every phrase for that shortcut, with the key itself repeated as
 * the first element. Those alternates are additional utterances Siri matches,
 * not separate keys, so a language with a missing alternate loses a way to
 * trigger the shortcut rather than breaking the lookup.
 *
 * `en` comes from the same file as the translations, and `extract.mjs` checks it
 * against the Swift source, so the Swift file stays the source of truth.
 */
function buildAppShortcutsCatalog() {
  const source = readRequired(join(TRANSLATIONS_DIR, '_app-shortcuts.json'));
  const english = source.en ?? {};
  const keys = Object.keys(english).filter((key) => !key.startsWith('_'));
  const strings = {};

  for (const key of keys) {
    const englishPhrases = english[key];
    const localizations = {
      en: { stringSet: { state: 'translated', values: englishPhrases } },
    };

    for (const language of LANGUAGES) {
      if (language === 'en') continue;
      const phrases = source[language]?.[key];
      if (Array.isArray(phrases) && phrases.length === englishPhrases.length) {
        localizations[language] = { stringSet: { state: 'translated', values: phrases } };
      } else {
        // Fall back to the English set rather than dropping the language, so
        // the key still resolves. `state: 'needs_review'` is what makes Xcode
        // and `check.mjs` show it as outstanding work.
        localizations[language] = { stringSet: { state: 'needs_review', values: englishPhrases } };
      }
    }

    strings[key] = { extractionState: 'extracted_with_value', localizations };
  }

  return { sourceLanguage: 'en', strings, version: '1.0' };
}

/** Build from tracked inputs, even when an older generated catalog exists. */
export function generateCatalogs({ refreshKeys = false } = {}) {
  const plurals = loadPlurals();
  let liveKeys;
  if (refreshKeys) {
    // Only refresh.sh requests pruning, after a successful app + widget build
    // and xcstringstool sync. Other Xcode tables can contain Siri phrase keys.
    const synced = readRequired(CATALOG_PATH).strings;
    const { keys } = readRequired(join(ROOT, 'scripts/localization/strings.xcode.json'));
    const found = readRequired(join(ROOT, 'scripts/localization/strings.found.json'));
    const compiler = keys.filter((key) => key.trim() && Object.hasOwn(synced, key));
    liveKeys = [...new Set([...compiler, ...found.keys.map(({ key }) => key), ...Object.keys(plurals)])].sort();
  } else {
    liveKeys = readRequired(CATALOG_KEYS);
  }
  const translations = loadTranslations();
  const strings = {};
  for (const key of liveKeys) {
    strings[key] = { localizations: localizationsFor(key, plurals, translations) };
  }
  const catalog = { sourceLanguage: 'en', strings, version: '1.0' };
  const shortcuts = buildAppShortcutsCatalog();
  writeIfChanged(join(ROOT, APP_SHORTCUTS_CATALOG_PATH), JSON.stringify(shortcuts, null, 2) + '\n');
  writeIfChanged(CATALOG_PATH, JSON.stringify(catalog, null, 2) + '\n');
  if (refreshKeys) writeIfChanged(CATALOG_KEYS, JSON.stringify(liveKeys, null, 2) + '\n');
  return { app: catalog, shortcuts };
}

// Node resolves symlinks when loading modules, including the /var alias on macOS.
if (import.meta.main ?? (process.argv[1] && import.meta.resolve(pathToFileURL(process.argv[1]).href) === import.meta.url)) {
  const { app, shortcuts } = generateCatalogs({ refreshKeys: process.argv.includes('--refresh-keys') });
  if (process.argv.includes('--project')) {
    writeIfChanged(join(ROOT, 'scripts/localization/.xcode-node.xcfilelist'), process.execPath + '\n');
    const inputs = [
      'build-catalog.mjs', 'format-placeholders.mjs', 'plural-categories.mjs', 'catalog-keys.json',
      'translations/_plural-keys.json', 'translations/_app-shortcuts.json',
      ...LANGUAGES.filter((lang) => lang !== 'en').map((lang) => `translations/${lang}.json`),
    ].map((name) => join(ROOT, 'scripts/localization', name)).filter(existsSync);
    const paths = new Set(inputs.flatMap((path) => [path, realpathSync(path)]));
    writeIfChanged(join(ROOT, 'scripts/localization/.catalog-inputs.xcfilelist'), [...paths].join('\n') + '\n');
  }
  console.log(`Catalogs ready with ${Object.keys(app.strings).length} app keys and ${Object.keys(shortcuts.strings).length} Siri phrases.`);
}
