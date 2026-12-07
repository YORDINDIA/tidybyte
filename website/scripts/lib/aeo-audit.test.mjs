import test from "node:test";
import assert from "node:assert/strict";
import { fileURLToPath } from "node:url";
import { createServer } from "vite";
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

// Exercise the same source modules Astro renders, including their raw HTML imports.
test("machine-readable website routes", async (t) => {
  const server = await createServer({
    root: fileURLToPath(new URL("../../", import.meta.url)),
    configFile: false,
    appType: "custom",
    server: { middlewareMode: true, hmr: false, watch: null },
    optimizeDeps: { noDiscovery: true, include: [] },
  });
  t.after(() => server.close());
  const { contentFor, htmlToMarkdown, stripBodyH1 } = await server.ssrLoadModule("/src/lib/llms.ts");

  await t.test("Markdown alternates preserve all non-title lines around the source H1", () => {
    const blocks = ["", "<p>Release announcement.</p>", "<h2>Details</h2><p>More text.</p>", "<h3>Next</h3><ul><li>Read on.</li></ul>"];
    for (const before of blocks) {
      for (const after of blocks) {
        for (const heading of ["", "<h1>Body title</h1>", '<h1 class="hero">A <em>title</em> &amp; more</h1>']) {
          const converted = stripBodyH1(htmlToMarkdown(before + heading + after));
          const markdown = "# Page title\n\n" + converted;
          const lines = markdown.split("\n").filter(Boolean);
          const remaining = htmlToMarkdown(before + after).split("\n").filter(Boolean);
          assert.deepEqual(lines, ["# Page title", ...remaining], before + heading + after);
          assert.doesNotMatch(converted, /\n{3,}/);
        }
      }
    }
  });

  await t.test("blog sections preserve inline markup, literal placeholders and ordinary disclosures", async () => {
    const { renderBlogSections } = await server.ssrLoadModule("/src/lib/blog-sections.ts");
    const ordinary = "<details><summary>Other</summary>Additional text</details>";
    const comment = '<!-- <a href="#untouched">example</a> -->';
    for (const label of ["A &amp; B", "<em>$&amp;</em>", "{{ANSWER}}", "{{ITEMS}}"]) {
      const toc = `<ol data-blog-toc><li><a href='#item'>${label}</a>${comment}</li></ol>`;
      const question = `<details data-blog-faq><summary>${label}</summary>${ordinary}${toc}</details>`;
      const rendered = renderBlogSections(question);
      assert.ok(rendered.includes(`<summary class="faq-summary">${label}\n`));
      assert.ok(rendered.includes(`<a href='#item' class="link decoration-1">${label}</a>${comment}`));
      assert.ok(rendered.includes(ordinary));
      assert.equal(renderBlogSections(rendered), rendered);
    }
  });

  await t.test("standalone FAQ answers normalize apostrophes from the visible wording", async () => {
    const { pageFaqScript } = await server.ssrLoadModule("/src/lib/page-schema.ts");
    for (const apostrophe of ["'", "’", "&rsquo;", "&#8217;"]) {
      for (const term of ["iPad", "<em>Mac</em>"]) {
        const body = `<details data-page-faq><summary>What’s new?</summary><p>${term}${apostrophe}s features.</p></details>`;
        const script = pageFaqScript(body).match(/<script[^>]*>([\s\S]*?)<\/script>/)[1];
        const [item] = JSON.parse(script).mainEntity;
        assert.equal(item.name, "What’s new?");
        assert.equal(item.acceptedAnswer.text, term.replace(/<[^>]+>/g, "") + "'s features.");
      }
    }
  });

  await t.test("article download cards preserve the authored text and tool destination", async () => {
    const { renderBlogSections } = await server.ssrLoadModule("/src/lib/blog-sections.ts");
    for (const indent of ["", "    "]) {
      for (const slug of ["photo-cleaner", "storage-cleaner"]) {
        const link = `<a href="/${slug}" class="btn-ghost">See <em>how</em></a>`;
        const card = `${indent}<section data-blog-download class="clay-card"><h2>Try it</h2><p>Free &amp; private.</p>${link}</section>`;
        const html = renderBlogSections(card);
        assert.equal((html.match(/https:\/\/apps\.apple\.com\/app\/id6775769763/g) || []).length, 1);
        assert.ok(html.includes(link));
        assert.ok(html.includes(`\n${indent}  <h2 class="text-xl font-semibold text-ink">Try it</h2>`));
        assert.ok(html.includes(">Free &amp; private.</p>"));
        assert.equal(renderBlogSections(html), html);
      }
    }
  });

  await t.test("article typography follows direct children and preserves explicit styles", async () => {
    const { renderBlogSections } = await server.ssrLoadModule("/src/lib/blog-sections.ts");
    const tags = ["h2", "p", "h3", "ul"];
    const nested = "<aside><p>Nested copy</p></aside>";
    for (let mask = 0; mask < 2 ** tags.length; mask++) {
      const children = tags.map((tag, i) => {
        const style = mask & (1 << i) ? ' class="custom"' : "";
        return `<${tag} id="item-${i}"${style}>Content</${tag}>`;
      });
      const body = children.join("") + nested;
      const ordinary = `<article>${body}</article>`;
      assert.equal(renderBlogSections(ordinary), ordinary);
      for (const [tag, spacing] of [["article", ""], ["section", ""], ["section", ' class="mt-12"']]) {
        const rendered = renderBlogSections(`<${tag}${spacing} data-blog-prose>${body}</${tag}>`);
        assert.ok(rendered.startsWith(tag === "article" ? '<article class="container-prose mx-auto max-w-prose">' : `<section${spacing}>`));
        assert.ok(rendered.includes(nested));
        for (const [i, tag] of tags.entries()) {
          const classes = rendered.match(new RegExp(`<${tag} id="item-${i}" class="([^"]+)"`))[1];
          assert.equal(classes === "custom", Boolean(mask & (1 << i)));
        }
        assert.equal(renderBlogSections(rendered), rendered);
      }
    }
  });

  await t.test("article table defaults follow the column and preserve explicit or nested markup", async () => {
    const { renderBlogSections } = await server.ssrLoadModule("/src/lib/blog-sections.ts");
    const inner = '<!-- example: <td> --><table><tr><td>Nested</td></tr></table>';
    for (let width = 1; width <= 5; width++) {
      for (let overridden = 0; overridden < 2 ** width; overridden++) {
        const row = Array.from({ length: width }, (_, i) => {
          const attributes = overridden & (1 << i) ? ' class="custom"' : "";
          return `<td headers="c${i}"${attributes}>${i === 0 ? inner : i}</td>`;
        });
        const table = (cells) => `<table aria-label='Comparison'><tbody><tr>${cells.join("")}</tr></tbody></table>`;
        const styled = row.map((cell, i) => {
          if (overridden & (1 << i)) return cell;
          const padding = i === width - 1 ? "py-3" : "py-3 pr-4";
          return cell.replace(">", ` class="${padding} border-t border-hairline px-3 py-2.5 align-top">`);
        });
        assert.equal(renderBlogSections(table(row)), table(row));
        assert.equal(renderBlogSections(`<template data-blog-table>${table(row)}</template>`), table(styled));
      }
    }
  });

  // PR #30, discussions 4605609350 and 4605609421.
  const attributes = ['aria-hidden="true"', "ARIA-HIDDEN='TRUE'", 'title="1 > 0" aria-hidden=true'];
  await t.test("removing decorative subtrees preserves word and punctuation boundaries", () => {
    for (const attrs of attributes) {
      const hidden = [`<img ${attrs}>`, `<i ${attrs}/>`];
      for (const tag of ["span", "em", "i"]) {
        for (let depth = 0; depth <= 3; depth++) {
          const child = `<${tag}>`.repeat(depth) + "decoration" + `</${tag}>`.repeat(depth);
          hidden.push(`<${tag} ${attrs}>${child}</${tag}>`);
        }
      }
      for (const subtree of hidden) {
        for (const [before, after, expected] of [
          ["keep", "reading", "keep reading"], ["keep ", "reading", "keep reading"],
          ["keep", " reading", "keep reading"], ["read", ".", "read."],
          ["(", "read", "(read"], ["read", ")", "read)"], ["", "read", "read"],
        ]) {
          const input = before + subtree + after;
          assert.equal(htmlToMarkdown(input), expected, input);
        }
      }
    }
  });

  await t.test("incomplete hidden subtrees fail before they can truncate the exported page", () => {
    for (const attrs of attributes) {
      for (const tag of ["span", "em", "i"]) {
        for (let depth = 0; depth <= 3; depth++) {
          const opening = `<${tag} ${attrs}>` + `<${tag}>`.repeat(depth);
          for (let closed = 0; closed <= depth; closed++) {
            const input = "visible intro " + opening + "hidden" + `</${tag}>`.repeat(closed) + " visible ending";
            assert.throws(() => htmlToMarkdown(input), /unclosed/i, input);
          }
        }
      }
    }
  });

  // PR #30, discussion 4605609357. Parenthesized details can contain commas.
  await t.test("the cleanup tool inventory matches its count and includes the tools announced in the changelog", async () => {
    const { GET } = await server.ssrLoadModule("/src/pages/llms.txt.ts");
    const index = await GET().text();
    const match = index.match(/(\w+) focused tools\s*—\s*([^—]+?)\s*—/);
    assert.ok(match, "expected the cleanup tool inventory in /llms.txt");
    const [, count, description] = match;
    const listed = description.replace(/\([^()]*\)/g, "").split(/,\s*(?:and\s+)?/).map((name) => name.trim());
    assert.equal(new Set(listed).size, listed.length, "tool names must be unique");
    const countWords = "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen twenty".split(" ");
    assert.ok([String(listed.length), countWords[listed.length]].includes(count),
      `/llms.txt claims ${count} tools but lists ${listed.length}: ${listed.join(", ")}`);
    const changelog = htmlToMarkdown(contentFor("/changelog")).toLowerCase();
    for (const name of ["screen recordings", "chat media", "text photos"]) {
      if (changelog.includes(name)) assert.ok(listed.includes(name), `missing announced tool: ${name}`);
    }
  });
});
