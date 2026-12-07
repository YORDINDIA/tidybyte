#!/usr/bin/env node
// Astro generates a component for each translated route before compiling the site.
// This file can also be run directly to check or regenerate the translations.
import { mkdirSync, readFileSync, writeFileSync, readdirSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import { isKeepLiteral } from "./keep-literal.mjs";
import { isTranslatable, mapMarkupStrings } from "./markup-strings.mjs";

const here = dirname(fileURLToPath(import.meta.url));
const root = join(here, "..", "..", "..");
const sourcePath = join(root, "src", "components", "HomeMain.astro");
const translations = join(here, "site-translations");
const output = join(root, "src", "generated", "home");

function translate(source, map, code) {
  const unused = new Set(Object.keys(map));
  const missing = new Set();
  const body = mapMarkupStrings(source, (value, kind) => {
    const key = value.trim();
    if (!Object.hasOwn(map, key)) {
      if (isTranslatable(key) && !isKeepLiteral(key)) missing.add(key);
      return value;
    }
    unused.delete(key);
    if (kind === "attribute") return map[key];
    const leading = value.slice(0, value.length - value.trimStart().length);
    const trailing = value.slice(value.trimEnd().length);
    return `${leading}${map[key]}${trailing}`;
  });

  if (missing.size) throw new Error(`${code} missing translations:\n${[...missing].join("\n")}`);
  if (unused.size) console.warn(`${code} unused translations:\n${[...unused].join("\n")}`);
  return body;
}

export function buildSiteTranslations(languages, watch = () => {}) {
  watch(sourcePath);
  const source = readFileSync(sourcePath, "utf8").replace(/^<!-- PLACEHOLDER COPY[\s\S]*?-->\s*\n?/m, "");
  mkdirSync(output, { recursive: true });
  for (const { code, slug } of languages) {
    const file = join(translations, `${code}.json`);
    watch(file);
    const body = translate(source, JSON.parse(readFileSync(file, "utf8")), code);
    writeFileSync(join(output, `index.${slug}.astro`), body);
  }
}

const entry = process.argv[1];
if (import.meta.main ?? (entry && import.meta.resolve(pathToFileURL(entry).href) === import.meta.url)) {
  const codes = readdirSync(translations).filter((name) => /^[^.]+\.json$/.test(name));
  if (!codes.length) throw new Error("no body translation files found");
  buildSiteTranslations(codes.map((name) => {
    const code = name.slice(0, -".json".length);
    return { code, slug: code.toLowerCase() };
  }));
}
