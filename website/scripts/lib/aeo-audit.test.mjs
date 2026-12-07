import test from "node:test";
import assert from "node:assert/strict";
import { inspectHtml, parseRobots } from "../aeo-audit.mjs";

// Regression 289b68c. Generate the input and its oracle from groups,
// including shared agents across groups and adjacent groups without a blank.
test("each agent receives all and only the rules in its groups", () => {
  for (const first of [["A"], ["A", "B"], ["B", "A", "C"], ["B", "B"]]) {
    for (const second of [["B"], ["A", "C"], ["C", "A", "B"]]) {
      for (const separator of ["\n", "\r\n", "\n\n", "\n# comment\n"]) {
        const expected = new Map();
        const lines = [];
        for (const [i, agents] of [first, second].entries()) {
          for (const agent of agents) {
            lines.push(`User-agent: ${agent}`);
          }
          for (const agent of new Set(agents)) {
            if (!expected.has(agent)) expected.set(agent, { allow: [], disallow: [] });
            expected.get(agent).allow.push(`/open${i}`);
            expected.get(agent).disallow.push(`/closed${i}`);
          }
          lines.push(`Allow: /open${i}`, `Disallow: /closed${i}`);
        }
        const input = lines.join(separator);
        assert.deepEqual(parseRobots(input), expected, input);
      }
    }
  }
});

test("inspectHtml reads raw answer-engine signals", () => {
  const html = `<!doctype html><html lang="en"><head>
    <title>TidyByte</title>
    <meta name="description" content="A long enough description for the audit to read from the raw document without relying on browser rendering or JavaScript at all.">
    <meta property="og:url" content="https://tidybyte.site/">
    <link rel="canonical" href="https://tidybyte.site/">
    <meta name="robots" content="index, follow">
    <script type="application/ld+json">{"@type":"WebSite"}</script>
    </head><body><aside data-quick-answer="true">Answer</aside></body></html>`;
  const signals = inspectHtml(html, "https://tidybyte.site");
  assert.equal(signals.title, "TidyByte");
  assert.equal(signals.hasQuickAnswer, true);
  assert.equal(signals.hasNoindex, false);
  assert.equal(signals.canonicalOriginMatches, true);
  assert.equal(signals.jsonLd.length, 1);
});
