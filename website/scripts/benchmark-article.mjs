// Usage: node scripts/benchmark-article.mjs /path/to/baseline/dist dist
import assert from "node:assert/strict";
import { readdir, readFile } from "node:fs/promises";
import { join } from "node:path";
import { compareMobilePages } from "./lib/benchmark-pages.mjs";

async function verifyArticles(browser, roots) {
  const page = await browser.newPage();
  try {
    const directories = roots.map((root) => join(root, "blog"));
    const files = await Promise.all(directories.map(async (dir) =>
      (await readdir(dir)).filter((name) => name.endsWith(".html")).sort()));
    assert.deepEqual(files[1], files[0], "Article routes differ");
    const counts = { articles: files[0].length };
    for (const name of files[0]) {
      const snapshots = [];
      for (const directory of directories) {
        snapshots.push(await page.evaluate((source) => {
          const doc = new DOMParser().parseFromString(source, "text/html");
          const main = doc.querySelector("main");
          const text = (element) => element.textContent.replace(/\s+/g, " ").trim();
          const collect = (selector, read) => Array.from(main.querySelectorAll(selector), read);
          const link = (el) => [el.getAttribute("href"), text(el)];
          return {
            text: text(main), title: doc.title, canonical: doc.querySelector('[rel="canonical"]').getAttribute("href"),
            headings: collect("h1,h2,h3", (el) => [el.tagName, el.id, text(el)]),
            contents: collect('nav[aria-labelledby="toc-h"] a', link), links: collect("a", link),
            faqs: collect("details", (el) => [text(el.querySelector("summary")), text(el)]),
            images: collect("img", (el) => ["src", "alt", "width", "height"].map((key) => el.getAttribute(key))),
          };
        }, await readFile(join(directory, name), "utf8")));
      }
      assert.deepEqual(snapshots[1], snapshots[0], name);
      for (const [key, values] of Object.entries(snapshots[0])) {
        if (Array.isArray(values)) counts[key] = (counts[key] ?? 0) + values.length;
      }
    }
    return counts;
  } finally {
    await page.close();
  }
}

async function readArticle(page, url) {
  await page.addInitScript(() => {
    new PerformanceObserver((list) => {
      window.articleLcp = list.getEntries().at(-1).startTime;
    }).observe({ type: "largest-contentful-paint", buffered: true });
    document.addEventListener("click", (event) => {
      if (event.isTrusted && event.target.closest("#blog-list a")) {
        sessionStorage.setItem("articleTap", String(performance.timeOrigin + performance.now()));
      }
    }, { capture: true, once: true });
  });
  await page.goto(new URL("blog", url).href, { waitUntil: "networkidle" });
  await page.evaluate(() => document.fonts.ready);
  const article = "/blog/are-photo-cleaner-apps-safe";
  const card = page.locator(`#blog-list article:not(.hidden) a[href="${article}"]`);
  await card.scrollIntoViewIfNeeded();
  await card.locator("img").evaluate((image) => image.decode());
  await Promise.all([page.waitForURL(new URL(article, url).href), card.tap()]);
  await page.waitForLoadState("networkidle");
  await page.evaluate(() => document.fonts.ready);
  await page.waitForFunction(() => window.articleLcp > 0);
  const tapToLcpMs = await page.evaluate(() => {
    const tap = sessionStorage.getItem("articleTap");
    if (!tap) throw new Error("Missing trusted article tap");
    return performance.timeOrigin - Number(tap) + window.articleLcp;
  });

  const contentsLink = page.locator('nav[aria-labelledby="toc-h"] a[href="#faq"]');
  await contentsLink.scrollIntoViewIfNeeded();
  await contentsLink.evaluate((link) => link.addEventListener("click", () => {
    const start = performance.now();
    document.addEventListener("scrollend", () => { window.faqScrollMs = performance.now() - start; }, { once: true });
  }, { once: true }));
  await contentsLink.tap();
  await page.waitForFunction(() => window.faqScrollMs > 0);
  assert.equal(new URL(page.url()).hash, "#faq");
  assert.ok(await page.locator("#faq").evaluate((el) => {
    const top = el.getBoundingClientRect().top;
    return top >= -1 && top < innerHeight;
  }), "The FAQ target must be in view");

  const question = page.locator("article details summary").first();
  await question.scrollIntoViewIfNeeded();
  await question.evaluate((el) => el.addEventListener("click", () => {
    const start = performance.now();
    requestAnimationFrame(() => setTimeout(() => {
      const details = el.closest("details");
      const answer = details.querySelector("p");
      window.faqAnswer = {
        ms: performance.now() - start,
        visible: details.open && answer.getClientRects().length > 0 && Boolean(answer.innerText.trim()),
      };
    }, 0));
  }, { once: true }));
  await question.tap();
  await page.waitForFunction(() => window.faqAnswer);
  const { faqScrollMs, faqAnswer } = await page.evaluate(() => ({ faqScrollMs: window.faqScrollMs, faqAnswer: window.faqAnswer }));
  assert.ok(faqAnswer.visible, "Tapping the first question must reveal its answer");
  return { tapToLcpMs, faqScrollMs, faqNextFrameTaskMs: faqAnswer.ms };
}

await compareMobilePages(readArticle, { hasTouch: true, verify: verifyArticles });
