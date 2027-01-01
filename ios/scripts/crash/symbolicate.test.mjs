import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';
import { lookupOffset, parseReports } from './symbolicate.mjs';

const APP = '6490A8DD-3A0A-3168-9C49-FC1B8357CCEB';
const OTHER = '11111111-2222-3333-4444-555555555555';
const symbolicate = fileURLToPath(new URL('./symbolicate.mjs', import.meta.url));
const keep = fileURLToPath(new URL('./keep-dsyms.mjs', import.meta.url));

// The text that CrashReportTests.testReportTextMatchesTheScriptFormat pins.
const REPORT = `tidybyte-diagnostics 2
report crash 1970-01-01T00:00:00Z
app 1.5.2 (24)
os iPhone OS 26.6 (23G71)
device iPhone18,1
detail signal=11 type=1 code=1
termination Namespace RUNNINGBOARD, Code 0xdead10cc
objc-name NSInvalidArgumentException
objc-class NSException
objc-format bad %@ report hang x
roots libsystem_kernel.dylib:1
thread innermost-first
image 0 - libsystem_kernel.dylib
image 1 ${APP} Tidybyte
frame 0 0 5
frame 1 1 912168
omitted 5
frame 7 1 -
end`;

// A fake dSYM is a folder with a `uuid` file. Every call is logged, one JSON
// array per line, so a test can check the exact arguments.
const LOG = `require('fs').appendFileSync(process.env.TOOL_LOG, JSON.stringify([require('path').basename(process.argv[1]), ...args]) + '\\n');`;
const TOOLS = {
  dwarfdump: `const dsym = args[1];
    const [uuid, arch] = require('fs').readFileSync(dsym + '/uuid', 'utf8').trim().split(' ');
    console.log('UUID: ' + uuid + ' (' + (arch || 'arm64') + ') ' + dsym + '/Contents/Resources/DWARF/Tidybyte');`,
  mdfind: `if (process.env.MDFIND) console.log(process.env.MDFIND);`,
  atos: `console.log('inner() (in Tidybyte) (Inner.swift:3)\\nouter() (in Tidybyte) (Outer.swift:9)');`,
  plutil: `console.log(args[1].endsWith('ShortVersionString') ? process.env.VERSION || '1.5.2' : '24');`,
};

function fixture(t) {
  const root = mkdtempSync(join(tmpdir(), 'crash tools '));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const bin = join(root, 'bin');
  const log = join(root, 'log');
  const saved = join(root, 'saved');
  mkdirSync(bin);
  writeFileSync(log, '');
  for (const [name, body] of Object.entries(TOOLS)) {
    writeFileSync(join(bin, name), `#!${process.execPath}\nconst args = process.argv.slice(2);\n${LOG}\n${body}\n`, { mode: 0o755 });
  }
  const dsym = (path, uuid) => {
    mkdirSync(join(root, path), { recursive: true });
    writeFileSync(join(root, path, 'uuid'), uuid);
    return join(root, path);
  };
  const run = (script, args, env = {}) => {
    writeFileSync(log, '');
    const result = spawnSync(process.execPath, [script, ...args], {
      cwd: root, encoding: 'utf8', env: { PATH: bin, HOME: root, TOOL_LOG: log, TIDYBYTE_DSYM_DIR: saved, ...env },
    });
    assert.ifError(result.error);
    const calls = readFileSync(log, 'utf8').split('\n').filter(Boolean).map(line => JSON.parse(line));
    return { ...result, calls, of: tool => calls.filter(call => call[0] === tool).map(call => call.slice(1)) };
  };
  const report = (text = REPORT) => {
    writeFileSync(join(root, 'report.txt'), text);
    return join(root, 'report.txt');
  };
  return { root, saved, dsym, run, report };
}

test('parses the app text, also inside a quoted email with CRLF', () => {
  const [report] = parseReports(REPORT);
  assert.equal(report.kind, 'crash');
  assert.equal(report.order, 'innermost-first');
  assert.equal(report.images.get(1).uuid, APP);
  assert.deepEqual(report.frames, [
    { index: 0, image: 0, offset: 5n }, { index: 1, image: 1, offset: 912168n },
    { omitted: 5 }, { index: 7, image: 1, offset: null },
  ]);
  assert.equal(report.facts.length, 9);
  const mail = `Hello,\r\n\r\n${REPORT.split('\n').map(line => `>\u00a0${line}`).join('\r\n')}\r\nreport me`;
  assert.deepEqual(parseReports(mail), [report]);
  assert.equal(parseReports(`${REPORT}\n${REPORT}`).length, 2);
});

test('a caller frame is looked up one byte before its return address', () => {
  const frames = [10n, 0n, 20n, 30n].map((offset, index) => ({ index, image: 0, offset }));
  const offsets = order => frames.map((_, position) => lookupOffset({ order, frames }, position));
  assert.deepEqual(offsets('innermost-first'), [10n, 0n, 19n, 29n]);
  assert.deepEqual(offsets('payload-order'), [10n, 0n, 19n, 30n]);
});

test('atos gets the DWARF file, a fixed load address and the frame address', t => {
  const { root, dsym, run, report } = fixture(t);
  dsym('some build/dSYMs/Tidybyte.app.dSYM', OTHER);
  const path = dsym('some build/dSYMs/Renamed.dSYM', APP);
  const result = run(symbolicate, [report(), '--dsym', join(root, 'some build')]);
  assert.equal(result.status, 0, result.stderr);
  assert.deepEqual(result.of('atos'), [[
    '-arch', 'arm64', '-o', `${path}/Contents/Resources/DWARF/Tidybyte`, '-l', '0x100000000', '-i',
    `0x${(0x100000000 + 912167).toString(16)}`,
  ]]);
  assert.deepEqual(result.of('mdfind'), []);
  assert.match(result.stdout, /1  inner\(\) .*\[Tidybyte \+ 912168\]\n\s+inlined into outer\(\)/);
  assert.match(result.stdout, /0  libsystem_kernel\.dylib \+ 5/);
});

test('looks in the saved folder and then asks Spotlight', t => {
  const { root, dsym, run, report } = fixture(t);
  dsym('spotlight/Tidybyte.app.dSYM', APP);
  dsym('saved/.partial-x1/dSYMs/Tidybyte.app.dSYM', APP); // an interrupted copy is never used
  const spotlight = { MDFIND: join(root, 'spotlight') };
  let result = run(symbolicate, [report()], spotlight);
  assert.equal(result.status, 0, result.stderr);
  assert.deepEqual(result.of('mdfind'), [[`com_apple_xcode_dsym_uuids == ${APP}`]]);
  assert.match(result.of('atos')[0][3], /spotlight/);

  dsym('saved/1.5.2-24/Tidybyte.app.dSYM', APP);
  result = run(symbolicate, [report()], spotlight);
  assert.deepEqual(result.of('mdfind'), []);
  assert.match(result.of('atos')[0][3], /saved/);
});

test('never uses a dSYM with the right name and another UUID or architecture', t => {
  const { root, dsym, run, report } = fixture(t);
  for (const id of [OTHER, `${APP} x86_64`]) {
    const path = dsym('Tidybyte.app.dSYM', id);
    const result = run(symbolicate, [report(), '--dsym', path], { MDFIND: root });
    assert.equal(result.status, 1);
    assert.deepEqual(result.of('atos'), []);
    assert.match(result.stderr, new RegExp(APP));
    assert.match(result.stdout, /Tidybyte \+ 912168/);
  }
});

test('hostile text never reaches a tool or the terminal', t => {
  const { root, dsym, run, report } = fixture(t);
  dsym('saved/a/Tidybyte.app.dSYM', APP);
  const text = [
    'report crash 2026-01-01T00:00:00Z', 'detail \u001b[31mred\u0007\u202e', 'thread innermost-first',
    'image 0 $(touch pwned) Tidybyte', 'image 1 ------------------------------------ Tidybyte',
    `image 2 ${APP} $(touch pwned)\u001b]0;x`, `image 9999 ${APP} Tidybyte`,
    'frame 0 1 1', 'frame 1 2 99999999999999999999', 'frame 2 2 -5', 'frame 3 2 1;touch pwned', 'frame 4 2 0x10', 'frame 5 77 1',
    'frame 6 2 8', 'end',
  ].join('\n');
  const result = run(symbolicate, [report(text)]);
  assert.equal(result.of('atos').length, 1);
  assert.equal(result.of('atos')[0].at(-1), '0x100000007');
  assert.deepEqual(result.of('mdfind'), []);
  assert.doesNotMatch(result.stdout + result.stderr, /[\u0000-\u0009\u000b-\u001f\u202e]/);
  assert.equal(existsSync(join(root, 'pwned')), false);
});

test('bad input ends with a message', t => {
  const { root, run, report } = fixture(t);
  const frames = Array.from({ length: 201 }, (_, i) => `frame ${i} 0 1`).join('\n');
  for (const [args, message] of [
    [[], /Usage/], [['--dsym'], /Usage/], [[join(root, 'none.txt')], /ENOENT/],
    [[report(), '--dsym', join(root, 'none')], /No \.dSYM/],
  ]) {
    const result = run(symbolicate, args);
    assert.equal(result.status, 1);
    assert.match(result.stderr, message);
  }
  for (const [text, message] of [
    ['hello', /No report found/], ['x'.repeat(1024 * 1024 + 1), /larger than/],
    [`report crash 2026-01-01T00:00:00Z\n${frames}`, /More than 200 frames/],
    ['report hang 2026-01-01T00:00:00Z\nend\n'.repeat(21), /More than 20 reports/],
  ]) {
    const result = run(symbolicate, [report(text)]);
    assert.equal(result.status, 1);
    assert.match(result.stderr, message);
  }
});

test('each archive keeps its dSYMs and no other UUIDs are overwritten', t => {
  const { root, saved, dsym, run } = fixture(t);
  const archive = join(root, 'Tidybyte.xcarchive');
  const kept = name => readFileSync(join(saved, name, 'Tidybyte.app.dSYM', 'uuid'), 'utf8');
  dsym('Tidybyte.xcarchive/dSYMs/Tidybyte.app.dSYM', APP);
  dsym('Tidybyte.xcarchive/dSYMs/TidybyteWidget.appex.dSYM', OTHER);
  for (let i = 0; i < 2; i += 1) {
    const result = run(keep, [archive]);
    assert.equal(result.status, 0, result.stderr);
    assert.deepEqual(readdirSync(saved), ['1.5.2-24']);
  }
  assert.deepEqual(readdirSync(join(saved, '1.5.2-24')).sort(), ['Tidybyte.app.dSYM', 'TidybyteWidget.appex.dSYM']);

  const second = 'AAAAAAAA-2222-3333-4444-555555555555';
  dsym('Tidybyte.xcarchive/dSYMs/Tidybyte.app.dSYM', second);
  assert.equal(run(keep, [archive]).status, 0);
  assert.equal(kept('1.5.2-24'), APP);
  assert.equal(kept(`1.5.2-24-${second}`), second);

  // The app is the same but another binary is not: nothing is replaced.
  dsym('Tidybyte.xcarchive/dSYMs/TidybyteWidget.appex.dSYM', second);
  const refused = run(keep, [archive]);
  assert.equal(refused.status, 1);
  assert.match(refused.stderr, /Nothing was overwritten/);
});

test('an archive without the app dSYM or with an odd version fails', t => {
  const { root, saved, dsym, run } = fixture(t);
  const archive = join(root, 'Tidybyte.xcarchive');
  dsym('Tidybyte.xcarchive/dSYMs/TidybyteWidget.appex.dSYM', OTHER);
  assert.match(run(keep, [archive]).stderr, /No Tidybyte\.app\.dSYM/);
  dsym('Tidybyte.xcarchive/dSYMs/Tidybyte.app.dSYM', APP);
  const result = run(keep, [archive], { VERSION: '../../etc' });
  assert.equal(result.status, 1);
  assert.match(result.stderr, /Unexpected CFBundleShortVersionString/);
  assert.equal(existsSync(saved), false);
});
