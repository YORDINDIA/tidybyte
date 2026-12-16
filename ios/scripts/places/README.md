# Place index

`build-places.mjs` builds `Tidybyte/Resources/Places/places-v1.bin` from the GeoNames `cities1000` dataset. The app reads the file with `PlaceIndex.swift`.

## Rebuild

```
node ios/scripts/places/build-places.mjs --source-dir <empty-or-cache-dir>
```

The script downloads missing source files into `--source-dir`. It writes the binary to `ios/Tidybyte/Resources/Places/places-v1.bin` and the hashes to `places.manifest.json`. Node 22.12 or later is required. The script has no npm dependencies.

Fixture mode: pass `--source-dir ios/scripts/places/fixtures` to build the 9-row test fixture. Write its output outside this folder, or to `ios/TidybyteTests/Fixtures/`.

## Test

```
node --test ios/scripts/places/build-places.test.mjs
```

## License

GeoNames data is licensed under CC BY 4.0 (https://creativecommons.org/licenses/by/4.0/). The app shows this attribution in Settings, under Acknowledgements:

"Place names: GeoNames (geonames.org), licensed under CC BY 4.0. The app filters and converts this data."

## Format

TBPL v1: a 64-byte little-endian header, then 8-byte-aligned column sections (latitude, longitude, population, country, admin1, zone, feature, name offsets and lengths), lookup tables, and a deduplicated UTF-8 name pool. Each latitude band of 1 degree has a start index in the band table. The Swift reader validates every section before use.
