import { test } from 'node:test';
import assert from 'node:assert/strict';
import { copyFileSync, mkdtempSync, mkdirSync, readFileSync, rmSync, statSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';

test('catalog reconstructs after deletion and follows every tracked input on subsequent builds', async (t) => {
  const root = mkdtempSync(join(tmpdir(), 'app catalog '));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const scripts = join(root, 'scripts/localization');
  const resources = join(root, 'Tidybyte/Resources');
  mkdirSync(join(scripts, 'translations'), { recursive: true });
  mkdirSync(resources, { recursive: true });
  for (const file of ['build-catalog.mjs', 'plural-categories.mjs', 'format-placeholders.mjs']) {
    copyFileSync(new URL(file, import.meta.url), join(scripts, file));
  }
  const write = (file, value) => writeFileSync(join(scripts, file), JSON.stringify(value));
  const path = join(resources, 'Localizable.xcstrings');
  const siriKey = 'Open ${applicationName}';
  const siriPath = join(resources, 'AppShortcuts.xcstrings');
  write('catalog-keys.json', ['%lld item', 'Scanner', 'Widget']);
  write('translations/_plural-keys.json', { '%lld item': { one: '%lld item', other: '%lld items' } });
  const { generateCatalogs } = await import(pathToFileURL(join(scripts, 'build-catalog.mjs')));
  for (const label of ['Affichage A', 'Affichage B']) {
    write('translations/_app-shortcuts.json', { en: { [siriKey]: [siriKey] }, fr: { [siriKey]: [label + ' ${applicationName}'] } });
    write('translations/fr.json', { strings: { Widget: label } });
    for (const previous of [undefined, 'invalid JSON', '{"strings":{"Obsolete":{}}}']) {
      if (previous === undefined) rmSync(path, { force: true });
      else writeFileSync(path, previous);
      rmSync(siriPath, { force: true });
      const { app: catalog, shortcuts } = generateCatalogs();
      assert.deepEqual(Object.keys(shortcuts.strings), [siriKey]);
      assert.deepEqual(shortcuts.strings[siriKey].localizations.fr.stringSet.values, [label + ' ${applicationName}']);
      assert.deepEqual(shortcuts, JSON.parse(readFileSync(siriPath)));
      assert.deepEqual(Object.keys(catalog.strings), ['%lld item', 'Scanner', 'Widget']);
      assert.equal(catalog.strings.Widget.localizations.fr.stringUnit.value, label);
      assert.deepEqual(JSON.parse(readFileSync(path)), catalog);
      const original = statSync(path);
      generateCatalogs();
      assert.equal(statSync(path).ino, original.ino);
      assert.equal(statSync(path).mtimeMs, original.mtimeMs);
    }
  }

  const synced = JSON.parse(readFileSync(path));
  synced.strings.NewWidget = {};
  writeFileSync(path, JSON.stringify(synced));
  write('strings.found.json', { keys: [{ key: 'Scanner' }] });
  write('strings.xcode.json', { keys: ['NewWidget', 'Scanner', 'SiriPhrase'] });
  assert.deepEqual(Object.keys(generateCatalogs({ refreshKeys: true }).app.strings), ['%lld item', 'NewWidget', 'Scanner']);
  assert.deepEqual(JSON.parse(readFileSync(join(scripts, 'catalog-keys.json'))), ['%lld item', 'NewWidget', 'Scanner']);
  rmSync(path);
  assert.deepEqual(Object.keys(generateCatalogs().app.strings), ['%lld item', 'NewWidget', 'Scanner']);
});
