import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { copyFileSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';

test('Xcode collector publishes the complete live key set or preserves the last collection', t => {
  const root = mkdtempSync(join(tmpdir(), 'tidybyte-xcode-keys-'));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const scripts = join(root, 'scripts', 'localization');
  const derived = join(root, 'DerivedData');
  const collector = join(scripts, 'collect-xcode-keys.mjs');
  const output = join(scripts, 'strings.xcode.json');
  mkdirSync(scripts, { recursive: true });
  copyFileSync(new URL('./collect-xcode-keys.mjs', import.meta.url), collector);
  const liveSource = join(root, 'Screen.swift');
  writeFileSync(liveSource, '');
  const targets = ['Tidybyte', 'TidybyteWidget'];
  for (const name of [...targets, 'Other']) mkdirSync(join(derived, name + '.build'), { recursive: true });
  writeFileSync(join(derived, 'Other.build', 'Ignored.stringsdata'), '{');
  const states = ['live', 'corrupt', 'metadata', 'stale', 'absent'];
  const previous = JSON.stringify({ keys: ['previous collection'] });

  for (const app of states) {
    for (const widget of states) {
      const inputs = [app, widget];
      const expected = new Set();
      for (const [index, state] of inputs.entries()) {
        const name = targets[index];
        const path = join(derived, name + '.build', 'Strings.stringsdata');
        if (state === 'absent') {
          rmSync(path, { force: true });
        } else if (state === 'corrupt') {
          writeFileSync(path, '{');
        } else {
          const source = state === 'metadata' ? 'ExtractedAppShortcutsMetadata'
            : state === 'stale' ? join(root, 'Deleted.swift') : liveSource;
          writeFileSync(path, JSON.stringify({
            source, tables: { Localizable: [{ key: name }, { key: 'shared' }, { key: '  ' }] },
          }));
          if (state !== 'stale') { expected.add(name); expected.add('shared'); }
        }
      }
      writeFileSync(output, previous);
      const result = spawnSync(process.execPath, [collector, '--derived', derived], { encoding: 'utf8' });
      const label = inputs.join('/');
      assert.ifError(result.error);
      if (inputs.includes('corrupt') || expected.size === 0) {
        assert.notEqual(result.status, 0, label);
        assert.equal(readFileSync(output, 'utf8'), previous, label);
      } else {
        assert.equal(result.status, 0, result.stderr || label);
        const saved = JSON.parse(readFileSync(output, 'utf8'));
        assert.deepEqual(saved.keys, [...expected].sort(), label);
        assert.equal(saved.total, expected.size, label);
      }
    }
  }
});
