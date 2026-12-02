#!/usr/bin/env node
/**
 * OpenAEO-style live audit for the public answer-engine surface.
 *
 * Usage: npm run audit:aeo -- --url https://tidybyte.yord.si
 *
 * The audit uses raw HTTP responses. It does not require an API key or a
 * browser, so it catches the crawler-facing failures that a rendered page
 * check cannot see.
 */

import { resolve } from "node:path";
import { pathToFileURL } from "node:url";
import { existsSync, readFileSync } from "node:fs";

const DEFAULT_URL = "https://tidybyte.yord.si";
const AI_AGENTS = [
  "OAI-SearchBot",
  "ChatGPT-User",
  "GPTBot",
  "PerplexityBot",
  "Perplexity-User",
  "ClaudeBot",
  "Claude-SearchBot",
  "Claude-User",
  "anthropic-ai",
  "Google-Extended",
  "Applebot",
  "Applebot-Extended",
  "Bingbot",
  "Meta-ExternalAgent",
  "Bytespider",
  "CCBot",
];

function parseArgs(argv) {
  const urlIndex = argv.indexOf("--url");
  const distIndex = argv.indexOf("--dist");
  return {
    baseUrl: new URL(urlIndex >= 0 ? argv[urlIndex + 1] : DEFAULT_URL),
    distDir: distIndex >= 0 ? resolve(argv[distIndex + 1]) : null,
  };
}

export function parseRobots(text) {
  const groups = new Map();
  let agents = [];
  let groupHasRules = false;

  for (const rawLine of text.split(/\r?\n/)) {
    const line = rawLine.replace(/#.*/, "").trim();
    if (!line) {
      agents = [];
      groupHasRules = false;
      continue;
    }
    const separator = line.indexOf(":");
    if (separator < 0) continue;
    const key = line.slice(0, separator).trim().toLowerCase();
    const value = line.slice(separator + 1).trim();
    if (key === "user-agent") {
      if (groupHasRules) agents = [];
      agents.push(value);
      if (!groups.has(value)) groups.set(value, { allow: [], disallow: [] });
      continue;
    }
    if (!agents.length || !["allow", "disallow"].includes(key)) continue;
    groupHasRules = true;
    for (const agent of agents) groups.get(agent)[key].push(value);
  }
  return groups;
}

export function inspectHtml(html, origin) {
  const title = html.match(/<title>([\s\S]*?)<\/title>/i)?.[1]?.trim() ?? "";
  const description = html.match(/<meta\s+name="description"\s+content="([^"]*)"/i)?.[1] ?? "";
  const canonical = html.match(/<link\s+rel="canonical"\s+href="([^"]*)"/i)?.[1] ?? "";
  const ogUrl = html.match(/<meta\s+property="og:url"\s+content="([^"]*)"/i)?.[1] ?? "";
  const jsonLd = [...html.matchAll(/<script\s+type="application\/ld\+json">([\s\S]*?)<\/script>/gi)].map((match) => {
    try {
      return JSON.parse(match[1]);
    } catch {
      return null;
    }
  });
  const pageUrl = canonical ? new URL(canonical, origin) : null;
  return {
    title,
    description,
    canonical,
    ogUrl,
    hasQuickAnswer: /data-quick-answer/.test(html),
    hasNoindex: /<meta\s+name="robots"\s+content="[^"]*noindex/i.test(html),
    jsonLd,
    canonicalOriginMatches: pageUrl?.origin === origin,
  };
}

async function get(url) {
  const response = await fetch(url, { redirect: "follow" });
  return {
    url: response.url,
    status: response.status,
    contentType: response.headers.get("content-type") ?? "",
    text: await response.text(),
  };
}

function getFromDist(distDir, path) {
  const file = path === "/" ? "index.html" : path.slice(1);
  const filePath = resolve(distDir, file);
  if (!existsSync(filePath)) {
    return { url: `file://${filePath}`, status: 404, contentType: "", text: "" };
  }
  const contentType = file.endsWith(".html") ? "text/html" : file.endsWith(".txt") ? "text/plain" : "application/xml";
  return { url: `file://${filePath}`, status: 200, contentType, text: readFileSync(filePath, "utf8") };
}

function assert(condition, message, problems) {
  if (!condition) problems.push(message);
}

export async function audit(baseUrl, distDir = null) {
  const origin = baseUrl.origin;
  const paths = ["/", "/robots.txt", "/llms.txt", "/llms-full.txt", "/sitemap-index.xml"];
  const responses = new Map();
  for (const path of paths) {
    responses.set(path, distDir ? getFromDist(distDir, path) : await get(new URL(path, baseUrl)));
  }
  const problems = [];

  const page = responses.get("/");
  assert(page.status === 200, `home returned HTTP ${page.status}`, problems);
  assert(page.contentType.includes("text/html"), `home content type is ${page.contentType}`, problems);
  const signals = inspectHtml(page.text, origin);
  assert(signals.title.length > 0 && signals.title.length <= 65, "home title is missing or over 65 characters", problems);
  assert(signals.description.length >= 110 && signals.description.length <= 165, "home description is outside 110–165 characters", problems);
  assert(signals.canonicalOriginMatches, "home canonical points to another origin", problems);
  assert(signals.canonical === signals.ogUrl, "home canonical and og:url differ", problems);
  assert(!signals.hasNoindex, "home is noindex", problems);
  assert(signals.hasQuickAnswer, "home has no visible quick answer target", problems);
  assert(signals.jsonLd.length > 0 && signals.jsonLd.every(Boolean), "home has missing or invalid JSON-LD", problems);

  const robots = parseRobots(responses.get("/robots.txt").text);
  for (const agent of AI_AGENTS) {
    const policy = robots.get(agent);
    assert(policy?.allow.includes("/"), `robots.txt does not explicitly allow ${agent}`, problems);
    assert(!policy?.disallow.includes("/"), `robots.txt blocks ${agent}`, problems);
  }

  for (const path of ["/llms.txt", "/llms-full.txt"]) {
    const response = responses.get(path);
    assert(response.status === 200, `${path} returned HTTP ${response.status}`, problems);
    assert(response.contentType.includes("text/plain"), `${path} content type is ${response.contentType}`, problems);
  }
  assert(/https:\/\/tidybyte\.yord\.si\//.test(responses.get("/llms.txt").text), "llms.txt has no absolute site links", problems);
  assert(responses.get("/llms-full.txt").text.length > 5000, "llms-full.txt is unexpectedly short", problems);

  const sitemap = responses.get("/sitemap-index.xml");
  assert(sitemap.status === 200, `sitemap index returned HTTP ${sitemap.status}`, problems);
  assert(sitemap.contentType.includes("xml"), `sitemap index content type is ${sitemap.contentType}`, problems);
  for (const match of sitemap.text.matchAll(/<loc>([^<]+)<\/loc>/g)) {
    assert(new URL(match[1]).origin === origin, `sitemap contains another origin: ${match[1]}`, problems);
  }

  return { problems, signals, responses };
}

if (import.meta.url === pathToFileURL(resolve(process.argv[1])).href) {
  try {
    const { baseUrl, distDir } = parseArgs(process.argv.slice(2));
    const result = await audit(baseUrl, distDir);
    if (result.problems.length) {
      console.error(`AEO audit failed for ${baseUrl.origin}`);
      for (const problem of result.problems) console.error(`- ${problem}`);
      process.exitCode = 1;
    } else {
      console.log(`AEO audit passed for ${baseUrl.origin}`);
      console.log(`- title: ${result.signals.title}`);
      console.log(`- JSON-LD blocks: ${result.signals.jsonLd.length}`);
      console.log("- robots, llms.txt, llms-full.txt, sitemap, canonical, and raw HTML checks passed");
    }
  } catch (error) {
    console.error(`AEO audit could not fetch the site: ${error.message}`);
    process.exitCode = 1;
  }
}
