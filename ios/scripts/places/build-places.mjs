#!/usr/bin/env node
// Builds the offline place index (TBPL v1) from GeoNames. See README.md.
//
// Usage: node build-places.mjs --source-dir <dir> [--out <bin>] [--manifest <json>]
//
// Missing GeoNames files are downloaded into <dir>. A cities1000.txt file in
// <dir> is read instead of the zip (the test fixtures use this).

import { createHash } from 'node:crypto';
import { existsSync } from 'node:fs';
import { mkdir, readFile, writeFile } from 'node:fs/promises';
import { crc32, deflateRawSync, inflateRawSync } from 'node:zlib';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

export const MAGIC = 'TBPL';
export const VERSION = 1;
// Header band count. Band slots 0...180 hold start indices, plus one end value.
export const BAND_COUNT = 181;
const LAST_BAND = 179; // band = min(floor(lat) + 90, 179)
const HEADER_SIZE = 64;
const EXCLUDED_FEATURES = new Set(['PPLX', 'PPLH', 'PPLQ', 'PPLW']);
const CONTINENTS = new Set(['AF', 'AN', 'AS', 'EU', 'NA', 'OC', 'SA']);
export const BASE_URL = 'https://download.geonames.org/export/dump/';
export const LICENSE = 'CC BY 4.0';
export const ATTRIBUTION =
  'Place names: GeoNames (geonames.org), licensed under CC BY 4.0. The app filters and converts this data.';

const align8 = (x) => Math.ceil(x / 8) * 8;

// MARK: - Zip

function findEndOfCentralDirectory(zip) {
  for (let i = zip.length - 22; i >= Math.max(0, zip.length - 22 - 0xffff); i--) {
    if (zip.readUInt32LE(i) === 0x06054b50) return i;
  }
  throw new Error('not a zip archive');
}

// Reads one entry. Sizes and CRC come from the central directory, so data
// descriptors (flag bit 3) are fine. Zip64 and encrypted entries fail.
export function readZipEntry(zip, name) {
  const eocd = findEndOfCentralDirectory(zip);
  const count = zip.readUInt16LE(eocd + 10);
  const cdOffset = zip.readUInt32LE(eocd + 16);
  if (count === 0xffff || cdOffset === 0xffffffff) throw new Error('zip64 archives are not supported');
  let p = cdOffset;
  for (let i = 0; i < count; i++) {
    if (zip.readUInt32LE(p) !== 0x02014b50) throw new Error('bad central directory header');
    const flags = zip.readUInt16LE(p + 8);
    const method = zip.readUInt16LE(p + 10);
    const crc = zip.readUInt32LE(p + 16);
    const compressedSize = zip.readUInt32LE(p + 20);
    const size = zip.readUInt32LE(p + 24);
    const nameLength = zip.readUInt16LE(p + 28);
    const entryName = zip.toString('utf8', p + 46, p + 46 + nameLength);
    const localOffset = zip.readUInt32LE(p + 42);
    p += 46 + nameLength + zip.readUInt16LE(p + 30) + zip.readUInt16LE(p + 32);
    if (entryName !== name) continue;

    if (flags & 1) throw new Error(`${name}: encrypted entries are not supported`);
    if (zip.readUInt32LE(localOffset) !== 0x04034b50) throw new Error(`${name}: bad local header`);
    const start = localOffset + 30 + zip.readUInt16LE(localOffset + 26) + zip.readUInt16LE(localOffset + 28);
    const data = zip.subarray(start, start + compressedSize);
    if (data.length !== compressedSize) throw new Error(`${name}: truncated entry`);

    let out;
    if (method === 0) out = Buffer.from(data);
    else if (method === 8) out = inflateRawSync(data, { maxOutputLength: Math.max(size, 1) });
    else throw new Error(`${name}: unsupported compression method ${method}`);
    if (out.length !== size || crc32(out) !== crc) throw new Error(`${name}: size or CRC mismatch`);
    return out;
  }
  throw new Error(`${name} not found in archive`);
}

// MARK: - Sources

export function parseCountries(text) {
  const map = new Map();
  for (const line of text.split('\n')) {
    if (!line || line.startsWith('#')) continue;
    const [code, , , , , , , , continent] = line.split('\t');
    if (!/^[A-Z]{2}$/.test(code) || !CONTINENTS.has(continent)) {
      throw new Error(`countryInfo: bad row for "${code}"`);
    }
    map.set(code, continent);
  }
  return map;
}

export function parseAdmin1(text) {
  const map = new Map();
  for (const line of text.split('\n')) {
    const [key, name] = line.split('\t');
    if (key && name) map.set(key, name);
  }
  return map;
}

const timeZoneCache = new Map();
function isTimeZone(id) {
  if (!timeZoneCache.has(id)) {
    let valid = true;
    try {
      new Intl.DateTimeFormat('en-US', { timeZone: id });
    } catch {
      valid = false;
    }
    timeZoneCache.set(id, valid);
  }
  return timeZoneCache.get(id);
}

// Keeps feature class P rows except the excluded codes, and validates each
// time zone. Rows come back sorted by (band, lonE5, geonameid).
export function buildRows(citiesText, { admin1 }) {
  const rows = [];
  const dropped = { feature: 0, noName: 0 };
  for (const raw of citiesText.split('\n')) {
    const line = raw.replace(/\r$/, '');
    if (!line) continue;
    const c = line.split('\t');
    if (c.length < 18) throw new Error(`cities: short row "${c[0]}"`);
    const [idText, name, , , latText, lonText, featureClass, featureCode, country, , admin1Code, , , , popText, , , zone] = c;
    if (featureClass !== 'P') continue;
    if (EXCLUDED_FEATURES.has(featureCode)) {
      dropped.feature++;
      continue;
    }
    if (!name) {
      dropped.noName++;
      continue;
    }

    const id = Number(idText);
    const lat = Number(latText);
    const lon = Number(lonText);
    const population = Number(popText || 0);
    if (!Number.isInteger(id) || !(Math.abs(lat) <= 90) || !(Math.abs(lon) <= 180)) {
      throw new Error(`cities: bad id or coordinates in row ${idText}`);
    }
    if (!Number.isInteger(population) || population < 0 || population > 0xffffffff) {
      throw new Error(`cities: bad population in row ${idText}`);
    }
    if (!/^[A-Z]{2}$/.test(country)) throw new Error(`cities: bad country in row ${idText}`);
    if (!isTimeZone(zone)) throw new Error(`cities: row ${idText} has unknown time zone "${zone}"`);

    const admin1Key = admin1Code && admin1.has(`${country}.${admin1Code}`) ? `${country}.${admin1Code}` : null;
    rows.push({
      id,
      band: Math.min(Math.floor(lat) + 90, LAST_BAND),
      latE5: Math.round(lat * 1e5),
      lonE5: Math.round(lon * 1e5),
      population,
      country,
      admin1Key,
      zone,
      feature: featureCode,
      name,
    });
  }
  rows.sort((a, b) => a.band - b.band || a.lonE5 - b.lonE5 || a.id - b.id);
  return { rows, dropped };
}

// MARK: - Binary encoding

function encodeTables(rows, countries, admin1) {
  const countryCodes = [...new Set(rows.map((r) => r.country))].sort();
  const zones = [...new Set(rows.map((r) => r.zone))].sort();
  const features = [...new Set(rows.map((r) => r.feature))].sort();
  const admin1Keys = [...new Set(rows.map((r) => r.admin1Key).filter(Boolean))].sort();
  if (countryCodes.length >= 0xffff || zones.length >= 0xffff) throw new Error('too many countries or zones');
  if (features.length > 256) throw new Error('more than 256 feature codes');
  if (admin1Keys.length >= 0xffff) throw new Error('too many admin1 regions');

  const str = (s) => {
    const bytes = Buffer.from(s, 'utf8');
    if (bytes.length > 255) throw new Error(`table string too long: ${s}`);
    return Buffer.concat([Buffer.from([bytes.length]), bytes]);
  };
  const u16 = (v) => {
    const b = Buffer.alloc(2);
    b.writeUInt16LE(v);
    return b;
  };
  const parts = [u16(countryCodes.length)];
  for (const code of countryCodes) parts.push(str(code), str(countries.get(code) ?? ''));
  parts.push(u16(zones.length), ...zones.map(str));
  parts.push(u16(features.length), ...features.map(str));
  parts.push(u16(admin1Keys.length));
  for (const key of admin1Keys) {
    const name = admin1.get(key);
    if (!name) throw new Error(`admin1 name missing for ${key}`);
    parts.push(str(key), str(name));
  }
  return { bytes: Buffer.concat(parts), countryCodes, zones, features, admin1Keys };
}

export function encodeBinary(rows, countries, admin1) {
  const n = rows.length;
  const tables = encodeTables(rows, countries, admin1);

  // starts[k] is the first row with band >= k. starts[BAND_COUNT] is the end.
  const starts = new Uint32Array(BAND_COUNT + 1);
  let i = 0;
  for (let k = 0; k <= BAND_COUNT; k++) {
    while (i < n && rows[i].band < k) i++;
    starts[k] = i;
  }

  const pool = [];
  const poolOffsets = new Map();
  let poolLength = 0;
  const nameOffset = new Uint32Array(n);
  const nameLength = new Uint16Array(n);
  rows.forEach((row, index) => {
    const bytes = Buffer.from(row.name, 'utf8');
    if (bytes.length > 0xffff) throw new Error(`name too long: ${row.name}`);
    if (!poolOffsets.has(row.name)) {
      poolOffsets.set(row.name, poolLength);
      pool.push(bytes);
      poolLength += bytes.length;
    }
    nameOffset[index] = poolOffsets.get(row.name);
    nameLength[index] = bytes.length;
  });
  const poolBytes = Buffer.concat(pool);

  let off = HEADER_SIZE;
  const bandOff = off;
  off += (BAND_COUNT + 1) * 4;
  const place = (size) => {
    off = align8(off);
    const at = off;
    off += size;
    return at;
  };
  const latOff = place(4 * n);
  const lonOff = place(4 * n);
  const popOff = place(4 * n);
  const countryOff = place(2 * n);
  const admin1Off = place(2 * n);
  const zoneOff = place(2 * n);
  const featureOff = place(n);
  const nameOffOff = place(4 * n);
  const nameLenOff = place(2 * n);
  const tablesOff = place(tables.bytes.length);
  const poolOff = place(poolBytes.length);

  const buf = Buffer.alloc(off);
  buf.write(MAGIC, 0, 'ascii');
  buf.writeUInt32LE(VERSION, 4);
  buf.writeUInt32LE(n, 8);
  buf.writeUInt32LE(BAND_COUNT, 12);
  [bandOff, latOff, lonOff, popOff, countryOff, admin1Off, zoneOff, featureOff, nameOffOff, nameLenOff, tablesOff, poolOff]
    .forEach((value, k) => buf.writeUInt32LE(value, 16 + 4 * k));

  for (let k = 0; k <= BAND_COUNT; k++) buf.writeUInt32LE(starts[k], bandOff + 4 * k);
  const countryIndex = new Map(tables.countryCodes.map((code, k) => [code, k]));
  const zoneIndex = new Map(tables.zones.map((zone, k) => [zone, k]));
  const featureIndex = new Map(tables.features.map((code, k) => [code, k]));
  const admin1Index = new Map(tables.admin1Keys.map((key, k) => [key, k]));
  rows.forEach((row, r) => {
    buf.writeInt32LE(row.latE5, latOff + 4 * r);
    buf.writeInt32LE(row.lonE5, lonOff + 4 * r);
    buf.writeUInt32LE(row.population, popOff + 4 * r);
    buf.writeUInt16LE(countryIndex.get(row.country), countryOff + 2 * r);
    buf.writeUInt16LE(row.admin1Key ? admin1Index.get(row.admin1Key) : 0xffff, admin1Off + 2 * r);
    buf.writeUInt16LE(zoneIndex.get(row.zone), zoneOff + 2 * r);
    buf.writeUInt8(featureIndex.get(row.feature), featureOff + r);
    buf.writeUInt32LE(nameOffset[r], nameOffOff + 4 * r);
    buf.writeUInt16LE(nameLength[r], nameLenOff + 2 * r);
  });
  tables.bytes.copy(buf, tablesOff);
  poolBytes.copy(buf, poolOff);
  return { buffer: buf, tables };
}

// Decodes a TBPL v1 buffer. Used by the tests and to pick test coordinates.
export function decodeBinary(buf) {
  if (buf.toString('ascii', 0, 4) !== MAGIC) throw new Error('bad magic');
  if (buf.readUInt32LE(4) !== VERSION) throw new Error(`unsupported version ${buf.readUInt32LE(4)}`);
  const n = buf.readUInt32LE(8);
  if (buf.readUInt32LE(12) !== BAND_COUNT) throw new Error('bad band count');
  const at = (k) => buf.readUInt32LE(16 + 4 * k);
  const [bandOff, latOff, lonOff, popOff, countryOff, admin1Off, zoneOff, featureOff, nameOffOff, nameLenOff, tablesOff, poolOff] =
    Array.from({ length: 12 }, (_, k) => at(k));

  let p = tablesOff;
  const u16 = () => {
    const v = buf.readUInt16LE(p);
    p += 2;
    return v;
  };
  const str = () => {
    const len = buf[p];
    const s = buf.toString('utf8', p + 1, p + 1 + len);
    p += 1 + len;
    return s;
  };
  const countries = Array.from({ length: u16() }, () => ({ code: str(), continent: str() }));
  const zones = Array.from({ length: u16() }, () => str());
  const features = Array.from({ length: u16() }, () => str());
  const admin1 = Array.from({ length: u16() }, () => ({ key: str(), name: str() }));

  const bandStarts = Array.from({ length: BAND_COUNT + 1 }, (_, k) => buf.readUInt32LE(bandOff + 4 * k));
  const rows = [];
  for (let r = 0; r < n; r++) {
    const a1 = buf.readUInt16LE(admin1Off + 2 * r);
    rows.push({
      latE5: buf.readInt32LE(latOff + 4 * r),
      lonE5: buf.readInt32LE(lonOff + 4 * r),
      population: buf.readUInt32LE(popOff + 4 * r),
      country: countries[buf.readUInt16LE(countryOff + 2 * r)].code,
      admin1Key: a1 === 0xffff ? null : admin1[a1].key,
      zone: zones[buf.readUInt16LE(zoneOff + 2 * r)],
      feature: features[buf.readUInt8(featureOff + r)],
      name: buf.toString('utf8', poolOff + buf.readUInt32LE(nameOffOff + 4 * r), poolOff + buf.readUInt32LE(nameOffOff + 4 * r) + buf.readUInt16LE(nameLenOff + 2 * r)),
    });
  }
  return { rows, countries, zones, features, admin1, bandStarts };
}

// MARK: - Build

export function buildFromSources({ citiesText, admin1Text, countryText }) {
  const admin1 = parseAdmin1(admin1Text);
  const countries = parseCountries(countryText);
  const { rows, dropped } = buildRows(citiesText, { admin1 });
  const { buffer } = encodeBinary(rows, countries, admin1);
  return { buffer, rows, dropped };
}

export const sha256 = (buf) => createHash('sha256').update(buf).digest('hex');

// MARK: - CLI

async function fetchMissing(dir, name) {
  const target = path.join(dir, name);
  if (!existsSync(target)) {
    const res = await fetch(BASE_URL + name);
    if (!res.ok) throw new Error(`download ${name}: HTTP ${res.status}`);
    await writeFile(target, Buffer.from(await res.arrayBuffer()));
    console.log(`downloaded ${name}`);
  }
  return target;
}

function parseArgs(argv) {
  const args = {};
  for (let i = 0; i < argv.length; i += 2) {
    const key = argv[i];
    if (!key.startsWith('--') || argv[i + 1] === undefined) throw new Error(`bad argument: ${key}`);
    args[key.slice(2)] = argv[i + 1];
  }
  return args;
}

async function main(argv) {
  const scriptDir = path.dirname(fileURLToPath(import.meta.url));
  const args = parseArgs(argv);
  if (!args['source-dir']) {
    console.error('usage: node build-places.mjs --source-dir <dir> [--out <bin>] [--manifest <json>]');
    process.exit(2);
  }
  const dir = path.resolve(args['source-dir']);
  const outPath = path.resolve(args.out ?? path.join(scriptDir, '../../Tidybyte/Resources/Places/places-v1.bin'));
  const manifestPath = path.resolve(args.manifest ?? path.join(scriptDir, 'places.manifest.json'));
  await mkdir(dir, { recursive: true });

  const txtPath = path.join(dir, 'cities1000.txt');
  const citiesPath = existsSync(txtPath) ? txtPath : await fetchMissing(dir, 'cities1000.zip');
  const admin1Path = await fetchMissing(dir, 'admin1CodesASCII.txt');
  const countryPath = await fetchMissing(dir, 'countryInfo.txt');

  const citiesFile = await readFile(citiesPath);
  const citiesText = citiesPath.endsWith('.zip')
    ? readZipEntry(citiesFile, 'cities1000.txt').toString('utf8')
    : citiesFile.toString('utf8');
  const admin1File = await readFile(admin1Path);
  const countryFile = await readFile(countryPath);

  const { buffer, rows, dropped } = buildFromSources({
    citiesText,
    admin1Text: admin1File.toString('utf8'),
    countryText: countryFile.toString('utf8'),
  });

  await mkdir(path.dirname(outPath), { recursive: true });
  await writeFile(outPath, buffer);
  const input = (name, file) => ({ name, bytes: file.length, sha256: sha256(file) });
  const manifest = {
    format: `${MAGIC} v${VERSION}`,
    generator: 'ios/scripts/places/build-places.mjs',
    license: LICENSE,
    attribution: ATTRIBUTION,
    source: BASE_URL,
    inputs: [
      input(path.basename(citiesPath), citiesFile),
      input('admin1CodesASCII.txt', admin1File),
      input('countryInfo.txt', countryFile),
    ],
    output: { name: path.basename(outPath), bytes: buffer.length, sha256: sha256(buffer), rows: rows.length },
    dropped,
  };
  await writeFile(manifestPath, JSON.stringify(manifest, null, 2) + '\n');
  console.log(`wrote ${outPath} (${buffer.length} bytes, ${rows.length} rows)`);
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
  main(process.argv.slice(2)).catch((error) => {
    console.error(error.message);
    process.exit(1);
  });
}
