import test from "node:test";
import assert from "node:assert/strict";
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
