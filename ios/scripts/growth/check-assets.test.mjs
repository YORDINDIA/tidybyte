import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { copyFileSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { PNG } from 'pngjs';
import { LANGUAGES, ROOT, SURFACES, planAssets } from './manifest.mjs';

test('each tracked manifest contains exactly the planned group, spec and language triples', () => {
  for (const { id } of SURFACES) {
    const expected = planAssets().filter(a => a.surface === id).flatMap(
      a => LANGUAGES.map(language => JSON.stringify([a.group, a.specId, language])),
    );
    const { assets } = JSON.parse(readFileSync(join(ROOT, 'docs/growth', id, 'manifest.json')));
    const actual = assets.map(a => JSON.stringify([a.group, a.spec, a.language]));
    assert.deepEqual(actual.sort(), expected.sort(), id);
  }
});

test('growth validation distinguishes incomplete coverage and blank renders from hard image errors', t => {
  const dir = mkdtempSync(join(tmpdir(), 'tidybyte-creatives-'));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  copyFileSync(new URL('./check-assets.mjs', import.meta.url), join(dir, 'check-assets.mjs'));
  // Keep the real CLI and PNG reader. A two-language, two-group plan makes every
  // nonempty subset feasible, including a group absent from the manifest entirely.
  writeFileSync(join(dir, 'manifest.mjs'), `
    import { fileURLToPath } from 'node:url';
    export const ROOT = fileURLToPath(new URL('.', import.meta.url));
    export const SURFACES = [{ id: 'cards' }];
    export const LANGUAGES = ['en', 'fr'];
    const size = { width: 192, height: 192 };
    export const SPECS = { square: { label: 'card', ratio: '1:1', min: size, max: size } };
    export const planAssets = () => ['one', 'two'].map(group => ({ surface: 'cards', group, specId: 'square' }));
  `);
  const surface = join(dir, 'docs/growth/cards');
  mkdirSync(surface, { recursive: true });
  const png = new PNG({ width: 192, height: 192 });
  png.data.fill(255);
  writeFileSync(join(surface, 'blank.png'), PNG.sync.write(png, { colorType: 2 }));
  let state = 19;
  for (let i = 0; i < png.data.length; ++i) {
    state = (Math.imul(state, 1664525) + 1013904223) >>> 0;
    if (i % 4 !== 3) png.data[i] = state >>> 24;
  }
  writeFileSync(join(surface, 'healthy.png'), PNG.sync.write(png, { colorType: 2 }));
  writeFileSync(join(surface, 'alpha.png'), PNG.sync.write(png, { colorType: 6 }));
  const all = ['one', 'two'].flatMap(group => ['en', 'fr'].map(language => ({
    group, language, spec: 'square', width: 192, height: 192, file: 'healthy.png',
  })));
  function verify(assets, { incomplete = false, blank = false, hardError = false } = {}) {
    writeFileSync(join(surface, 'manifest.json'), JSON.stringify({ assets }));
    for (const strict of [false, true]) {
      const args = [join(dir, 'check-assets.mjs'), ...(strict ? ['--strict'] : [])];
      const result = spawnSync(process.execPath, args, { encoding: 'utf8' });
      const context = JSON.stringify({ strict, assets, stderr: result.stderr });
      assert.equal(result.status, hardError || (strict && (incomplete || blank)) ? 1 : 0, context);
      assert.equal(/WARN: .*missing .*language/.test(result.stderr), incomplete, context);
      assert.equal(/WARN: .*looks blank/.test(result.stderr), blank, context);
      assert.equal(result.stderr.includes('FAIL:'), hardError, context);
    }
  }
  for (let mask = 1; mask < 16; ++mask) {
    verify(all.filter((_, i) => mask & (1 << i)), { incomplete: mask !== 15 });
  }
  verify([], { hardError: true });
  for (const file of ['blank.png', 'alpha.png', 'absent.png']) {
    verify([{ ...all[0], file }, ...all.slice(1)], { blank: file === 'blank.png', hardError: file !== 'blank.png' });
  }
  verify([{ ...all[0], width: 193 }, ...all.slice(1)], { hardError: true });
});
