import { test } from 'node:test';
import assert from 'node:assert/strict';
import { escapeHtml } from '../../src/lib/escape-html.mjs';
import { articleTocItems, blogArticleScript, blogFaqScript } from '../../src/lib/blog-article.mjs';
import { sanitizeJsonLdTail } from '../../src/lib/evidence-claims.mjs';

test('escapes metadata for HTML and keeps JSON inside its script', () => {
  const heading = `A & <B> "quoted" 'text'`;
  assert.equal(escapeHtml(heading), 'A &amp; &lt;B&gt; &quot;quoted&quot; &#x27;text&#x27;');
  const meta = {
    route: '/blog/example', canonical: 'https://example.test/blog/example', ogImage: 'https://example.test/image.jpg',
    datePublished: '2026-06-13T00:00:00Z', dateModified: '2026-06-13',
    description: 'A </script> description', blog: { heading },
  };
  const script = blogArticleScript(meta);
  assert.equal((script.match(/<\/script>/g) ?? []).length, 1);
  const article = JSON.parse(script.match(/<script type="application\/ld\+json">([\s\S]*)<\/script>/)[1]);
  assert.equal(article.headline, heading);
  assert.equal(article.description, meta.description);
  assert.equal(article.mainEntityOfPage.url, meta.canonical);
  assert.equal(article.image, meta.ogImage);
  const override = JSON.parse(blogArticleScript({ ...meta, blog: { ...meta.blog, schemaHeadline: 'Editorial title' } })
    .match(/<script type="application\/ld\+json">([\s\S]*)<\/script>/)[1]);
  assert.equal(override.headline, 'Editorial title');
  assert.throws(() => blogArticleScript({ route: '/blog/incomplete' }));
});

// e48a648 and 7113987. Test the final JSON after both render passes.
test('article metadata round-trips as JSON with no literal markup delimiters', () => {
  const alphabet = ['A', '&', '<', '>', '"', "'", '\\', '\n', 'é', '🦊'];
  for (const left of alphabet) {
    for (const right of alphabet) {
      const heading = `Title ${left}${right}`;
      const meta = { route: '/blog/item', blog: { heading }, datePublished: '2026-01-01',
        dateModified: '2026-01-01', description: heading, canonical: '/blog/item', ogImage: '/item.jpg' };
      const script = sanitizeJsonLdTail(blogArticleScript(meta));
      const body = script.match(/<script type="application\/ld\+json">([\s\S]*)<\/script>/)[1];
      assert.ok(!body.includes('<'), heading);
      assert.equal(JSON.parse(body).headline, heading);
      assert.equal(JSON.parse(body).description, heading);
    }
  }
});

test('article FAQ schema preserves disclosure order, punctuation and inline text', () => {
  const ordinary = '<details><summary>Other details</summary>Other answer</details>';
  assert.equal(blogFaqScript(ordinary).trim(), '');
  assert.throws(() => blogFaqScript('<details><summary class="faq-summary">Q?</summary></details>'));
  for (const tag of ['em', 'strong', 'a']) {
    for (const [encoded, decoded] of [['&amp;', '&'], ['&#x2665;', '♥'], ['&lt;', '<']]) {
      const disclosures = Array.from({ length: 3 }, (_, i) =>
        `<details><summary class="faq-summary">Question ${i}?<!-- decorative icon -->` +
        '<svg aria-hidden="true"><title>Toggle</title></svg></summary>' +
        `<div><p>A <${tag}>${encoded}</${tag}> B.</p><p>Another<br>line.</p></div></details>`,
      );
      const result = blogFaqScript(ordinary + disclosures.join(''));
      const body = result.match(/<script type="application\/ld\+json">([\s\S]+?)<\/script>/)[1];
      assert.ok(!body.includes('<'));
      assert.deepEqual(JSON.parse(body).mainEntity.map((entry) => [entry.name, entry.acceptedAnswer.text]),
        disclosures.map((_, i) => [`Question ${i}?`, `A ${decoded} B. Another line.`]));
    }
  }
});


// The automatic contents list follows section moves and removals. Keep encoded
// labels in text nodes and use the exact ID of the heading as the destination.
test("article contents follow the selected, ordered headings and escape their visible labels", () => {
  const headings = [
    [`<h2 id="first">A &amp; <em>B</em></h2>`, '#first', "A &amp; B"],
    [`<h2 id="review">Editor’s "pick"<!-- end --><span aria-hidden="true">+</span></h2>`, '#review', "Editor’s &quot;pick&quot;"],
    [`<h2 id="photos">Today's photos</h2>`, '#photos', "Today&#x27;s photos"],
  ];
  for (let mask = 0; mask < 2 ** headings.length; mask++) {
    const selected = headings.filter((_, i) => mask & (1 << i));
    for (const order of [selected, [...selected].reverse()]) {
      const distractors = '<h3 id="sub">Subheading</h3><h2>No anchor</h2><h2 id="">Empty anchor</h2><h2 id="hidden" hidden>Hidden</h2>';
      const html = distractors + order.map(([source]) => source).join(distractors);
      const links = [...articleTocItems(html).matchAll(/<a href="([^"]+)" class="link decoration-1">(.*?)<\/a>/g)];
      assert.deepEqual(links.map(([, href, label]) => [href, label]), order.map(([, href, label]) => [href, label]));
    }
  }
});
