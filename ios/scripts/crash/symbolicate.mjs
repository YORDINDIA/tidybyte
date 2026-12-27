#!/usr/bin/env node
// Turns the crash reports in a feedback email into function names and lines.
//
//   npm run symbolicate -- report.txt
//   npm run symbolicate -- report.txt --dsym path/to/Tidybyte.xcarchive
//
// The text format is written by DiagnosticReportText.swift. A dSYM is matched by
// UUID only: --dsym, then the folder keep-dsyms.mjs fills, then Spotlight.
// The report comes from outside, so nothing in it is trusted: numbers and UUIDs
// must match a strict pattern, and text is printed without control characters.
// See docs/crash-reports.md.
import { readFileSync, statSync } from 'node:fs';
import { resolve } from 'node:path';
import { UUID, findDSYMs, readUUIDs, run, savedFolder } from './dsyms.mjs';

const MAX_BYTES = 1024 * 1024;
const MAX_REPORTS = 20;
const MAX_FRAMES = 200;
// Any load address works, because atos only uses the difference. This is the
// usual base of an arm64 executable.
const LOAD_ADDRESS = 0x100000000n;
// No app binary is this large, so a larger offset is not an offset.
const MAX_OFFSET = 1n << 30n;

const clean = text => text.replace(/[\p{Cc}\p{Cf}\p{Zl}\p{Zp}]/gu, ' ').trim().slice(0, 400);

/** Reads every report in `text` and ignores the rest of the email. */
export function parseReports(text) {
  const reports = [];
  let report = null;
  for (const raw of text.split(/\r\n|\r|\n/)) {
    // Mail quotes a reply with "> " and can indent or use no-break spaces.
    const line = raw.replace(/\u00a0/g, ' ').replace(/^[\s>]+/, '').trimEnd();
    const start = /^report (crash|hang|cpu|disk) (\d{4}-\d\d-\d\dT\d\d:\d\d:\d\dZ)$/.exec(line);
    if (start) {
      if (reports.length === MAX_REPORTS) throw new Error(`More than ${MAX_REPORTS} reports in the file`);
      report = { kind: start[1], date: start[2], facts: [], order: 'payload-order', images: new Map(), frames: [] };
      reports.push(report);
      continue;
    }
    if (!report) continue;
    if (line === 'end') { report = null; continue; }
    let match;
    if ((match = /^thread (innermost-first|payload-order)$/.exec(line))) {
      report.order = match[1];
    } else if ((match = /^image (\d{1,3}) (-|[0-9A-Fa-f-]{36}) (.+)$/.exec(line))) {
      const uuid = match[2].toUpperCase();
      report.images.set(Number(match[1]), { uuid: UUID.test(uuid) ? uuid : null, name: clean(match[3]).slice(0, 80) });
    } else if ((match = /^frame (\d{1,6}) (\d{1,3}) (-|\d{1,20})$/.exec(line))) {
      if (report.frames.length === MAX_FRAMES) throw new Error(`More than ${MAX_FRAMES} frames in one report`);
      report.frames.push({ index: Number(match[1]), image: Number(match[2]), offset: match[3] === '-' ? null : BigInt(match[3]) });
    } else if ((match = /^omitted (\d{1,6})$/.exec(line))) {
      report.frames.push({ omitted: Number(match[1]) });
    } else if (/^(app|os|device|detail|termination|objc-name|objc-class|objc-format|roots|tree) /.test(line)) {
      report.facts.push(clean(line));
    }
  }
  return reports;
}

/**
 * The offset to look up. The running frame holds the address of its own
 * instruction; a caller holds the return address, which can already belong to the
 * next line, so one byte less is inside the call. When the order is not known,
 * either end can be the running frame.
 */
export function lookupOffset(report, position) {
  const { offset } = report.frames[position];
  const running = position === 0 || (report.order === 'payload-order' && position === report.frames.length - 1);
  return running || offset === 0n ? offset : offset - 1n;
}

/** Finds the DWARF file for a UUID. Reads each place once, and only when needed. */
function dwarfFinder(given) {
  const known = new Map();
  const add = path => {
    for (const dsym of findDSYMs(path)) {
      let items = [];
      try {
        items = readUUIDs(dsym);
      } catch (error) {
        if (error.code === 'ENOENT') throw new Error('dwarfdump was not found. Run this on a Mac with Xcode.');
        console.error(`Skipped ${dsym}: dwarfdump could not read it`);
      }
      for (const item of items) {
        // The device can say arm64e, but the app's own binaries are arm64.
        if (item.arch === 'arm64' && !known.has(item.uuid)) known.set(item.uuid, item.dwarf);
      }
    }
  };
  if (given) {
    if (!findDSYMs(given).length) throw new Error(`No .dSYM at or below ${given}`);
    add(given);
  }
  let savedRead = false;
  const missing = new Set();
  return uuid => {
    if (!uuid || missing.has(uuid)) return null;
    if (!known.has(uuid) && !savedRead) {
      savedRead = true;
      add(savedFolder());
    }
    if (!known.has(uuid)) {
      try {
        run('mdfind', [`com_apple_xcode_dsym_uuids == ${uuid}`]).split('\n').filter(Boolean).slice(0, 20).forEach(add);
      } catch (error) {
        // Spotlight is the last resort; without it the UUID is just not found.
        if (error.message.startsWith('dwarfdump')) throw error;
      }
    }
    if (!known.has(uuid)) missing.add(uuid);
    return known.get(uuid) ?? null;
  };
}

function symbolicate(dwarf, offset) {
  const address = `0x${(LOAD_ADDRESS + offset).toString(16)}`;
  const output = run('atos', ['-arch', 'arm64', '-o', dwarf, '-l', `0x${LOAD_ADDRESS.toString(16)}`, '-i', address]);
  // With -i, atos prints one line per inlined function, innermost first.
  const lines = output.split('\n').map(clean).filter(Boolean);
  return lines.length && lines[0].toLowerCase() !== address ? lines : null;
}

/** Prints one report. Returns the app binaries that had no dSYM. */
function printReport(report, findDWARF) {
  const unresolved = new Map();
  console.log(`\n${report.kind} ${report.date}`);
  for (const fact of report.facts) console.log(`  ${fact}`);
  if (!report.frames.length) {
    console.log('  no frames');
    return unresolved;
  }
  console.log(`  ${report.order}`);
  report.frames.forEach((frame, position) => {
    if (frame.omitted !== undefined) {
      console.log(`  ... ${frame.omitted} frames omitted`);
      return;
    }
    const image = report.images.get(frame.image) ?? { uuid: null, name: '?' };
    const place = `${image.name} + ${frame.offset ?? '?'}`;
    let lines = null;
    if (frame.offset !== null && frame.offset < MAX_OFFSET) {
      const dwarf = findDWARF(image.uuid);
      if (dwarf) lines = symbolicate(dwarf, lookupOffset(report, position));
      // The name only decides what to say here. It never selects a dSYM.
      else if (/^tidybyte/i.test(image.name)) unresolved.set(image.uuid ?? 'no UUID', image.name);
    }
    const [first, ...inlinedInto] = lines ?? [place];
    console.log(`  ${String(frame.index).padStart(3)}  ${lines ? `${first}  [${place}]` : first}`);
    for (const line of inlinedInto) console.log(`       inlined into ${line}`);
  });
  return unresolved;
}

function main(args) {
  let file = null;
  let dsym = null;
  for (let i = 0; i < args.length; i += 1) {
    if (args[i] === '--dsym' && args[i + 1]) dsym = resolve(args[i += 1]);
    else if (!args[i].startsWith('-') && !file) file = resolve(args[i]);
    else throw new Error('Usage: npm run symbolicate -- <report.txt> [--dsym <path>]');
  }
  if (!file) throw new Error('Usage: npm run symbolicate -- <report.txt> [--dsym <path>]');
  if (statSync(file).size > MAX_BYTES) throw new Error('The report file is larger than 1 MB');
  const reports = parseReports(readFileSync(file, 'utf8'));
  if (!reports.length) throw new Error('No report found. The text must hold a line such as "report crash 2026-12-20T10:11:12Z".');

  const findDWARF = dwarfFinder(dsym);
  const unresolved = new Map();
  for (const report of reports) {
    for (const [uuid, name] of printReport(report, findDWARF)) unresolved.set(uuid, name);
  }
  for (const [uuid, name] of unresolved) console.error(`\nNo dSYM found for ${name} ${uuid}. Pass its archive with --dsym.`);
  return unresolved.size ? 1 : 0;
}

if (process.argv[1]?.endsWith('symbolicate.mjs')) {
  try {
    process.exitCode = main(process.argv.slice(2));
  } catch (error) {
    console.error(error.code === 'ENOENT' && error.syscall?.startsWith('spawn')
      ? `${error.path} was not found. Run this on a Mac with Xcode.` : error.message);
    process.exitCode = 1;
  }
}
