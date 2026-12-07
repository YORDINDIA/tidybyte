import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { copyFileSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { test } from 'node:test';

test('refresh keeps the build diagnostics and syncs both targets from the requested DerivedData', t => {
  const root = mkdtempSync(join(tmpdir(), 'catalog refresh '));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const script = join(root, 'scripts/localization/refresh.sh');
  mkdirSync(dirname(script), { recursive: true });
  copyFileSync(new URL('refresh.sh', import.meta.url), script);
  const bin = join(root, 'bin');
  mkdirSync(bin);
  const shim = (name, shell) => writeFileSync(join(bin, name), '#!/bin/sh\n' + shell, { mode: 0o755 });
  shim('xcodebuild', 'printf "%s\\0" "$@" > "$BUILD_ARGS"\necho compiler-warning\necho compiler-error >&2\nexit "$BUILD_STATUS"\n');
  shim('xcrun', 'printf "%s\\0" "$@" > "$SYNC_ARGS"\n');
  // The independent compiler and catalog tests exercise the downstream steps.
  shim('node', 'exit 0\n');
  const derived = join(root, 'Derived Data');
  const buildArgs = join(root, 'build.args');
  const syncArgs = join(root, 'sync.args');
  const args = file => readFileSync(file, 'utf8').split('\0').slice(0, -1);
  const artifact = (directory, target) => {
    const file = join(directory, 'Build/Intermediates.noindex', target + '.build', 'A sample.stringsdata');
    mkdirSync(dirname(file), { recursive: true });
    writeFileSync(file, '{}');
    return file;
  };
  artifact(join(root, 'unrelated Derived Data'), 'Tidybyte');
  for (const status of [0, 65]) {
    for (let mask = 0; mask < 4; mask++) {
      rmSync(derived, { recursive: true, force: true });
      rmSync(syncArgs, { force: true });
      artifact(derived, 'TidybyteTests');
      const targets = ['Tidybyte', 'TidybyteWidget'];
      const files = targets.filter((_, index) => mask & (1 << index)).map(name => artifact(derived, name));
      const result = spawnSync('bash', [script], { encoding: 'utf8', env: {
        ...process.env, PATH: bin + ':' + process.env.PATH, DERIVED_DATA_PATH: derived,
        BUILD_STATUS: String(status), BUILD_ARGS: buildArgs, SYNC_ARGS: syncArgs,
      } });
      assert.ifError(result.error);
      const build = args(buildArgs);
      assert.equal(build[build.indexOf('-derivedDataPath') + 1], derived);
      const log = join(derived, 'build.log');
      assert.match(readFileSync(log, 'utf8'), /compiler-warning\ncompiler-error/);
      if (status === 0 && mask === 3) {
        assert.equal(result.status, 0, result.stderr);
        assert.deepEqual(args(syncArgs), ['xcstringstool', 'sync', 'Tidybyte/Resources/Localizable.xcstrings', '--stringsdata', ...files]);
      } else {
        assert.notEqual(result.status, 0);
        assert.equal(existsSync(syncArgs), false);
        assert.ok(result.stderr.includes(log), result.stderr);
        if (status !== 0) assert.match(result.stderr, /compiler-warning\ncompiler-error/);
        else assert.ok(result.stderr.includes(targets.find((_, i) => !(mask & (1 << i))) + ' .stringsdata'), result.stderr);
      }
    }
  }
});
