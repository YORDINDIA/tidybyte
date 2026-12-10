import test from "node:test";
import assert from "node:assert/strict";
import { readBodyTranslations } from "./build-site-translations.mjs";
import { cpSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, rmSync, symlinkSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { spawnSync } from "node:child_process";
import { isTranslatable, mapMarkupStrings } from "./markup-strings.mjs";

test("visits visible text and accessible attributes without changing code or comments", () => {
  const source = '---\nconst title = "Hello";\n---\n<p title="Hello"> Hello </p><!-- Hello --><script>"Hello"</script><style>p{content:"Hello"}</style>';
  const seen = [];
  const result = mapMarkupStrings(source, (value, kind) => {
    seen.push([value.trim(), kind]);
    return value.replace("Hello", "Hola");
  });
  assert.deepEqual(seen.sort(), [["Hello", "attribute"], ["Hello", "text"]]);
  assert.ok(result.includes('<p title="Hola"> Hola </p>'));
  assert.ok(result.includes('const title = "Hello"'));
  assert.ok(result.includes('<!-- Hello --><script>"Hello"</script>'));
});

test("visits text that directly follows a comment or starts a chunk", () => {
  const seen = [];
  mapMarkupStrings("<!-- note -->Hello<p>World</p>", (value) => {
    seen.push(value);
    return value;
  });
  assert.deepEqual(seen.sort(), ["Hello", "World"]);
});

test("matches opaque blocks regardless of tag case and CRLF frontmatter", () => {
  const seen = [];
  mapMarkupStrings("<SCRIPT>const a = 'Hi';</SCRIPT><p>Shown</p>", (value) => {
    seen.push(value);
    return value;
  });
  assert.deepEqual(seen, ["Shown"]);

  const crlf = [];
  mapMarkupStrings("---\r\nconst t = 'Hidden';\r\n---\r\n<p>Shown</p>", (value) => {
    crlf.push(value);
    return value;
  });
  assert.deepEqual(crlf, ["Shown"]);
});

test("does not treat entity-only text as translatable", () => {
  assert.equal(isTranslatable("42 &middot;"), false);
  assert.equal(isTranslatable("42 ·"), false);
  assert.equal(isTranslatable("Hello &middot; world"), true);
});

test("visits text containing a greater-than sign as one string", () => {
  const seen = [];
  mapMarkupStrings("<p>More > less</p>", (value) => { seen.push(value); return value; });
  assert.deepEqual(seen, ["More > less"]);
});

function translationProject(t, template) {
  const root = mkdtempSync(join(tmpdir(), "site-translation-"));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const scripts = join(root, "scripts/localization/site");
  const dictionaries = join(scripts, "site-translations");
  mkdirSync(dictionaries, { recursive: true });
  for (const name of ["build-site-translations.mjs", "keep-literal.mjs", "markup-strings.mjs"]) {
    cpSync(new URL(name, import.meta.url), join(scripts, name));
  }
  mkdirSync(join(root, "src/components"), { recursive: true });
  writeFileSync(join(root, "src/components/HomeMain.astro"), template);
  const entry = join(root, "translation-tools");
  symlinkSync(scripts, entry, "dir");
  return {
    output: join(root, "src/generated/home"),
    section(name, strings) {
      const sections = join(dictionaries, "sections");
      mkdirSync(sections, { recursive: true });
      writeFileSync(join(sections, name + ".json"), JSON.stringify(strings));
    },
    dictionary(code, strings) {
      writeFileSync(join(dictionaries, code + ".json"), JSON.stringify(strings));
    },
    build() {
      return spawnSync(process.execPath, [join(entry, "build-site-translations.mjs")], { encoding: "utf8" });
    },
  };
}

// PR 5, discussion 4307208649. Exercise the actual build exit status. Each
// accessible attribute gets a separate key so a successful text-node lookup
// cannot mask a missing attribute translation.
test("every missing accessible or visible string fails the translation build", (t) => {
  const keys = ["Picture", "More information", "Open navigation", "Enter a name", "Continue"];
  const project = translationProject(t,
    '<main><img alt="Picture" title="More information"><input aria-label="Open navigation" placeholder="Enter a name"><p>Continue</p></main>');
  const complete = Object.fromEntries(keys.map((key, i) => [key, "Traduit " + i]));
  project.dictionary("fr", complete);
  const success = project.build();
  assert.equal(success.status, 0, success.stderr);
  for (const key of keys) {
    const partial = { ...complete };
    delete partial[key];
    project.dictionary("fr", partial);
    const run = project.build();
    assert.notEqual(run.status, 0, `accepted untranslated ${key}`);
    assert.ok((run.stdout + run.stderr).includes(key), `missing diagnostic for ${key}`);
  }
});

test("home section copy resolves per language with explicit overrides and missing-key diagnostics", (t) => {
  const key = "Review the photo";
  const project = translationProject(t, `<p>${key}</p>`);
  project.section("review", { [key]: { de: "Foto prüfen", fr: "Consulter la photo" } });
  project.dictionary("de", {});
  project.dictionary("fr", { [key]: "Vérifier la photo" });
  assert.equal(project.build().status, 0);
  assert.equal(readFileSync(join(project.output, "index.de.astro"), "utf8"), "<p>Foto prüfen</p>");
  assert.equal(readFileSync(join(project.output, "index.fr.astro"), "utf8"), "<p>Vérifier la photo</p>");
  project.section("review", { [key]: { fr: "Consulter la photo" } });
  const missing = project.build();
  assert.notEqual(missing.status, 0);
  assert.match(missing.stderr, /de missing translations:\nReview the photo/);
  project.section("second", { [key]: { de: "Foto prüfen" } });
  const duplicate = project.build();
  assert.notEqual(duplicate.status, 0);
  assert.match(duplicate.stderr, /Duplicate home translation key/);
});

// PR 5 retired a one-time inserter with stale Marathi, Gujarati, Punjabi
// and Tamil dictionaries. Exercise those key-set changes in the live builder.
test("a same-size stale dictionary cannot substitute old keys for new Duo copy", (t) => {
  const locales = ["mr", "gu", "pa", "ta"];
  const template = readFileSync(new URL("../../../src/components/HomeMain.astro", import.meta.url), "utf8");
  const project = translationProject(t, template);
  const sourceKeys = new Set();
  mapMarkupStrings(template, (value) => {
    if (isTranslatable(value.trim())) sourceKeys.add(value.trim());
    return value;
  });
  const maps = Object.fromEntries(locales.map(locale => [
    locale, readBodyTranslations(locale),
  ]));
  for (const locale of locales) project.dictionary(locale, maps[locale]);
  // Prefer the Duo copy and platform tagline involved in the review. Other
  // live strings keep the property applicable when that copy is rewritten.
  const active = [...sourceKeys].filter(key => Object.hasOwn(maps.mr, key));
  const keys = [...new Set([...active.filter(key => /iPhone Duo|^Free &middot; iPhone/.test(key)), ...active])].slice(0, 3);
  assert.equal(keys.length, 3);
  for (const locale of locales) {
    for (let mask = 0; mask < 2 ** keys.length; mask++) {
      const dictionary = { ...maps[locale] };
      for (const [i, key] of keys.entries()) {
        if (mask & (1 << i)) {
          dictionary[`Retired label ${i}`] = dictionary[key];
          delete dictionary[key];
        }
      }
      project.dictionary(locale, dictionary);
      const run = project.build();
      if (mask === 0) {
        assert.equal(run.status, 0, run.stderr);
        const output = readFileSync(join(project.output, `index.${locale}.astro`), "utf8");
        for (const key of keys) assert.ok(output.includes(maps[locale][key]), key);
      } else {
        assert.notEqual(run.status, 0, `${locale} accepted stale keys for mask ${mask}`);
        assert.ok(run.stderr.includes(`${locale} missing translations`), run.stderr);
        for (const [i, key] of keys.entries()) {
          if (mask & (1 << i)) assert.ok(run.stderr.includes(key), key);
        }
      }
    }
    project.dictionary(locale, maps[locale]);
  }
});

// PR 5, discussion 4307208660. Model language, language-region and
// language-script filenames on a case-sensitive checkout.
test("dictionary casing selects the input while generated route slugs are lowercase", (t) => {
  const project = translationProject(t, "<main><p>Welcome</p></main>");
  const codes = ["fr", "pt-BR", "zh-Hans", "sr-Latn", "es-MX"];
  for (const code of codes) project.dictionary(code, { Welcome: "Welcome for " + code });
  const run = project.build();
  assert.equal(run.status, 0, run.stderr);
  assert.deepEqual(readdirSync(project.output).sort(), codes.map((c) => `index.${c.toLowerCase()}.astro`).sort());
  for (const code of codes) {
    assert.equal(readFileSync(join(project.output, `index.${code.toLowerCase()}.astro`), "utf8"),
      `<main><p>Welcome for ${code}</p></main>`);
  }
});
