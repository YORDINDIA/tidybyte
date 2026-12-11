import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { copyFileSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { test } from 'node:test';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { LANGUAGES } from './plural-categories.mjs';
import { generateCatalogs, REGIONAL_BASE } from './build-catalog.mjs';

function fixture(t, files) {
  const root = mkdtempSync(join(tmpdir(), 'localization history '));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const scripts = join(root, 'scripts/localization');
  const resources = join(root, 'Tidybyte/Resources');
  mkdirSync(join(scripts, 'translations'), { recursive: true });
  mkdirSync(resources, { recursive: true });
  for (const file of files) copyFileSync(new URL(file, import.meta.url), join(scripts, file));
  return { root, scripts, resources };
}

function run(command, args, options = {}) {
  const result = spawnSync(command, args, { encoding: 'utf8', ...options });
  assert.ifError(result.error);
  return result;
}

const read = (path) => JSON.parse(readFileSync(path, 'utf8'));
const write = (path, data) => writeFileSync(path, JSON.stringify(data));
const builder = ['build-catalog.mjs', 'plural-categories.mjs', 'format-placeholders.mjs'];

test('the catalog commands run through a directory alias and stay idle when imported', t => {
  const { root, scripts, resources } = fixture(t, [...builder, 'extract.mjs']);
  const alias = join(root, 'alias');
  symlinkSync(scripts, alias, 'dir');
  mkdirSync(join(root, 'TidybyteWidget'));
  write(join(scripts, 'catalog-keys.json'), ['Photo']);
  write(join(scripts, 'translations/_plural-keys.json'), {});
  write(join(scripts, 'translations/_app-shortcuts.json'), { en: {} });
  writeFileSync(join(root, 'Tidybyte', 'Photo.swift'), 'Text("Photo")');

  for (const script of ['build-catalog.mjs', 'extract.mjs']) {
    const path = join(alias, script);
    const source = `await import(${JSON.stringify(pathToFileURL(path).href)})`;
    for (const args of [[], [join(alias, 'missing-file')], [join(scripts, 'plural-categories.mjs')]]) {
      const imported = run(process.execPath, ['--input-type=module', '-e', source, ...args]);
      assert.equal(imported.status, 0, imported.stderr);
      assert.equal(imported.stdout, '');
    }
    const direct = run(process.execPath, [path]);
    assert.equal(direct.status, 0, direct.stderr);
    if (script === 'build-catalog.mjs') {
      assert.ok(read(join(resources, 'Localizable.xcstrings')).strings.Photo.localizations.hi);
    } else {
      assert.deepEqual(read(join(scripts, 'strings.found.json')).keys.map(row => row.key), ['Photo']);
    }
  }
});

test('a missing dictionary offers English for review; a corrupt dictionary preserves the published catalogs', t => {
  const { scripts, resources } = fixture(t, builder);
  const build = () => run(process.execPath, [join(scripts, builder[0])]);
  const appPath = join(resources, 'Localizable.xcstrings');
  const siriPath = join(resources, 'AppShortcuts.xcstrings');
  const key = 'Photo';
  write(appPath, { sourceLanguage: 'en', strings: { [key]: {} }, version: '1.0' });
  write(join(scripts, 'catalog-keys.json'), [key]);
  write(join(scripts, 'translations/_plural-keys.json'), {});
  write(join(scripts, 'translations/_app-shortcuts.json'), { en: {} });
  for (const language of LANGUAGES.filter(code => code !== 'en')) {
    const path = join(scripts, 'translations', language + '.json');
    const initial = build();
    assert.equal(initial.status, 0, initial.stderr);
    const unit = () => read(appPath).strings[key].localizations[language].stringUnit;
    assert.deepEqual(unit(), { state: 'needs_review', value: key });
    write(path, { strings: { [key]: language + ' ✓' } });
    const translated = build();
    assert.equal(translated.status, 0, translated.stderr);
    assert.deepEqual(unit(), { state: 'translated', value: language + ' ✓' });
    const before = [appPath, siriPath].map(file => readFileSync(file, 'utf8'));
    writeFileSync(path, '{"strings":{},}');
    const corrupt = build();
    assert.notEqual(corrupt.status, 0, language);
    assert.ok(corrupt.stderr.includes(language + '.json'), corrupt.stderr);
    assert.deepEqual([appPath, siriPath].map(file => readFileSync(file, 'utf8')), before);
    rmSync(path);
  }
});

test('editing each English listing section regenerates precisely its shipped field', t => {
  const { root, scripts } = fixture(t, ['make-listings.mjs', 'app-store-locales.mjs']);
  const output = join(root, 'docs/appstore/listings.json');
  mkdirSync(dirname(output), { recursive: true });
  const headings = {
    promotionalText: '2. Promotional Text', description: '3. Description',
    keywords: '4. Keywords', whatsNew: "12. What's New",
  };
  const values = Object.fromEntries(Object.keys(headings).map(field => [field, field + ' original']));
  for (const changed of [null, ...Object.keys(headings)]) {
    if (changed) values[changed] = changed + ' changed';
    const sections = Object.entries(headings).map(([field, heading]) =>
      ['## ' + heading, '```', values[field], '```', '```', 'unused alternative', '```'].join('\n'));
    writeFileSync(join(root, 'docs/APP_STORE_LISTING.md'), sections.join('\n\n'));
    const result = run(process.execPath, [join(scripts, 'make-listings.mjs')]);
    assert.equal(result.status, 0, result.stderr);
    const { en } = read(output);
    assert.deepEqual(Object.fromEntries(Object.keys(values).map(field => [field, en[field]])), values);
  }
});

test('translations distinguish discard from cancel and use the reviewed term across scan summaries', () => {
  const shipped = LANGUAGES.filter(code => code !== 'en');
  const { app } = generateCatalogs();
  for (const language of shipped) {
    const { strings } = read(new URL('translations/' + language + '.json', import.meta.url));
    if (Object.hasOwn(REGIONAL_BASE, language)) {
      for (const key of ['Discard', 'Cancel']) {
        const unit = app.strings[key].localizations[language].stringUnit;
        assert.equal(unit.state, 'translated', language + ': ' + key);
        strings[key] = unit.value;
      }
    }
    const collator = new Intl.Collator(language, { sensitivity: 'base', ignorePunctuation: true });
    assert.ok(strings.Discard && strings.Cancel, language);
    assert.notEqual(collator.compare(strings.Discard, strings.Cancel), 0, language);
    if (['it', 'mr', 'pt-BR'].includes(language)) {
      const label = strings['Last scan: %@'].split(':')[0];
      for (const key of ['Last scan, %@: %@ to review.', 'Last scan, %@: %@ to review in selected photos.']) {
        assert.equal(strings[key].split(',')[0], label, language);
      }
    }
  }
});

test('recovery instructions name the same Full Access setting and Photos app throughout', () => {
  // These spellings were reviewed for the two Photos recovery screens in PR #11.
  // In Malayalam the app noun takes a locative ending in the explanatory sentence.
  const photoNames = {
    bn: 'ফটো অ্যাপ', gu: 'ફોટા ઍપ', he: 'אפליקציית התמונות', hi: 'फ़ोटो ऐप',
    kn: 'ಫೋಟೋಗಳು ಆ್ಯಪ್', ml: 'ഫോട്ടോകൾ ആപ്പ', mr: 'फोटो ॲप', pa: 'ਫ਼ੋਟੋਜ਼ ਐਪ',
  };
  const keys = read(new URL('catalog-keys.json', import.meta.url));
  const accessKeys = keys.filter(key => key !== 'Full Access' && key.includes('Full Access'));
  const photoKeys = keys.filter(key => key.includes('the Photos app'));
  assert.ok(accessKeys.length > 0 && photoKeys.length > 0);
  for (const code of ['es', 'kn', 'mr', 'pa', 'zh-Hans']) {
    const { strings } = read(new URL('translations/' + code + '.json', import.meta.url));
    const label = strings['Full Access'].toLocaleLowerCase(code);
    for (const key of accessKeys) {
      assert.ok(strings[key]?.toLocaleLowerCase(code).includes(label), code + ': ' + key);
    }
  }
  for (const [code, name] of Object.entries(photoNames)) {
    const { strings } = read(new URL('translations/' + code + '.json', import.meta.url));
    for (const key of photoKeys) {
      assert.ok(strings[key]?.replace(/\p{Quotation_Mark}/gu, '').includes(name), code + ': ' + key);
    }
  }
});

test('Canadian French uses one Photos album name across all recovery instructions', () => {
  const { app } = generateCatalogs();
  const keys = Object.keys(app.strings).filter(key => key.includes('Recently Deleted'));
  assert.ok(keys.length >= 10);
  for (const key of keys) {
    const unit = app.strings[key].localizations['fr-CA'].stringUnit;
    assert.equal(unit.state, 'translated', key);
    assert.ok(unit.value.includes('Suppressions récentes'), key);
  }
  assert.equal(app.strings['Kept: favorite'].localizations['fr-CA'].stringUnit.value, 'Conservée : déjà dans les favoris');
});

test('counted deletion and scan messages select the reviewed noun and verb for each count', () => {
  const dict = code => read(new URL('translations/' + code + '.json', import.meta.url));
  const gu = dict('gu').plurals;
  const hi = dict('hi').plurals;
  const pt = dict('pt-BR');
  for (const count of [0, 1, 2, 5, 11, 101, 1000]) {
    const form = code => new Intl.PluralRules(code).select(count);
    const guPhoto = gu['%lld photos'][form('gu')];
    assert.ok(gu['Failed to delete %lld photo: %@'][form('gu')].startsWith(guPhoto + ' '));
    assert.ok(hi['%lld group found'][form('hi')].endsWith(form('hi') === 'one' ? ' मिला' : ' मिले'));
    if (count === 1) {
      assert.equal(pt.plurals['Delete %lld Items'][form('pt-BR')].replace('%lld', '1'), pt.strings['Delete 1 Item']);
    }
  }
});

test('renamed code-built plurals match their Swift lookups in every dictionary', async () => {
  const { scanFile } = await import('./extract.mjs');
  const app = fileURLToPath(new URL('../../Tidybyte/', import.meta.url));
  const live = new Set(readdirSync(app, { recursive: true }).filter(path => path.endsWith('.swift'))
    .flatMap(path => scanFile(join(app, path)).map(entry => entry.key)));
  const keys = ['%lld burst group', '%lld burst groups', '%lld group', '%lld groups',
    '%lld group found', '%lld groups found', 'Failed to delete %lld photo', 'Failed to delete %lld photo: %@'];
  const definitions = read(new URL('translations/_plural-keys.json', import.meta.url));
  for (const key of keys) assert.equal(Object.hasOwn(definitions, key), live.has(key), key);
  const { app: catalog } = generateCatalogs();
  for (const code of LANGUAGES.filter(code => code !== 'en')) {
    const { plurals } = read(new URL('translations/' + code + '.json', import.meta.url));
    for (const key of keys) {
      const path = code + ': ' + key;
      if (Object.hasOwn(REGIONAL_BASE, code)) {
        const forms = catalog.strings[key]?.localizations[code]?.variations?.plural;
        assert.equal(Boolean(forms), live.has(key), path);
        if (forms) assert.ok(Object.values(forms).every(form => form.stringUnit.state === 'translated'), path);
      } else {
        assert.equal(Object.hasOwn(plurals, key), live.has(key), path);
      }
    }
  }
});
