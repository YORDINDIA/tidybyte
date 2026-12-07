// Offline PR #5 counterexamples. Run from a checkout after fetching refs/pull/5/head.
import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { basename, dirname, join, resolve } from 'node:path';

const args = process.argv.slice(2);
if (!(args.length === 0 || (args.length === 2 && args[0] === '--git-dir'))) {
  console.error('Usage: node scripts/replay-retired-localization.mjs [--git-dir HISTORICAL_OBJECT_DATABASE]');
  process.exit(2);
}
// Partial clones normally fetch absent blobs on demand. This replay is offline.
function git(...args) {
  return execFileSync('git', ['--no-replace-objects', ...args], {
    encoding: 'utf8', env: { ...process.env, GIT_NO_LAZY_FETCH: '1', GIT_ALLOW_PROTOCOL: '' },
    stdio: ['ignore', 'pipe', 'pipe'],
  });
}
const database = args.length ? resolve(args[1]) : git('rev-parse', '--absolute-git-dir').trim();
const tracked = git('ls-tree', '-r', '--full-tree', '--name-only', '-z', 'HEAD').split('\0');
const retired = tracked.filter(path => path.includes('scripts/localization/') && basename(path).startsWith('_batch'));
assert.deepEqual(retired, [], 'the current revision still tracks a retired localization batch');
console.log('Current HEAD contains no tracked localization batch programs.');

function write(path, contents) {
  mkdirSync(dirname(path), { recursive: true });
  writeFileSync(path, contents);
}
function writeJSON(path, data) {
  write(path, JSON.stringify(data, null, 2) + '\n');
}
function archived(directory, filename, hash) {
  const path = join(directory, filename);
  let contents;
  try {
    contents = git('--git-dir', database, 'cat-file', 'blob', hash);
  } catch (cause) {
    throw new Error(`Could not read historical Git blob ${hash}. Fetch it with git fetch --no-tags origin refs/pull/5/head`, { cause });
  }
  write(path, contents);
  return path;
}

const scratch = mkdtempSync(join(tmpdir(), 'tidybyte retired batches '));
const preload = join(scratch, 'fixture-paths.mjs');
function run(script, routes) {
  const result = spawnSync(process.execPath, ['--import', preload, script], {
    cwd: scratch, encoding: 'utf8', env: { REVIEW_FIXTURE_ROUTES: JSON.stringify(routes) },
  });
  assert.ifError(result.error);
  return result;
}

function replayTranslationVerifier() {
  const root = join(scratch, 'renamed repository');
  const local = join(root, 'scripts/localization/translations');
  const before = join(root, 'before');
  const verify = archived(local, '_batch13-verify-te-mr-gu-kn-ml-pa.mjs', '33a29750a789ed6f670870b63a1f15e91db240cc');
  const authorPath = /^const dir = '([^']+)';/m.exec(readFileSync(verify, 'utf8'))[1];
  const snapshotPath = '/tmp/tidybyte-batch13-before';
  const photoKey = 'No photos larger than %lld MB. Lower the threshold or switch to All/Videos.';
  const videoKey = 'No videos larger than %lld MB. Lower the threshold or switch to All/Photos.';
  const edits = [['te', photoKey], ['te', videoKey], ['kn', photoKey], ['kn', videoKey], ['pa', videoKey]];
  const added = Array.from({ length: 16 }, (_, i) => 'new key ' + i);
  const existing = [photoKey, videoKey, ...Array.from({ length: 682 }, (_, i) => 'old key ' + i)];
  const base = Object.fromEntries(existing.map(key => [key, 'v']));
  writeJSON(join(local, '_batch13-keys.json'), added);

  function fixture(mask, forbidden = false) {
    for (const locale of ['te', 'mr', 'gu', 'kn', 'ml', 'pa']) {
      const values = { ...base, ...Object.fromEntries(added.map(key => [key, 'v'])) };
      for (const [i, [language, key]] of edits.entries()) {
        if (language === locale && (mask & (1 << i))) values[key] = 'changed';
      }
      if (forbidden && locale === 'te') values['old key 0'] = 'unexpected edit';
      const sorted = Object.fromEntries(Object.keys(values).sort().map(key => [key, values[key]]));
      writeJSON(join(before, locale + '.json'), { strings: base, plurals: {} });
      writeJSON(join(local, locale + '.json'), { strings: sorted, plurals: {} });
    }
  }
  const allSubsets = 2 ** edits.length;
  fixture(allSubsets - 1);
  const routes = { [authorPath]: local, [snapshotPath]: before };
  for (const name of ['relocated', 'directory with spaces', 'répertoire']) {
    const missing = join(root, name);
    for (const authorAvailable of [false, true]) {
      for (const snapshotAvailable of [false, true]) {
        const result = run(verify, {
          [authorPath]: authorAvailable ? local : missing,
          [snapshotPath]: snapshotAvailable ? before : missing,
        });
        if (authorAvailable && snapshotAvailable) {
          assert.equal(result.status, 0, result.stderr);
        } else {
          assert.equal(result.status, 1);
          const firstMissing = authorAvailable ? 'te.json' : '_batch13-keys.json';
          assert.ok(result.stderr.includes(join(missing, firstMissing)), result.stderr);
        }
      }
    }
  }
  console.log('4307208628, 4307208720  The archived verifier needs both external paths in all 12 relocation and availability combinations.');
  for (let mask = 0; mask < allSubsets; mask++) {
    fixture(mask);
    const result = run(verify, routes);
    assert.equal(result.status, 0, result.stderr);
    assert.match(result.stdout, /ALL CHECKS PASSED/);
  }
  fixture(allSubsets - 1, true);
  const forbidden = run(verify, routes);
  assert.equal(forbidden.status, 1);
  assert.match(forbidden.stdout, /pre-existing key changed without permission/);
  console.log('4307208849  All 32 subsets of five allowed edits pass, including 31 incomplete sets. A forbidden edit fails.');
}

function replayListingPair() {
  for (const name of ['ordinary', 'with spaces']) {
    const project = join(scratch, name);
    const scripts = join(project, 'scripts/localization');
    const insert = archived(scripts, '_batch10-insert-listings-mr-gu-pa-ta.mjs', 'adbe9a71d09d4fb8a71c95dbae74edf6691eeed2');
    const verify = archived(scripts, '_batch10-verify-mr-gu-pa-ta.mjs', 'ae8bcc9e30ad92dd45d0083047fe416f08f79e6f');
    const data = { _comment: 'fixed', _pendingDecision: 'fixed', _limits: {}, en: { name: 'TidyByte' } };
    for (const field of ['name', 'subtitle', 'promotionalText', 'description', 'keywords', 'whatsNew']) {
      data._limits[field] = 5000;
    }
    for (const locale of ['mr', 'gu', 'pa', 'ta']) {
      data[locale] = {};
      writeJSON(join(scripts, 'site/site-translations', locale + '.json'), { Photo: 'translated' });
    }
    writeJSON(join(project, 'docs/appstore/listings.json'), data);
    writeJSON(join(scripts, 'site/site-strings.json'), { strings: ['Photo'] });
    const snapshot = join(project, 'expected-snapshot.json');
    const routes = { '/tmp/listings-before-batch10.json': snapshot };
    const inserted = run(insert, routes);
    assert.equal(inserted.status, 0, inserted.stderr);
    const absent = run(verify, routes);
    assert.equal(absent.status, 1);
    assert.match(absent.stderr, /listings-before-batch10\.json is missing/);
    writeJSON(snapshot, data);
    const supplied = run(verify, routes);
    assert.equal(supplied.status, 0, supplied.stderr);
  }
  console.log('4307208630  In two fresh checkouts the inserter succeeds and the verifier fails. Supplying the missing snapshot makes both pass.');
}

try {
  // Redirect only the retired tools' external file paths into the fixture.
  // syncBuiltinESMExports also updates the named imports in the Batch 10 pair.
  write(preload, `import fs from 'node:fs';
import { syncBuiltinESMExports } from 'node:module';
const routes = Object.entries(JSON.parse(process.env.REVIEW_FIXTURE_ROUTES));
for (const name of ['existsSync', 'readFileSync', 'writeFileSync']) {
  const original = fs[name];
  fs[name] = (file, ...args) => {
    if (typeof file === 'string') {
      const route = routes.find(([prefix]) => file === prefix || file.startsWith(prefix + '/'));
      if (route) file = route[1] + file.slice(route[0].length);
    }
    return original(file, ...args);
  };
}
syncBuiltinESMExports();
`);
  replayTranslationVerifier();
  replayListingPair();
} finally {
  rmSync(scratch, { recursive: true, force: true });
}
