#!/usr/bin/env node
// Copies the dSYMs of an archive to a folder of their own per build, because
// `npm run archive` always writes the same build/archive and a crash report can
// only be symbolicated with the dSYM of the exact build that crashed.
//
//   node scripts/crash/keep-dsyms.mjs build/archive/Tidybyte.xcarchive
//
// Target: ~/Library/Application Support/TidyByte/dSYMs/<version>-<build>/
// (TIDYBYTE_DSYM_DIR overrides the parent). `npm run archive` runs this.
import { cpSync, existsSync, mkdirSync, mkdtempSync, renameSync, rmSync } from 'node:fs';
import { basename, join, resolve } from 'node:path';
import { findDSYMs, readUUIDs, run, savedFolder } from './dsyms.mjs';

const APP_DSYM = 'Tidybyte.app.dSYM';

function uuidsIn(folder) {
  return findDSYMs(folder).flatMap(readUUIDs).map(item => item.uuid).sort().join(',');
}

function versionField(archive, key) {
  const value = run('plutil', ['-extract', `ApplicationProperties.${key}`, 'raw', '-o', '-', join(archive, 'Info.plist')]).trim();
  // The value becomes a folder name.
  if (!/^\d+(\.\d+){0,3}$/.test(value)) throw new Error(`Unexpected ${key} in the archive: ${JSON.stringify(value)}`);
  return value;
}

function main(archive) {
  const source = join(archive, 'dSYMs');
  const app = findDSYMs(source).find(path => basename(path) === APP_DSYM);
  const appUUID = app && readUUIDs(app)[0]?.uuid;
  if (!appUUID) throw new Error(`No ${APP_DSYM} with a UUID in ${source}`);
  const name = `${versionField(archive, 'CFBundleShortVersionString')}-${versionField(archive, 'CFBundleVersion')}`;
  const uuids = uuidsIn(source);
  const root = savedFolder();

  // A second archive of the same version and build has other UUIDs. Either one
  // may be the build that shipped, so it gets its own folder.
  for (const target of [join(root, name), join(root, `${name}-${appUUID}`)]) {
    if (existsSync(target)) {
      if (uuidsIn(target) === uuids) return target;
      continue;
    }
    mkdirSync(root, { recursive: true });
    const partial = mkdtempSync(join(root, '.partial-'));
    try {
      cpSync(source, join(partial, 'dSYMs'), { recursive: true, verbatimSymlinks: true });
      renameSync(join(partial, 'dSYMs'), target);
    } finally {
      rmSync(partial, { recursive: true, force: true });
    }
    return target;
  }
  throw new Error(`${name} is already kept with other UUIDs, and so is ${name}-${appUUID}. Nothing was overwritten.`);
}

const [archive, ...rest] = process.argv.slice(2);
if (!archive || rest.length) {
  console.error('Usage: node scripts/crash/keep-dsyms.mjs <path.xcarchive>');
  process.exit(1);
}
try {
  console.log(`dSYMs kept in ${main(resolve(archive))}`);
} catch (error) {
  console.error(`Could not keep the dSYMs: ${error.message}`);
  process.exit(1);
}
