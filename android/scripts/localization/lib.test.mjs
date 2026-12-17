import { test } from 'node:test';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { appendFileSync, cpSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  LOCALES,
  androidArgumentCount,
  assignNames,
  convertTranslation,
  escapeAndroid,
  iosToAndroid,
  pluralCategoriesFor,
  renderResources,
  slugify,
} from './lib.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));

test('escapes each special character', () => {
  assert.equal(escapeAndroid('a\\b'), 'a\\\\b');
  assert.equal(escapeAndroid("can't"), "can\\'t");
  assert.equal(escapeAndroid('say "hi"'), 'say \\"hi\\"');
  assert.equal(escapeAndroid('Apps & <tags>'), 'Apps &amp; &lt;tags&gt;');
  assert.equal(escapeAndroid('@string/x'), '\\@string/x');
  assert.equal(escapeAndroid('?attr'), '\\?attr');
  assert.equal(escapeAndroid('a @ b?'), 'a @ b?');
  assert.equal(escapeAndroid('tab\there'), 'tab\\there');
});

test('backslash is escaped before the escapes it adds', () => {
  assert.equal(escapeAndroid("\\'"), "\\\\\\'");
});

test('a string with a newline', () => {
  assert.equal(escapeAndroid('1. Save.\n2. Delete.\n\nDone.'), '1. Save.\\n2. Delete.\\n\\nDone.');
});

test('leading, trailing and repeated spaces survive', () => {
  assert.equal(escapeAndroid(' Favorites are kept.'), '\\u0020Favorites are kept.');
  assert.equal(escapeAndroid('Start here. '), 'Start here.\\u0020');
  assert.equal(escapeAndroid('a  b'), 'a\\u0020\\u0020b');
});

test('slugs: placeholders, punctuation, digits, keywords, length', () => {
  assert.equal(slugify('%lld selected · %@'), 'n_selected_x');
  assert.equal(slugify("Couldn't load"), 'couldn_t_load');
  assert.equal(slugify('Español'), 'espanol');
  assert.equal(slugify('1. TidyByte saves %@.'), 's_1_tidybyte_saves_x');
  assert.equal(slugify('Continue'), 's_continue');
  assert.equal(slugify('Default'), 's_default');
  assert.equal(slugify('New'), 's_new');
  assert.equal(slugify('word '.repeat(30)).length <= 60, true);
  assert.throws(() => slugify('日本語'), /No ASCII name/);
});

test('names: collisions get _2, _3', () => {
  const names = assignNames(['%@ %@', '%@ (%@)', '%@: %@', 'Delete', 'DELETE']);
  assert.deepEqual(names, { '%@ %@': 'x_x', '%@ (%@)': 'x_x_2', '%@: %@': 'x_x_3', Delete: 'delete', DELETE: 'delete_2' });
});

test('names: existing entries never change, new keys append, removed keys go', () => {
  const existing = { Delete: 'delete', Keep: 'keep', Gone: 'gone' };
  // "DELETE" sorts before "Delete" but must not take its name.
  const names = assignNames(['DELETE', 'Delete', 'Keep', 'Added'], existing);
  assert.deepEqual(names, { Delete: 'delete', Keep: 'keep', DELETE: 'delete_2', Added: 'added' });
  assert.deepEqual(Object.keys(names), ['Delete', 'Keep', 'DELETE', 'Added']);
});

test('names: a long colliding slug stays within 60 characters', () => {
  const long = 'a'.repeat(70);
  const names = assignNames([long, `${long}!`]);
  assert.equal(names[long].length, 60);
  assert.equal(names[`${long}!`], `${'a'.repeat(58)}_2`);
});

test('placeholders: single argument stays plain', () => {
  assert.equal(iosToAndroid('%@ available', 1), '%s available');
  assert.equal(iosToAndroid('%lld photos', 1), '%d photos');
  assert.equal(iosToAndroid('%llds left', 1), '%ds left');
});

test('placeholders: 2 or more arguments become positional', () => {
  assert.equal(iosToAndroid('%lld total · %lld removable · %@', 3), '%1$d total · %2$d removable · %3$s');
  assert.equal(iosToAndroid('%1$lld photo over %2$lld MB', 2), '%1$d photo over %2$d MB');
});

test('placeholders: reordered translations keep their argument', () => {
  // Already positional (Hindi in the catalog).
  assert.equal(convertTranslation('%@ of %lld', '%2$lld में से %1$@'), '%2$d में से %1$s');
  // Reordered without positions: positionalize() pins them first.
  assert.equal(convertTranslation('%@ of %lld', '%lld 中的 %@'), '%2$d 中的 %1$s');
  // Same order, plain.
  assert.equal(convertTranslation('%@ of %lld', '%@ von %lld'), '%1$s von %2$d');
});

test('placeholders: a literal % fails loudly', () => {
  assert.throws(() => iosToAndroid('50% done', 0), /Unsupported %/);
  assert.throws(() => iosToAndroid('100%% of %@', 1), /Unsupported %/);
  assert.throws(() => iosToAndroid('%2$lld of %@', 2), /Mixed/);
  assert.throws(() => androidArgumentCount('%s and %s'), /positional/);
  assert.throws(() => androidArgumentCount('%.1f MB'), /Unsupported %/);
  assert.equal(androidArgumentCount('%1$s and %2$d'), 2);
});

test('plurals: CLDR categories for ru, ar, ja, he', () => {
  assert.deepEqual(pluralCategoriesFor('ru'), ['one', 'few', 'many', 'other']);
  assert.deepEqual(pluralCategoriesFor('ar'), ['zero', 'one', 'two', 'few', 'many', 'other']);
  assert.deepEqual(pluralCategoriesFor('ja'), ['other']);
  assert.deepEqual(pluralCategoriesFor('he'), ['one', 'two', 'other']);
  assert.equal(LOCALES.find((locale) => locale.ios === 'he').folder, 'values-iw');
});

test('plurals: rendered with one item per category', () => {
  const render = (language, word) =>
    renderResources([
      { name: 'n_photos', value: Object.fromEntries(pluralCategoriesFor(language).map((c) => [c, `%d ${word}-${c}`])) },
    ]);
  assert.match(
    render('ru', 'фото'),
    /<plurals name="n_photos">\n {8}<item quantity="one">%d фото-one<\/item>\n {8}<item quantity="few">%d фото-few<\/item>\n {8}<item quantity="many">%d фото-many<\/item>\n {8}<item quantity="other">%d фото-other<\/item>\n {4}<\/plurals>/,
  );
  const arabic = render('ar', 'صورة');
  assert.deepEqual([...arabic.matchAll(/quantity="(\w+)"/g)].map((m) => m[1]), ['zero', 'one', 'two', 'few', 'many', 'other']);
  assert.deepEqual([...render('ja', '枚').matchAll(/quantity="(\w+)"/g)].map((m) => m[1]), ['other']);
});

test('drafts and untranslatable strings carry their attributes', () => {
  const xml = renderResources([
    { name: 'app_name', value: 'TidyByte', translatable: false },
    { name: 'platform_x', value: 'Moved to trash', draft: true },
  ]);
  assert.match(xml, /^<!-- Generated by scripts\/localization\/build.mjs. Do not edit. -->\n<resources xmlns:tools=/);
  assert.match(xml, /<string name="app_name" translatable="false">TidyByte<\/string>/);
  assert.match(xml, /<string name="platform_x" tools:ignore="MissingTranslation">Moved to trash<\/string>/);
});

/** Runs `fn` on a temp copy of the pipeline, its iOS inputs and the catalog. */
function withCopy(fn) {
  return () => {
    const root = mkdtempSync(join(tmpdir(), 'tb-strings-'));
    try {
      const repo = join(HERE, '..', '..', '..');
      const dir = join(root, 'android/scripts/localization');
      cpSync(HERE, dir, { recursive: true });
      mkdirSync(join(root, 'ios/scripts/localization'), { recursive: true });
      for (const file of ['plural-categories.mjs', 'format-placeholders.mjs']) {
        cpSync(join(repo, 'ios/scripts/localization', file), join(root, 'ios/scripts/localization', file));
      }
      const catalog = join(root, 'ios/Tidybyte/Resources/Localizable.xcstrings');
      cpSync(join(repo, 'ios/Tidybyte/Resources/Localizable.xcstrings'), catalog);
      const cwd = join(root, 'android');
      const run = (...args) => spawnSync(process.execPath, ['scripts/localization/build.mjs', ...args], { cwd, encoding: 'utf8' });
      fn({ run, dir, catalog, res: join(cwd, 'app/src/main/res') });
    } finally {
      rmSync(root, { recursive: true, force: true });
    }
  };
}

test('real build: plural categories, and --check detects drift on a temp copy', withCopy(({ run, res }) => {
  assert.equal(run().status, 0);
  assert.equal(run('--check').status, 0);

  // In these translations the phrase starts with the library total, followed by the reviewed count.
  for (const locale of ['bn', 'hi', 'gu', 'mr', 'ta', 'te', 'ml', 'kn', 'pa']) {
    const xml = readFileSync(join(res, 'values-' + locale, 'strings_ios.xml'), 'utf8');
    assert.match(xml, /name="n_of_n_reviewed">%2\$d[^<]*%1\$d/, locale);
    assert.match(xml, /name="n_of_n">%2\$d[^<]*%1\$d/, locale);
  }

  // A real catalog plural, as the build wrote it.
  const quantities = (folder) => {
    const xml = readFileSync(join(res, folder, 'strings_ios.xml'), 'utf8');
    const block = xml.match(/<plurals name="n_photos_x">[\s\S]*?<\/plurals>/)[0];
    return [...block.matchAll(/quantity="(\w+)">%1\$d[^<]* · %2\$s</g)].map((match) => match[1]);
  };
  assert.deepEqual(quantities('values-ru'), ['one', 'few', 'many', 'other']);
  assert.deepEqual(quantities('values-ar'), ['zero', 'one', 'two', 'few', 'many', 'other']);
  assert.deepEqual(quantities('values-ja'), ['other']);
  assert.deepEqual(quantities('values-iw'), ['one', 'two', 'other']);

  appendFileSync(join(res, 'values-ru/strings_ios.xml'), '<!-- hand edit -->\n');
  let result = run('--check');
  assert.equal(result.status, 1);
  assert.match(result.stderr, /DRIFT: app\/src\/main\/res\/values-ru\/strings_ios.xml/);

  assert.equal(run().status, 0);
  mkdirSync(join(res, 'values-he'));
  result = run('--check');
  assert.equal(result.status, 1);
  assert.match(result.stderr, /values-he/);
}));

test('en-overrides.json replaces English only; em dashes in English fail', withCopy(({ run, dir, catalog, res }) => {
  assert.equal(run().status, 0);
  const key = 'No savings — kept original';
  const english = readFileSync(join(res, 'values/strings_ios.xml'), 'utf8');
  assert.match(english, /<string name="no_savings_kept_original">No savings: kept original<\/string>/);
  assert.equal(english.includes('\u2014'), false);
  // translation-overrides.json replaces the catalog's German text (its em dash is removed there).
  const germanOverride = JSON.parse(readFileSync(join(dir, 'translation-overrides.json'), 'utf8')).de?.[key];
  const german = germanOverride ?? JSON.parse(readFileSync(catalog, 'utf8')).strings[key].localizations.de.stringUnit.value;
  assert.ok(
    readFileSync(join(res, 'values-de/strings_ios.xml'), 'utf8').includes(
      `<string name="no_savings_kept_original">${escapeAndroid(german)}</string>`,
    ),
  );

  const overridesPath = join(dir, 'en-overrides.json');
  const overrides = JSON.parse(readFileSync(overridesPath, 'utf8'));
  delete overrides[key];
  overrides['Copy saved (%@) — original kept'] = 'Copy saved. Original kept.';
  overrides['In iCloud.'] = 'Local.';
  overrides['Not a catalog key'] = 'x';
  writeFileSync(overridesPath, JSON.stringify(overrides));
  writeFileSync(join(dir, 'strings/swipe.json'), JSON.stringify({ swipe_hint: { draft: true, en: 'Left — delete' } }));

  const result = run('--check');
  assert.equal(result.status, 1);
  assert.match(result.stderr, /no_savings_kept_original .*em dash in English/);
  assert.match(result.stderr, /"Copy saved \(%@\) — original kept" \[en\] placeholders differ/);
  assert.match(result.stderr, /en-overrides.json: "In iCloud\." is in ios-specific.json/);
  assert.match(result.stderr, /en-overrides.json: "Not a catalog key" is not in the catalog/);
  assert.match(result.stderr, /strings\/swipe.json: swipe_hint: em dash in English/);
}));

test('translation overrides reject multiple plain Android placeholders', withCopy(({ run, dir }) => {
  const path = join(dir, 'translation-overrides.json');
  const overrides = JSON.parse(readFileSync(path, 'utf8'));
  overrides.de['%@ with TidyByte — a private, on-device photo cleanup app. %@'] = '%s mit %s';
  writeFileSync(path, JSON.stringify(overrides));
  const result = run('--check');
  assert.equal(result.status, 1);
  assert.match(result.stderr, /2 or more arguments must be positional/);
}));

test('iOS-only wording must be listed, and rewrites keep the iOS arguments', withCopy(({ run, dir }) => {
  const specificPath = join(dir, 'ios-specific.json');
  const platformPath = join(dir, 'strings/platform.json');
  const specific = JSON.parse(readFileSync(specificPath, 'utf8'));
  writeFileSync(specificPath, JSON.stringify(specific.filter((entry) => entry.ios !== 'Full Access')));
  const platform = JSON.parse(readFileSync(platformPath, 'utf8'));
  delete platform.platform_full_access;
  const photosOver = Object.keys(platform).find((name) => name.startsWith('platform_no_photos_over_n_mb'));
  platform[photosOver].en = 'No large photos are left to compress.';
  platform.platform_delete_n_items_from_photos = { draft: true, en: 'Move %d items to trash?' };
  writeFileSync(platformPath, JSON.stringify(platform));

  const result = run('--check');
  assert.equal(result.status, 1);
  assert.match(result.stderr, /"Full Access" has iOS wording; add it to ios-specific.json/);
  assert.match(result.stderr, new RegExp(`${photosOver}: placeholders differ from the iOS English`));
  assert.match(result.stderr, /platform_delete_n_items_from_photos: quantity must match the iOS key \(plural\)/);
}));

test('dropped iOS-only records are not generated into any strings_*.xml', () => {
  const records = JSON.parse(readFileSync(join(HERE, 'ios-specific.json'), 'utf8')).filter((record) => record.drop);
  const names = JSON.parse(readFileSync(join(HERE, 'ios-names.json'), 'utf8'));
  const res = join(HERE, '../../app/src/main/res');
  const generated = readdirSync(res)
    .filter((folder) => folder.startsWith('values'))
    .flatMap((folder) => readdirSync(join(res, folder))
      .filter((file) => /^strings_.*\.xml$/.test(file))
      .map((file) => readFileSync(join(res, folder, file), 'utf8')))
    .join('\n');
  assert.equal(records.length, 254);
  for (const record of records) {
    const name = names[record.ios];
    assert.ok(name, `no generated name for ${JSON.stringify(record.ios)}`);
    assert.equal(generated.includes(`name="${name}"`), false, `${name} is generated but its record is dropped`);
  }
});
