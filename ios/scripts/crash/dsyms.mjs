// Shared by keep-dsyms.mjs and symbolicate.mjs: where dSYMs are kept and how
// their UUIDs are read. Tools run through execFile with an argument array, so no
// value from a report or a file name reaches a shell.
import { execFileSync } from 'node:child_process';
import { existsSync, readdirSync } from 'node:fs';
import { homedir } from 'node:os';
import { join, resolve } from 'node:path';

export const UUID = /^[0-9A-F]{8}(-[0-9A-F]{4}){3}-[0-9A-F]{12}$/;

/** Outside build/, which every archive overwrites. */
export function savedFolder() {
  return process.env.TIDYBYTE_DSYM_DIR
    ? resolve(process.env.TIDYBYTE_DSYM_DIR)
    : join(homedir(), 'Library', 'Application Support', 'TidyByte', 'dSYMs');
}

/** Tool output is text; a missing tool or a failure throws. */
export function run(tool, args) {
  return execFileSync(tool, args, { encoding: 'utf8', timeout: 60_000, maxBuffer: 16 * 1024 * 1024, stdio: ['ignore', 'pipe', 'pipe'] });
}

/** Every .dSYM at or below `path`. An .xcarchive or a folder of builds works too. */
export function findDSYMs(path, depth = 4) {
  if (path.endsWith('.dSYM')) return existsSync(path) ? [path] : [];
  if (depth < 0) return [];
  let entries;
  try {
    entries = readdirSync(path, { withFileTypes: true });
  } catch {
    return [];
  }
  // Links are not followed, so a loop is not possible.
  // `.partial-` is a copy that keep-dsyms.mjs did not finish.
  return entries.filter(entry => entry.isDirectory() && !entry.name.startsWith('.partial-'))
    .sort((a, b) => a.name.localeCompare(b.name))
    .flatMap(entry => findDSYMs(join(path, entry.name), depth - 1));
}

/** `[{ uuid, arch, dwarf }]` of one dSYM, from `dwarfdump --uuid`. */
export function readUUIDs(dsym) {
  return run('dwarfdump', ['--uuid', dsym]).split('\n').flatMap(line => {
    const match = /^UUID: ([0-9A-Fa-f-]{36}) \(([\w]+)\) (.+)$/.exec(line.trim());
    if (!match || !UUID.test(match[1].toUpperCase())) return [];
    return [{ uuid: match[1].toUpperCase(), arch: match[2], dwarf: match[3] }];
  });
}
