import test from "node:test";
import assert from "node:assert/strict";
import { inspectHtml, parseRobots } from "../aeo-audit.mjs";

test("parseRobots keeps explicit allow and disallow rules per crawler", () => {
  const policies = parseRobots("User-agent: GPTBot\nAllow: /\n\nUser-agent: CCBot\nDisallow: /private\n");
  assert.deepEqual(policies.get("GPTBot"), { allow: ["/"], disallow: [] });
  assert.deepEqual(policies.get("CCBot"), { allow: [], disallow: ["/private"] });
});

test("parseRobots applies one group to consecutive user-agent lines", () => {
  const policies = parseRobots("User-agent: GPTBot\nUser-agent: Google-Extended\nAllow: /\n");
  assert.deepEqual(policies.get("GPTBot"), { allow: ["/"], disallow: [] });
  assert.deepEqual(policies.get("Google-Extended"), { allow: ["/"], disallow: [] });
});

test("inspectHtml reads raw answer-engine signals", () => {
  const html = `<!doctype html><html lang="en"><head>
    <title>TidyByte</title>
    <meta name="description" content="A long enough description for the audit to read from the raw document without relying on browser rendering or JavaScript at all.">
    <meta property="og:url" content="https://tidybyte.yord.si/">
    <link rel="canonical" href="https://tidybyte.yord.si/">
    <meta name="robots" content="index, follow">
    <script type="application/ld+json">{"@type":"WebSite"}</script>
    </head><body><aside data-quick-answer="true">Answer</aside></body></html>`;
  const signals = inspectHtml(html, "https://tidybyte.yord.si");
  assert.equal(signals.title, "TidyByte");
  assert.equal(signals.hasQuickAnswer, true);
  assert.equal(signals.hasNoindex, false);
  assert.equal(signals.canonicalOriginMatches, true);
  assert.equal(signals.jsonLd.length, 1);
});
