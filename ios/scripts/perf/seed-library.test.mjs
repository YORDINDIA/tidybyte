import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const seed = new URL('./seed-library.mjs', import.meta.url);

function seedFixture(t) {
  const root = mkdtempSync(join(tmpdir(), 'seed library '));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const scratch = join(root, 'temporary files');
  mkdirSync(scratch);
  // A mistaken addmedia call is recorded and cannot reach a simulator.
  writeFileSync(join(root, 'xcrun'), '#!/bin/sh\necho called >> "$TMPDIR/xcrun-called"\nexit 1\n', { mode: 0o755 });
  function run(args) {
    const result = spawnSync(process.execPath, args, {
      cwd: root, env: { ...process.env, TMPDIR: scratch, PATH: root }, encoding: 'utf8',
    });
    assert.ifError(result.error);
    return result;
  }
  return { scratch, run };
}

test('a named PNG import never runs the library seeder as a side effect', t => {
  const { scratch, run } = seedFixture(t);
  const caller = `import { png } from ${JSON.stringify(seed.href)}; png(0);`;
  for (const args of [[], ['--count', 'bad'], ['--count', '2'], ['--count', '2', '--dry-run']]) {
    const result = run(['--input-type=module', '-e', caller, '--', 'client', ...args]);
    // The historical fix removed this export. A future pure helper may also
    // satisfy the contract: linking or calling it must not start the CLI.
    if (result.status !== 0) assert.match(result.stderr, /does not provide an export named 'png'/);
    else assert.equal(result.stderr, '');
    assert.equal(result.stdout, '');
    assert.deepEqual(readdirSync(scratch), []);
  }
});

test('dry-run writes the requested distinct PNGs and leaves the simulator alone', t => {
  const { scratch, run } = seedFixture(t);
  for (const count of [1, 2, 17, 257]) {
    const result = run([fileURLToPath(seed), '--count', String(count), '--udid', 'fixture-only', '--dry-run']);
    assert.equal(result.status, 0, result.stderr);
    const folders = readdirSync(scratch);
    assert.equal(folders.length, 1, 'only the generated library belongs in the temporary directory');
    const dir = join(scratch, folders[0]);
    const names = Array.from({ length: count }, (_, i) => `seed-${String(i).padStart(6, '0')}.png`);
    assert.deepEqual(readdirSync(dir).sort(), names);
    const hashes = names.map(name => {
      const png = readFileSync(join(dir, name));
      assert.equal(png.subarray(0, 8).toString('hex'), '89504e470d0a1a0a');
      assert.deepEqual([png.readUInt32BE(16), png.readUInt32BE(20)], [16, 16]);
      return createHash('sha256').update(png).digest('hex');
    });
    assert.equal(new Set(hashes).size, count);
    rmSync(dir, { recursive: true });
  }
});
