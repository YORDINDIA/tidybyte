import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync, existsSync } from 'node:fs';
import { deflateRawSync, crc32 } from 'node:zlib';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  MAGIC, VERSION, BAND_COUNT, readZipEntry, buildFromSources, decodeBinary, sha256,
} from './build-places.mjs';

const here = path.dirname(fileURLToPath(import.meta.url));
const FIXTURE_SHA = 'ab102de3ee5cc0c2e0402266e10053532ce976a5e5e0b4bf391a1e66e38a5ae1';
const REAL_SHA = 'e32de7c20da0ded402bdd67be927ac2ed236dd1cd27a8cd2b7e110e2a8c8fc18';
const REAL_BIN = path.join(here, '..', '..', 'Tidybyte', 'Resources', 'Places', 'places-v1.bin');
const FIXTURE_BIN = path.join(here, '..', '..', 'TidybyteTests', 'Fixtures', 'places-fixture-v1.bin');
const MANIFEST = path.join(here, 'places.manifest.json');

function readFixtures() {
  const dir = path.join(here, 'fixtures');
  return {
    citiesText: readFileSync(path.join(dir, 'cities1000.txt'), 'utf8'),
    admin1Text: readFileSync(path.join(dir, 'admin1CodesASCII.txt'), 'utf8'),
    countryText: readFileSync(path.join(dir, 'countryInfo.txt'), 'utf8'),
  };
}

/** One GeoNames cities row with 19 tab-separated columns. */
function cityLine({ id, name, lat, lon, fclass = 'P', fcode = 'PPL', country = 'GH', pop = 1000, zone = 'Africa/Accra' }) {
  const cols = new Array(19).fill('');
  cols[0] = String(id);
  cols[1] = name;
  cols[2] = name;
  cols[4] = String(lat);
  cols[5] = String(lon);
  cols[6] = fclass;
  cols[7] = fcode;
  cols[8] = country;
  cols[14] = String(pop);
  cols[17] = zone;
  cols[18] = '2024-01-01';
  return cols.join('\t');
}

/** A minimal zip writer for the reader tests. `crc` overrides the real checksum. */
function makeZip(entries) {
  const records = [];
  const centrals = [];
  let offset = 0;
  for (const entry of entries) {
    const raw = Buffer.from(entry.data, 'utf8');
    const body = entry.method === 8 ? deflateRawSync(raw) : raw;
    const crc = entry.crc ?? crc32(raw);
    const name = Buffer.from(entry.name, 'utf8');

    const local = Buffer.alloc(30);
    local.writeUInt32LE(0x04034b50, 0);
    local.writeUInt16LE(20, 4);
    local.writeUInt16LE(entry.method, 8);
    local.writeUInt32LE(crc, 14);
    local.writeUInt32LE(body.length, 18);
    local.writeUInt32LE(raw.length, 22);
    local.writeUInt16LE(name.length, 26);
    const record = Buffer.concat([local, name, body]);

    const central = Buffer.alloc(46);
    central.writeUInt32LE(0x02014b50, 0);
    central.writeUInt16LE(20, 4);
    central.writeUInt16LE(20, 6);
    central.writeUInt16LE(entry.method, 10);
    central.writeUInt32LE(crc, 16);
    central.writeUInt32LE(body.length, 20);
    central.writeUInt32LE(raw.length, 24);
    central.writeUInt16LE(name.length, 28);
    central.writeUInt32LE(offset, 42);
    centrals.push(Buffer.concat([central, name]));

    records.push(record);
    offset += record.length;
  }
  const directory = Buffer.concat(centrals);
  const end = Buffer.alloc(22);
  end.writeUInt32LE(0x06054b50, 0);
  end.writeUInt16LE(entries.length, 8);
  end.writeUInt16LE(entries.length, 10);
  end.writeUInt32LE(directory.length, 12);
  end.writeUInt32LE(offset, 16);
  return Buffer.concat([...records, directory, end]);
}

test('fixture keeps 9 rows and drops non-populated and nameless rows', () => {
  const { rows, dropped } = buildFromSources(readFixtures());
  assert.equal(rows.length, 9);
  assert.deepEqual(dropped, { feature: 4, noName: 1 });
  const names = rows.map((row) => row.name);
  for (const gone of ['Paris 1er Arrondissement', 'Hameau Ferme', 'Ruinas Abandonadas', 'Torre Destruida']) {
    assert.ok(!names.includes(gone), gone);
  }
});

test('header holds magic, version, row count and band count', () => {
  const { buffer, rows } = buildFromSources(readFixtures());
  assert.equal(buffer.toString('latin1', 0, 4), MAGIC);
  assert.equal(buffer.readUInt32LE(4), VERSION);
  assert.equal(buffer.readUInt32LE(8), rows.length);
  assert.equal(buffer.readUInt32LE(12), BAND_COUNT);
});

test('band table has 182 monotonic values ending at the row count', () => {
  const { buffer, rows } = buildFromSources(readFixtures());
  const { bandStarts } = decodeBinary(buffer);
  assert.equal(bandStarts.length, BAND_COUNT + 1);
  assert.equal(bandStarts[0], 0);
  assert.equal(bandStarts[bandStarts.length - 1], rows.length);
  for (let i = 1; i < bandStarts.length; i++) assert.ok(bandStarts[i] >= bandStarts[i - 1], `band ${i}`);
});

test('duplicate names share one entry in the name pool', () => {
  const { buffer } = buildFromSources(readFixtures());
  const first = buffer.indexOf('Dupe Town');
  assert.ok(first >= 0);
  assert.equal(buffer.indexOf('Dupe Town', first + 1), -1);
});

test('build fails on an unknown time zone', () => {
  const citiesText = cityLine({ id: 1, name: 'Nowhere', lat: 1, lon: 1, zone: 'Mars/Olympus' });
  assert.throws(() => buildFromSources({ ...readFixtures(), citiesText }), /unknown time zone/);
});

test('binary round trip keeps every row', () => {
  const { buffer, rows } = buildFromSources(readFixtures());
  const pick = (row) => ({
    name: row.name, latE5: row.latE5, lonE5: row.lonE5, population: row.population,
    country: row.country, admin1Key: row.admin1Key, zone: row.zone, feature: row.feature,
  });
  assert.deepEqual(decodeBinary(buffer).rows.map(pick), rows.map(pick));
});

test('zip reader returns stored and deflated entries', () => {
  const zip = makeZip([
    { name: 'a.txt', data: 'hello', method: 0 },
    { name: 'b.txt', data: 'x'.repeat(1000), method: 8 },
  ]);
  assert.equal(readZipEntry(zip, 'a.txt').toString('utf8'), 'hello');
  assert.equal(readZipEntry(zip, 'b.txt').toString('utf8'), 'x'.repeat(1000));
});

test('zip reader rejects a CRC mismatch', () => {
  const zip = makeZip([{ name: 'a.txt', data: 'hello', method: 0, crc: 0xdeadbeef }]);
  assert.throws(() => readZipEntry(zip, 'a.txt'), /crc/i);
});

test('fixture build matches the golden hash', () => {
  assert.equal(sha256(buildFromSources(readFixtures()).buffer), FIXTURE_SHA);
  assert.equal(sha256(readFileSync(FIXTURE_BIN)), FIXTURE_SHA);
});

test('committed places-v1.bin matches the manifest output hash', { skip: !existsSync(REAL_BIN) }, () => {
  assert.equal(sha256(readFileSync(REAL_BIN)), REAL_SHA);
  assert.ok(readFileSync(MANIFEST, 'utf8').includes(REAL_SHA));
});
