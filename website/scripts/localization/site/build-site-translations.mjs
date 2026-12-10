#!/usr/bin/env node
// Astro generates a component for each translated route before compiling the site.
// This file can also be run directly to check or regenerate the translations.
import { existsSync, mkdirSync, readFileSync, writeFileSync, readdirSync } from "node:fs";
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

// Each section groups the translations of its copy under the English source
// phrase. A language's own body dictionary can still supply an override.
function readSections(watch = () => {}) {
  const directory = join(translations, "sections");
  const sections = new Map();
  if (!existsSync(directory)) return sections;
  watch(directory);
  for (const name of readdirSync(directory).filter(name => name.endsWith(".json"))) {
    const file = join(directory, name);
    watch(file);
    for (const [key, values] of Object.entries(JSON.parse(readFileSync(file, "utf8")))) {
      if (sections.has(key)) throw new Error(`Duplicate home translation key in ${file}: ${key}`);
      sections.set(key, values);
    }
  }
  return sections;
}

export function readBodyTranslations(code, sections = readSections(), watch = () => {}) {
  const pairs = [];
  for (const [key, values] of sections) {
    if (Object.hasOwn(values, code)) pairs.push([key, values[code]]);
  }
  const file = join(translations, `${code}.json`);
  watch(file);
  return { ...Object.fromEntries(pairs), ...JSON.parse(readFileSync(file, "utf8")) };
}

export function buildSiteTranslations(languages, watch = () => {}) {
  watch(sourcePath);
  const source = readFileSync(sourcePath, "utf8").replace(/^<!-- PLACEHOLDER COPY[\s\S]*?-->\s*\n?/m, "");
  mkdirSync(output, { recursive: true });
  const sections = readSections(watch);
  for (const { code, slug } of languages) {
    const body = translate(source, readBodyTranslations(code, sections, watch), code);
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
