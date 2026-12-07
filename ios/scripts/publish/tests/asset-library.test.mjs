import assert from 'node:assert/strict';
import { generateKeyPairSync } from 'node:crypto';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

import { createClient } from '../asc.mjs';
import { loadPlan } from '../plan.mjs';

test('asset processing uses the library state and stops on its first terminal response', async t => {
  const tmp = mkdtempSync(join(tmpdir(), 'asset-state-'));
  t.after(() => rmSync(tmp, { recursive: true, force: true }));
  const keyPath = join(tmp, 'fixture.p8');
  const { privateKey } = generateKeyPairSync('ec', { namedCurve: 'prime256v1' });
  writeFileSync(keyPath, privateKey.export({ type: 'pkcs8', format: 'pem' }), { mode: 0o600 });
  const client = createClient({ keyId: 'test', issuerId: 'test', keyPath });
  t.mock.method(globalThis, 'setTimeout', resolve => queueMicrotask(resolve));
  const type = 'appAssetLibraryImages';
  const assetId = 'test-image';
  let replies;
  t.mock.method(globalThis, 'fetch', async (url, { method }) => {
    assert.equal(method, 'GET');
    assert.equal(new URL(url).pathname, `/v1/${type}/${assetId}`);
    assert.ok(replies.length, 'client polled after the terminal response');
    return Response.json({ data: { id: assetId, attributes: replies.shift() } });
  });

  const pending = [{}, { state: 'PROCESSING' }, { state: 'UPLOAD_COMPLETE' }];
  const prefixes = [[], ...pending.map(a => [a]), ...pending.flatMap(a => pending.map(b => [a, b]))];
  const terminal = [{ state: 'PREPARE_FOR_SUBMISSION' }, { state: 'APPROVED' },
    { state: 'FAILED', stateDetails: 'invalid dimensions' },
    { state: 'FAILED', stateDetails: { reason: 'invalid dimensions' } }];
  for (const prefix of prefixes) {
    for (const last of terminal) {
      replies = [...prefix, last];
      const poll = client.waitForAsset({ type, assetId });
      if (last.state === 'FAILED') await assert.rejects(poll, /invalid dimensions/);
      else assert.deepEqual(await poll, { id: assetId, attributes: last });
      assert.deepEqual(replies, []);
    }
  }
  for (const attributes of pending) {
    replies = [attributes];
    await assert.rejects(client.waitForAsset({ type, assetId, timeoutMs: 0 }),
      new RegExp(`still ${attributes.state ?? 'unknown'}`));
    assert.deepEqual(replies, []);
  }
});

test('every localized creative can use its own catalog type and reservation category', () => {
  const types = {
    searchResults: 'APP_STORE_SEARCH_RESULTS_ASSET', productPageHeader: 'PRODUCT_PAGE_HEADER_ASSET',
    eventCard: 'EVENT_CARD_ASSET', eventDetails: 'EVENT_DETAILS_PAGE_ASSET',
  };
  const surfaces = ['custom-product-pages', 'product-page-optimization', 'header-and-search', 'asset-library', 'in-app-events'];
  const items = loadPlan();
  const readme = readFileSync(new URL('../README.md', import.meta.url), 'utf8');
  for (const surface of surfaces) {
    const manifest = JSON.parse(readFileSync(new URL(`../../../docs/growth/${surface}/manifest.json`, import.meta.url)));
    const byFile = new Map(items.filter(item => item.surface === surface).map(item => [item.file, item]));
    assert.ok(manifest.assets.length);
    if (['custom-product-pages', 'product-page-optimization'].includes(surface)) {
      const row = readme.split('\n').find(line => line.startsWith('| `growth/' + surface + '` |'));
      assert.ok(row, `missing README placement mapping for ${surface}`);
      assert.match(row.split('|')[2], /search.results creative|APP_STORE_SEARCH_RESULTS_ASSET/i);
      for (const asset of manifest.assets) {
        assert.equal(asset.spec, 'searchResults');
        assert.equal(asset.width * 2, asset.height * 3);
      }
    }
    for (const asset of manifest.assets) {
      const file = new URL(`../../../docs/growth/${surface}/${asset.file}`, import.meta.url);
      const item = byFile.get(fileURLToPath(file));
      assert.ok(item, `missing ${surface}/${asset.file}`);
      assert.equal(item.language, asset.language);
      assert.equal(item.category, 'CREATIVE_ASSETS');
      assert.ok(item.placementTypeCandidates.includes(types[asset.spec]), `${surface}/${asset.spec}`);
      assert.ok(!item.placementTypeCandidates.includes('APP_SCREENSHOT'), `${surface}/${asset.spec}`);
    }
  }
});
