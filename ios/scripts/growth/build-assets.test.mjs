import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { copyFileSync, mkdirSync, mkdtempSync, readFileSync, rmSync, statSync, utimesSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { LANGUAGES as APP_LANGUAGES } from '../localization/plural-categories.mjs';
import { LOCALE_BY_LANGUAGE } from '../localization/app-store-locales.mjs';
import { APP_ONLY_LANGUAGES, FONT_STACKS, LANGUAGES, RTL_LANGUAGES, RENDER_SOURCE_PATHS, ROOT, SURFACES, loadSources, planAssets, resolveCopy, surfaceManifest } from './manifest.mjs';

function renderFixture(t) {
  const root = mkdtempSync(join(tmpdir(), 'tidybyte-render-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const script = join(root, 'build-assets.mjs');
  copyFileSync(new URL('./build-assets.mjs', import.meta.url), script);
  const surfaces = SURFACES.slice(0, 2);
  const plan = surfaces.map(({ id }) => ({
    ...planAssets().find(asset => asset.surface === id), art: id + '.png', copy: {},
  }));
  const sources = RENDER_SOURCE_PATHS.map((_, i) => join(root, 'source-' + i));
  const languages = ['en', 'hi'];
  writeFileSync(join(root, 'manifest.mjs'), `
    export { SPECS, artPath, artSide, FONT_STACKS, RTL_LANGUAGES, resolveCopy, surfaceManifest } from ${JSON.stringify(new URL('./manifest.mjs', import.meta.url).href)};
    export const ROOT = ${JSON.stringify(root)};
    export const SURFACES = ${JSON.stringify(surfaces)};
    export const LANGUAGES = ${JSON.stringify(languages)};
    export const RENDER_SOURCE_PATHS = ${JSON.stringify(sources)};
    export const planAssets = () => ${JSON.stringify(plan)};
    export const loadSources = () => ({});
  `);
  // The real CLI owns selection, caching, output paths and manifests. Only
  // Chromium is replaced so this test can control input mtimes without rendering.
  const driver = join(root, 'node_modules/playwright');
  mkdirSync(driver, { recursive: true });
  writeFileSync(join(driver, 'package.json'), JSON.stringify({ type: 'module', exports: './index.mjs' }));
  writeFileSync(join(driver, 'index.mjs'), `
    import { writeFileSync } from 'node:fs';
    export const chromium = { async launch() { return {
      async close() {}, async newPage() { return {
        async route() {}, async setContent() {}, async evaluate() {}, async close() {},
        async screenshot({path}) { writeFileSync(path, 'captured'); },
      }; },
    }; } };
  `);
  const art = plan.map(asset => join(root, asset.art));
  for (const path of [...sources, ...art]) writeFileSync(path, 'input');
  const manifests = surfaces.map(({ id }) => join(root, 'docs/growth', id, 'manifest.json'));
  const outputs = plan.flatMap(a => languages.map(l => join(root, 'docs/growth', a.surface, 'by-language',
    `${a.group}--${a.specId}--${l}.png`)));
  const run = (...args) => {
    const result = spawnSync(process.execPath, [script, ...args], { encoding: 'utf8' });
    assert.equal(result.status, 0, result.stderr);
    return result.stdout;
  };
  run();
  return { surfaces, sources, languages, art, manifests, outputs, run };
}

test('filtered rendering only publishes manifests for surfaces rendered in every language', t => {
  const { surfaces, manifests, languages, run } = renderFixture(t);
  const complete = manifests.map(path => readFileSync(path, 'utf8'));
  for (const surface of [null, ...surfaces]) {
    for (const language of [null, ...languages]) {
      for (const path of manifests) writeFileSync(path, 'previous manifest');
      run(...(surface ? ['--surface', surface.id] : []), ...(language ? ['--language', language] : []));
      for (const [i, path] of manifests.entries()) {
        const publish = !language && (!surface || surface.id === surfaces[i].id);
        assert.equal(readFileSync(path, 'utf8'), publish ? complete[i] : 'previous manifest',
          JSON.stringify({ surface: surface?.id, language, manifest: surfaces[i].id }));
      }
    }
  }
});

test('an unsupported creative locale fails without replacing checked-in manifests', t => {
  const { manifests, run } = renderFixture(t);
  const before = manifests.map(path => readFileSync(path, 'utf8'));
  assert.throws(() => run('--language', 'en-AU'), /No creative locale matches --language en-AU/);
  assert.deepEqual(manifests.map(path => readFileSync(path, 'utf8')), before);
});

test('each render input independently invalidates exactly its dependent cached images', t => {
  const { sources, art, outputs, languages, run } = renderFixture(t);
  const inputs = [...sources, ...art];
  for (const changed of [null, ...inputs]) {
    for (const path of inputs) utimesSync(path, 100, 100);
    for (const path of outputs) utimesSync(path, 200, 200);
    if (changed) utimesSync(changed, 300, 300);
    const fresh = changed === null ? 0 : art.includes(changed) ? languages.length : outputs.length;
    assert.ok(run().includes(`${fresh} new, ${outputs.length - fresh} unchanged`), String(changed));
    outputs.forEach((path, i) => {
      const affected = sources.includes(changed) || changed === art[Math.floor(i / languages.length)];
      assert.equal(statSync(path).mtimeMs > 200_000, affected, path);
    });
  }
});

test('each app locale is either covered by creatives or explicitly app-only', () => {
  const listings = JSON.parse(readFileSync(join(ROOT, 'docs/appstore/listings.json'), 'utf8'));
  for (const language of LANGUAGES) {
    assert.ok(LOCALE_BY_LANGUAGE[language], language);
    assert.ok(listings[language]?.promotionalText, language);
  }
  for (const language of APP_ONLY_LANGUAGES) {
    assert.ok(!Object.hasOwn(LOCALE_BY_LANGUAGE, language), language);
    assert.ok(!Object.hasOwn(listings, language), language);
  }
  assert.deepEqual([...LANGUAGES, ...APP_ONLY_LANGUAGES].sort(), [...APP_LANGUAGES].sort());
});

test('the checked-in creative plans cover all eligible locales with explicit fonts and reading direction', () => {
  const assets = planAssets().flatMap(asset => LANGUAGES.map(language => ({ ...asset, language })));
  assert.deepEqual(new Set(Object.keys(FONT_STACKS)), new Set(LANGUAGES));
  assert.deepEqual(RTL_LANGUAGES, new Set(['ar', 'he', 'ur']));
  for (const surface of SURFACES) {
    const expected = surfaceManifest(surface, assets.filter(asset => asset.surface === surface.id));
    const onDisk = JSON.parse(readFileSync(join(ROOT, 'docs/growth', surface.id, 'manifest.json'), 'utf8'));
    assert.deepEqual(onDisk, expected, surface.id);
  }
});

test('all eligible creative text resolves without falling back to English', () => {
  const sources = loadSources();
  const missing = [];
  for (const asset of planAssets()) {
    for (const language of LANGUAGES) {
      for (const ref of Object.values(asset.copy)) resolveCopy(ref, language, sources, missing);
    }
  }
  assert.deepEqual([...new Set(missing)], []);
});
