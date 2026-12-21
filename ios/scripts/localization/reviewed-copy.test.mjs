import assert from 'node:assert/strict';
import { copyFileSync, mkdirSync, mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { after, before, test } from 'node:test';
import { pathToFileURL } from 'node:url';
import { LANGUAGES } from './plural-categories.mjs';
import { argumentsMatch } from './format-placeholders.mjs';

// Exercise the real merge, including fallback, positionalization and CLDR variants,
// without touching the catalogs that refresh.sh subsequently syncs with Xcode.
let root, entries;
before(async () => {
  root = mkdtempSync(join(tmpdir(), 'reviewed-copy-'));
  const scripts = join(root, 'scripts/localization');
  mkdirSync(join(root, 'Tidybyte/Resources'), { recursive: true });
  const inputs = ['build-catalog.mjs', 'plural-categories.mjs', 'format-placeholders.mjs', 'catalog-keys.json',
    'translations/_app-shortcuts.json', 'translations/_plural-keys.json',
    ...LANGUAGES.filter(code => code !== 'en').map(code => 'translations/' + code + '.json')];
  for (const file of inputs) {
    const dest = join(scripts, file);
    mkdirSync(dirname(dest), { recursive: true });
    copyFileSync(new URL(file, import.meta.url), dest);
  }
  const { generateCatalogs } = await import(pathToFileURL(join(scripts, 'build-catalog.mjs')));
  generateCatalogs();
  entries = JSON.parse(readFileSync(join(root, 'Tidybyte/Resources/Localizable.xcstrings'), 'utf8')).strings;
});
after(() => { if (root) rmSync(root, { recursive: true, force: true }); });

function unit(key, code) {
  const value = entries[key]?.localizations[code]?.stringUnit;
  assert.equal(value?.state, 'translated', code + ': ' + key);
  return value.value;
}

function matching(pattern) {
  const keys = Object.keys(entries).filter(key => pattern.test(key));
  assert.ok(keys.length > 0, String(pattern));
  return keys;
}

function forms(key, code) {
  const { stringUnit, variations } = entries[key].localizations[code];
  const units = stringUnit ? [stringUnit] : Object.values(variations.plural).map(form => form.stringUnit);
  for (const value of units) assert.equal(value.state, 'translated', code + ': ' + key);
  return units.map(value => value.value);
}

test('pager directions and destructive choices have distinct localized labels', () => {
  for (const code of LANGUAGES) {
    const cmp = new Intl.Collator(code, { sensitivity: 'base', ignorePunctuation: true });
    const pairs = [['Previous', 'Next'], ['Discard', 'Cancel']];
    // PR #32 specifically reviewed the Gujarati frame control against navigation Back.
    if (code === 'gu') {
      // Back is an authored reference label; the system draws the navigation button.
      const { strings } = JSON.parse(readFileSync(new URL('translations/gu.json', import.meta.url), 'utf8'));
      assert.ok(strings.Back);
      assert.notEqual(cmp.compare(unit('Previous', code), strings.Back), 0, 'gu: Previous/Back');
    }
    for (const [first, second] of pairs) {
      assert.notEqual(cmp.compare(unit(first, code), unit(second, code)), 0, code + ': ' + first + '/' + second);
    }
  }
});

test('counted photo and item messages use the reviewed grammatical numbers', () => {
  function noun(key, code, category) {
    const form = entries[key].localizations[code].variations.plural[category].stringUnit;
    assert.equal(form.state, 'translated');
    assert.match(form.value, /^%lld /);
    return form.value.slice('%lld '.length);
  }
  const ar = new Intl.PluralRules('ar');
  for (let count = 0; count <= 202; count++) {
    const category = ar.select(count);
    if (category !== 'two' && category !== 'few') continue;
    const word = noun('%lld photos', 'ar', category);
    const adjective = category === 'two' ? 'نصيتان' : 'نصية';
    assert.equal(noun('%lld text photo', 'ar', category), word + ' ' + adjective, 'ar: ' + count);
  }
  // The Gujarati plural noun here is the exact one in the rendered count table.
  const gu = new Intl.PluralRules('gu').select(2);
  assert.ok(unit('Compressing Photos', 'gu').startsWith(noun('%lld photos', 'gu', gu) + ' '));
  for (const key of matching(/checked items/i)) {
    assert.ok(unit(key, 'gu').includes(noun('%lld items', 'gu', gu)), key);
  }
});

test('reduced-motion copy describes the reviewer making the decision before the photo fades', () => {
  const phrases = { de: 'deiner Entscheidung', es: 'Cuando decides', fr: 'votre choix',
    it: 'la tua scelta', 'pt-BR': 'você decide', ru: 'вашего решения' };
  // Both the original “a decided photo” string and its replacement share this prefix.
  for (const key of matching(/^Photos move less and do not tilt when you swipe\./)) {
    for (const [code, phrase] of Object.entries(phrases)) {
      assert.ok(unit(key, code).includes(phrase), code + ': ' + key);
    }
  }
});

test('swipe controls use the reviewed action, session and sort terminology', () => {
  for (const key of matching(/\bsessions?\b/i).filter(key => !/export|Google/i.test(key))) {
    assert.ok(unit(key, 'hi').includes('सेशन'), 'hi: ' + key);
  }
  const controls = [
    ['he', ['Resume Session', 'Ends the session and reviews pending deletions'], 'הפעלה'],
    ['pt-BR', ['Swipe Guide', 'Returns to the swipe home'], 'deslizes'],
    ['pa', ['Exit'], 'ਨਿਕਲੋ'], ['pa', ['Review Marked Items'], 'ਨਿਸ਼ਾਨਬੱਧ'],
    ['kn', ['Review Marked Items'], 'ಐಟಂಗಳನ್ನು'],
    ['es', matching(/^(Deletes the frames marked for deletion|The selected burst frames will be deleted)/), 'eliminar'],
    ['ru', ['Most Items'], 'Больше всего'], ['ar', ['Most Items'], 'أكبر عدد'],
  ];
  for (const [code, keys, term] of controls) {
    for (const key of keys) assert.ok(unit(key, code).includes(term), code + ': ' + key);
  }
});

test('cloud brand names and reviewed Photos terminology survive in every emitted form', () => {
  const glossary = JSON.parse(readFileSync(new URL('translations/_glossary.json', import.meta.url), 'utf8'));
  const policies = [
    [/Google Photos/, LANGUAGES, 'Google Photos'],
    [/Live Photos?/, ['zh-Hans'], 'Live Photo'],
    [/screenshots?/i, ['zh-Hans'], glossary.glossary.screenshot['zh-Hans']],
  ];
  for (const [pattern, codes, term] of policies) {
    for (const key of matching(pattern)) {
      for (const code of codes) {
        for (const text of forms(key, code)) {
          assert.ok(text.includes(term), code + ': ' + key);
          assert.ok(argumentsMatch(key, text), code + ': ' + key);
        }
      }
    }
  }
  assert.match(unit('Scan in Cleanup to estimate recoverable Google Photos storage.', 'es'), /\bAnaliza\b/);
  assert.match(unit('Google returned the same page twice, so the list is incomplete.', 'ko'), /Google이/);
  // PR #27 corrected these specific conflicting spellings for the media noun.
  for (const key of matching(/\bvideos?\b/i)) {
    for (const text of forms(key, 'gu')) assert.ok(!text.includes('વિડિઓ'), 'gu: ' + key);
    for (const text of forms(key, 'es')) assert.doesNotMatch(text, /\bvideos?\b/iu, 'es: ' + key);
  }
});

test('foreground interruption messages preserve the reviewed Bengali lifecycle term', () => {
  for (const key of matching(/stopped .* because it left the foreground\./)) {
    for (const code of LANGUAGES) {
      const text = unit(key, code);
      assert.ok(text.includes('TidyByte'), code + ': ' + key);
      assert.ok(argumentsMatch(key, text), code + ': ' + key);
      if (code === 'bn') assert.ok(text.includes('ফোরগ্রাউন্ড'), key);
    }
  }
});

test('batch summaries place completed and total counts in the order their language describes', () => {
  const totalFirst = new Set(['bn', 'gu', 'hi', 'ja', 'kn', 'ko', 'ml', 'mr', 'pa', 'ta', 'te']);
  const keys = ['Compressed %lld of %lld. %lld failed.', 'Converted %lld of %lld. %lld failed.'];
  for (const code of LANGUAGES) {
    for (const key of keys) {
      for (const template of forms(key, code)) {
        for (const [completed, failed] of [[0, 3], [2, 5], [8, 1], [12, 4]]) {
          const total = completed + failed;
          const args = [completed, total, failed];
          const ordered = [...template.matchAll(/%(?:(\d+)\$)?lld/g)]
            .map((match, index) => args[match[1] ? Number(match[1]) - 1 : index]);
          assert.deepEqual(ordered, totalFirst.has(code) ? [total, completed, failed] : args, code + ': ' + template);
        }
      }
    }
  }
});

test('right-to-left onboarding describes the same physical delete and keep directions as the swipe deck', () => {
  const key = 'Review one photo at a time. Swipe left to mark it for deletion, right to keep it, or up to choose an album. Nothing is deleted until you confirm.';
  const instructions = {
    ar: /يمينًا لتحديدها للحذف.*يسارًا للاحتفاظ/,
    he: /ימינה כדי לסמן למחיקה.*שמאלה כדי לשמור/,
    ur: /حذف کے لیے نشان لگانے کو دائیں.*رکھنے کو بائیں/,
  };
  for (const [language, expected] of Object.entries(instructions)) {
    assert.match(unit(key, language), expected, language);
  }
});

test('deselection and group unmarking describe removing the selection, not deleting a photo', () => {
  const deselectionKeys = ['Deselect All', 'Deselect %@', 'Deselect photo', 'Deselect video'];
  for (const [language, phrase] of [['or', /ଚୟନ ହଟାନ୍ତୁ/], ['ur', /انتخاب ختم کریں/]]) {
    for (const key of deselectionKeys) {
      const value = unit(key, language);
      assert.match(value, phrase, language + ': ' + key);
      assert.ok(argumentsMatch(key, value));
    }
  }
  const removal = {
    el: /Καταργεί τη σήμανση/,
    nl: /Verwijdert de markering/,
    or: /ଚିହ୍ନ ହଟାଏ/,
    ro: /Elimină marcajul/,
    ur: /سے نشان ہٹا/,
  };
  for (const [language, phrase] of Object.entries(removal)) {
    assert.match(unit('Unmarks every photo in this group', language), phrase, language);
  }
});
