import assert from 'node:assert/strict';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { scanFile } from './extract.mjs';

test('a plural fallback belongs to its format call with or without a language override', (t) => {
  const directory = mkdtempSync(join(tmpdir(), 'swift-extract-'));
  t.after(() => rmSync(directory, { recursive: true, force: true }));
  const file = join(directory, 'Copy.swift');
  for (const language of ['', 'language: language,', 'language: resolve(a, "x,y"),']) {
    writeFileSync(file, `L10n.format("%lld pick", ${language}\n fallback: "%lld picks", count)
L10n.format("%@ only", language: language, count)
unrelated(fallback: "different call")`);
    assert.deepEqual(scanFile(file).map(({ key, fallback }) => [key, fallback]), [
      ['%lld pick', '%lld picks'], ['%@ only', undefined],
    ]);
  }
});
