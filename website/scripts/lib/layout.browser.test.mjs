import test from "node:test";
import assert from "node:assert/strict";
import { fileURLToPath } from "node:url";
import { chromium } from "playwright";

async function openPage(t, options = {}) {
  const dist = new URL("../../dist/", import.meta.url);
  const browser = await chromium.launch({ executablePath: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH });
  t.after(() => browser.close());
  const page = await browser.newPage(options);
  await page.route("**/*", (route) => {
    const url = new URL(route.request().url());
    if (url.origin !== "http://site.test") return route.abort();
    return route.fulfill({ path: fileURLToPath(new URL("." + url.pathname, dist)) });
  });
  return page;
}

// 61c350c, 8d528f8, 7432ae6. Load the built HTML and hashed assets at a
// local test origin. Disabling scripts exercises the page a crawler reads.
test("the header and changelog fit their viewport, and reveal sections are visible without JavaScript", async (t) => {
  const page = await openPage(t, { javaScriptEnabled: false });
  // English mobile/tablet, longer German labels and right-to-left Arabic.
  for (const file of ["changelog", "index", "de", "ar"]) {
    await page.goto(`http://site.test/${file}.html`);
    await page.evaluate(() => document.fonts.ready);
    assert.ok(await page.evaluate(() => [...document.styleSheets].some(sheet => sheet.cssRules.length)), "compiled CSS loaded");
    assert.equal(await page.locator("h1").count(), 1, file);
    if (file !== "changelog") assert.ok(await page.locator("[data-reveal]").count(), file);
    for (const width of [320, 360, 375, 390, 767, 768, 769, 1023, 1024, 1279, 1280, 1440]) {
      await page.setViewportSize({ width, height: 900 });
      const state = await page.evaluate(() => ({
        width: document.documentElement.scrollWidth,
        hidden: [...document.querySelectorAll("h1, [data-reveal]")].filter((node) => {
          const style = getComputedStyle(node);
          return style.opacity === "0" || style.visibility === "hidden" || style.display === "none";
        }).map((node) => node.tagName),
      }));
      assert.equal(state.width, width, `${file} overflows at ${width}px`);
      assert.deepEqual(state.hidden, [], `${file} hides content at ${width}px`);
    }
  }
});

// d2b41a4. Every historical #cat-* bookmark still selects the same cards
// as the current query-string URL, including when it is revisited.
test("legacy blog bookmarks, category changes and pagination select the right posts", async (t) => {
  const page = await openPage(t, { reducedMotion: "reduce" });
  const url = "http://site.test/blog.html";
  await page.goto(url);
  const chips = page.locator("[data-filter]");
  const categories = await chips.evaluateAll(nodes => nodes.map(node => node.dataset.filter));
  const cards = await page.locator("#blog-list article[data-cats]").evaluateAll(nodes =>
    nodes.map(node => ({ href: node.querySelector("a").pathname, cats: node.dataset.cats.split(" "), date: node.dataset.date })));
  assert.ok(categories.length > 1 && cards.length > 12);
  const visible = () => page.locator("#blog-list article:not(.hidden) a").evaluateAll(nodes => nodes.map(node => node.pathname).sort());
  for (const cat of categories) {
    const ordered = cards.filter(card => cat === "all" || card.cats.includes(cat)).sort((a, b) => b.date.localeCompare(a.date));
    await page.goto(url + "#cat-" + cat);
    // A hash-only navigation stays on the same document. Reload as a reader
    // opening a bookmarked URL would, so the initial parser executes.
    await page.reload();
    for (let start = 0; start < ordered.length; start += 12) {
      assert.deepEqual(await visible(), ordered.slice(start, start + 12).map(card => card.href).sort(), cat);
      if (start + 12 < ordered.length) await page.locator("#next-btn").click();
    }
    assert.equal(new URL(page.url()).searchParams.get("cat"), cat === "all" ? null : cat);
    await chips.first().click();
    assert.equal(new URL(page.url()).search, "");
  }
});

// 7c9a718. Compact translated headers and RTL drawers must keep focus in
// the visible menu and return it to the opener on either keyboard or button dismissal.
test("mobile drawer focus and inert state follow open and close", async (t) => {
  const page = await openPage(t, { reducedMotion: "reduce", viewport: { width: 390, height: 844 } });
  for (const file of ["index", "es", "ar"]) {
    await page.goto(`http://site.test/${file}.html`);
    const toggle = page.locator("[data-menu-toggle]");
    const close = page.locator("[data-menu-close]");
    for (const dismiss of ["button", "Escape"]) {
      await toggle.click();
      assert.equal(await page.locator("main").evaluate(el => el.inert), true, file);
      assert.equal(await close.evaluate(el => el === document.activeElement), true, file);
      await page.keyboard.press("Shift+Tab");
      assert.equal(await page.locator("[data-mobile-menu] a").last().evaluate(el => el === document.activeElement), true, file);
      await page.keyboard.press("Tab");
      assert.equal(await close.evaluate(el => el === document.activeElement), true, file);
      if (dismiss === "button") await close.click();
      else await page.keyboard.press(dismiss);
      assert.equal(await toggle.evaluate(el => el === document.activeElement), true, file);
      assert.equal(await page.locator("main").evaluate(el => el.inert), false, file);
      assert.equal(await page.locator("[data-mobile-menu]").isVisible(), false, file);
    }
  }
});

test("direct links reveal offscreen home sections and the print view lays them all out", async (t) => {
  for (const javaScriptEnabled of [true, false]) {
    const page = await openPage(t, {
      javaScriptEnabled, reducedMotion: "reduce", viewport: { width: 390, height: 844 },
    });
    for (const language of ["index", "ar"]) {
      for (const id of ["iphone-app", "mac-app", "features", "faq"]) {
        await page.goto(`http://site.test/${language}.html#${id}`);
        await page.evaluate(() => document.fonts.ready);
        await page.waitForFunction((id) => {
          const section = document.getElementById(id);
          const bounds = section.getBoundingClientRect();
          return bounds.top >= -1 && bounds.top < innerHeight / 3 &&
            section.querySelector("h2").checkVisibility({ contentVisibilityAuto: true });
        }, id, { polling: 50, timeout: 3000 }).catch(async () => {
          const bounds = await page.locator(`#${id}`).boundingBox();
          assert.fail(`${language}#${id} with JavaScript ${javaScriptEnabled}: ${JSON.stringify(bounds)}`);
        });
      }
    }
    await page.emulateMedia({ media: "print" });
    assert.ok(await page.locator("[data-home] > .home-sec").evaluateAll((sections) =>
      sections.length > 0 && sections.every((section) => getComputedStyle(section).contentVisibility === "visible"),
    ));
  }
});
