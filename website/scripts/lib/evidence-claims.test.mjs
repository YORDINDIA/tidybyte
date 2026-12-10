import test from "node:test";
import assert from "node:assert/strict";
import { parse, TEXT_NODE } from "ultrahtml";
import { querySelectorAll } from "ultrahtml/selector";
import { sanitizeEvidenceHtml, sanitizeEvidenceText } from "../../src/lib/evidence-claims.mjs";

test("sanitizes unsupported evidence claims and preserves product reports", () => {
  const text = "A 2024 survey found that 30% of libraries contain duplicates. The app reports the actual result for each file.";
  const sanitized = sanitizeEvidenceText(text);
  assert.match(sanitized, /Results vary by library/);
  assert.match(sanitized, /The app reports the actual result/);
  assert.doesNotMatch(sanitized, /2024 survey|30%/);
});

test("preserves headings while sanitizing authored HTML", () => {
  const html = "<h1>The best photo cleaner</h1><p>Users report clearing 500 screenshots in five minutes.</p>";
  const sanitized = sanitizeEvidenceHtml(html);
  assert.match(sanitized, /<h1>The best photo cleaner<\/h1>/);
  assert.match(sanitized, /Results vary by library/);
  assert.doesNotMatch(sanitized, /500 screenshots/);
});

// 7113987. The same unsupported quantity is neutralized for each supported
// attribution, while already-neutral product instructions and headings survive.
test("authored claim amounts and attribution do not leak into rendered body copy", () => {
  for (const attribution of ["Users reported", "We tested", "A survey found"]) {
    for (const amount of [0, 1, 500, 999999]) {
      const claim = `${attribution} ${amount} duplicate photos.`;
      const instruction = "Choose the items you want to keep.";
      const title = `<h2>Review ${amount} photos</h2>`;
      const expected = sanitizeEvidenceText(claim);
      assert.match(expected, /Results vary by library/);
      assert.ok(!expected.includes(String(amount)));
      const body = `<p>${claim} ${instruction}</p>`;
      assert.equal(sanitizeEvidenceHtml(title + body), `${title}<p>${expected} ${instruction}</p>`);
      assert.equal(sanitizeEvidenceText(expected), expected);
    }
  }
});

function textOf(node) {
  return node.type === TEXT_NODE ? node.value : (node.children ?? []).map(textOf).join("");
}

// PR #60, r4776755026. Inline presentation must not change which visible
// claim is checked, or move a separate link into the replacement sentence.
test("inline claims change once while headings and unrelated links retain their text and destinations", () => {
  const guide = '<a href="/guide">the guide</a>';
  const support = '<a href="/support">support</a>';
  const expected = sanitizeEvidenceText("Users reported 500 duplicate photos.");
  assert.match(expected, /^Results vary by library/);
  const claims = [
    "Users reported 500 duplicate photos.",
    '<strong>Users reported 500 duplicate photos.</strong>',
    '<em>TidyByte is the best option.</em>',
    '<a href="/comparison">TidyByte is the best option.</a>',
    'Users <strong>reported <em>500</em></strong> duplicate photos.',
    'TidyByte is <em>the <strong>best</strong></em> option.',
  ];
  for (const claim of claims) {
    for (const level of [1, 2, 3, 4, 5, 6]) {
      const heading = `<h${level} id="title">The <em>best</em> option</h${level}>`;
      const source = heading + `<p>See ${guide}. ${claim} Open ${support}.</p>`;
      const sanitized = sanitizeEvidenceHtml(source);
      const doc = parse(sanitized);
      const [title] = querySelectorAll(doc, `h${level}#title`);
      assert.equal(textOf(title), "The best option", source);
      assert.equal(querySelectorAll(title, "em").length, 1, source);
      const paragraphs = querySelectorAll(doc, "p");
      assert.deepEqual(paragraphs.map(textOf), [`See the guide. ${expected} Open support.`], source);
      const anchors = querySelectorAll(doc, "a").map(a => [a.attributes.href, textOf(a)]);
      const comparison = claim.startsWith("<a") ? [["/comparison", expected]] : [];
      assert.deepEqual(anchors, [["/guide", "the guide"], ...comparison, ["/support", "support"]], source);
      assert.equal(sanitizeEvidenceHtml(sanitized), sanitized, source);
    }
  }
});

test("fractional storage savings claims are neutralized without changing ordinary numbers or on-device instructions", () => {
  const expected = sanitizeEvidenceText("Users reported 500 duplicate photos.");
  assert.match(expected, /^Results vary by library/);
  for (const percent of ["0.05", "0.5", "12.5", "50"]) {
    const claim = `Reclaim ${percent}% of your storage.`;
    for (const instruction of [
      "Choose 25 photos.", "Set the display zoom to 12.5%.", "Your photos are processed 100% on your device.",
      "Group them, keep the best frame, clear the rest.",
    ]) {
      const text = `${instruction} ${claim} Open the result.`;
      const output = `${instruction} ${expected} Open the result.`;
      assert.equal(sanitizeEvidenceText(text), output, text);
      assert.equal(sanitizeEvidenceText(output), output, text);
      const html = sanitizeEvidenceHtml(`<p>${text}</p>`);
      assert.deepEqual(querySelectorAll(parse(html), "p").map(textOf), [output], text);
      assert.equal(sanitizeEvidenceHtml(html), html, text);
    }
  }
});

test("sanitizing visible claims preserves authored code, styles and scripts", () => {
  const claim = "Users reported 500 duplicate photos.";
  const attribute = 'data-label="width > 20; Users reported 50 duplicates."';
  for (const text of ["Keep.", claim]) {
    assert.equal(sanitizeEvidenceHtml(`<p ${attribute}>${text}</p>`), `<p ${attribute}>${sanitizeEvidenceText(text)}</p>`);
  }
  for (const [tag, content] of [
    ["code", claim], ["script", JSON.stringify({ description: claim })], ["style", `.note { content: "${claim}"; }`],
  ]) {
    const fragment = `<${tag} data-source="example">${content}</${tag}>`;
    for (const side of ["before", "after"]) {
      const paragraph = `<p>${claim}</p>`;
      const input = side === "before" ? fragment + paragraph : paragraph + fragment;
      const sanitized = sanitizeEvidenceHtml(input);
      const doc = parse(sanitized);
      assert.deepEqual(querySelectorAll(doc, tag).map(el => [el.attributes["data-source"], textOf(el)]),
        [["example", content]], input);
      assert.deepEqual(querySelectorAll(doc, "p").map(textOf), [sanitizeEvidenceText(claim)], input);
      assert.equal(sanitizeEvidenceHtml(sanitized), sanitized, input);
    }
  }
});
