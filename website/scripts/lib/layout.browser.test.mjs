import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { chromium } from "playwright";
import { readBodyTranslations } from "../localization/site/build-site-translations.mjs";
import { plainText } from "../../src/lib/plain-text.js";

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

test("reveal sections stay visible when the theme loads but site.js does not initialize", async (t) => {
  const page = await openPage(t, { reducedMotion: "no-preference" });
  let response;
  let requests = 0;
  await page.route(/\/assets\/js\/site(?:\.[0-9a-f]{8})?\.js$/, (route) => {
    requests++;
    if (response === "blocked") return route.abort();
    if (response === "empty") return route.fulfill({ status: 200, contentType: "application/javascript", body: "" });
    return route.fallback();
  });

  for (const file of ["index", "de", "ar"]) {
    for (const outcome of ["blocked", "empty", "loaded"]) {
      await t.test(`${file} with ${outcome} site.js`, async () => {
        response = outcome;
        const before = requests;
        await page.goto(`http://site.test/${file}.html`);
        const state = await page.evaluate(() => {
          const sections = [...document.querySelectorAll("[data-reveal]")];
          return {
            themeRan: document.documentElement.classList.contains("js"),
            sections: sections.length,
            hidden: sections.filter(node => getComputedStyle(node).opacity === "0").length,
          };
        });
        assert.equal(requests, before + 1);
        assert.equal(state.themeRan, true);
        assert.ok(state.sections > 0);
        if (outcome === "loaded") {
          await page.locator("[data-reveal]").first().scrollIntoViewIfNeeded();
          await page.waitForFunction(() => {
            const section = document.querySelector("[data-reveal]");
            return section.classList.contains("is-revealed") && getComputedStyle(section).opacity === "1";
          });
        } else {
          assert.equal(state.hidden, 0);
        }
      });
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

async function publishedHomes(page) {
  await page.goto("http://site.test/index.html");
  return page.locator('link[rel="alternate"][hreflang]:not([hreflang="x-default"])').evaluateAll((links) =>
    links.map((link) => {
      const path = new URL(link.href).pathname;
      return { code: link.hreflang, path, file: path === "/" ? "index" : path.slice(1) };
    }),
  );
}

// PR 25, threads 4590583505 and 4590583802. Each published locale is a case.
// Section destinations and the translated Mac product label survive rendering.
test("footer section links stay on the reader's home and product labels agree", async (t) => {
  const page = await openPage(t, { javaScriptEnabled: false });
  const errors = [];
  for (const { code, file, path } of await publishedHomes(page)) {
    await page.goto(`http://site.test/${file}.html`);
    const dictionary = JSON.parse(readFileSync(new URL(`../localization/site/site-translations/${code}.chrome.json`, import.meta.url), "utf8"));
    const { sections, mac } = await page.evaluate(() => ({
      sections: [...document.querySelectorAll('footer a[href*="#"]')].map((a) =>
        [a.pathname, a.hash, Boolean(document.getElementById(a.hash.slice(1)))]),
      mac: document.querySelector('footer a[href="/mac"]')?.textContent.trim(),
    }));
    for (const id of ["#features", "#how-it-works", "#faq", "#open-source"]) {
      if (!sections.some(([p, hash, exists]) => p === path && hash === id && exists)) errors.push(`${code} ${id}`);
    }
    if (mac !== dictionary["TidyByte for Mac"]) errors.push(`${code}: ${mac}`);
  }
  assert.deepEqual(errors, []);
});

// Publicly reviewed terms and link order from PR 25. Check the corrected
// words in context so changes elsewhere in a sentence do not invalidate it.
test("localized chrome renders reviewed labels and preserves author-name placement", async (t) => {
  const page = await openPage(t, { viewport: { width: 390, height: 844 }, reducedMotion: "reduce" });
  const author = "Saksham Mittal";
  const credits = {
    pa: `${author} ਵੱਲੋਂ ਬਣਾਇਆ ਗਿਆ`, gu: `${author} દ્વારા બનાવેલ`,
    mr: `${author} यांनी बनवलेले`, hi: `${author} द्वारा बनाया गया`, ko: `제작자: ${author}`,
  };
  const menus = { ar: "القائمة", "zh-Hans": "菜单", hi: "मेनू", es: "Menú", he: "תפריט", fr: "Menu", "pt-BR": "Menu" };
  const footer = "footer";
  const monitor = 'footer a[href="/activity-monitor-alternative"]';
  const terms = 'footer a[href="/terms"]';
  const theme = "[data-theme-toggle]";
  const mobileNav = "[data-mobile-menu] nav";
  const phrases = {
    ja: [[footer, "アクセス解析なし"], ['footer div:has(> ul a[href*="apps.apple.com"]) > p', "アプリ"]],
    te: [['a[href="#main"]', "కంటెంట్‌కు వెళ్లండి"]],
    "zh-Hans": [[footer, "滑动清理照片"], [monitor, "Mac 活动监视器替代方案"]],
    it: [[footer, "Niente analytics"], [theme, "Cambia il tema colore", "aria-label"]],
    "pt-BR": [[mobileNav, "Navegação móvel", "aria-label"]],
    fr: [[footer, "Sans suivi analytique"], [monitor, "Alternative au Moniteur d’activité pour Mac"]],
    ru: [[mobileNav, "Мобильная навигация", "aria-label"], ['[data-theme-option="dark"]', "Тёмная"],
      ['[data-theme-option="light"]', "Светлая"]],
    de: [[footer, "Fotos durch Wischen aufräumen"], [footer, "Kein Tracking"], [monitor, "Alternative zur Aktivitätsanzeige auf dem Mac"]],
    mr: [[monitor, "Mac साठी अ‍ॅक्टिव्हिटी मॉनिटरचा पर्याय"]],
    es: [[terms, "Términos de servicio"]], he: [[terms, "תנאי שימוש"]],
  };
  const errors = [];
  const homes = await publishedHomes(page);
  for (const code of new Set([...Object.keys(phrases), ...Object.keys(credits), ...Object.keys(menus)])) {
    assert.ok(homes.some((home) => home.code === code), `reviewed locale ${code} is missing`);
  }
  for (const { code, file } of homes) {
    await page.goto(`http://site.test/${file}.html`);
    if (credits[code]) {
      const creditLink = page.locator('footer a[href="https://sakshammittal.com/"]');
      const text = await creditLink.evaluate((a) => a.parentElement.textContent.replace(/\s+/g, " ").trim());
      if ((await creditLink.textContent()) !== author || !text.includes(credits[code])) errors.push(`${code}: ${credits[code]}`);
    }
    for (const [selector, expected, attribute] of phrases[code] ?? []) {
      const target = page.locator(selector).first();
      const text = attribute ? await target.getAttribute(attribute) : await target.textContent();
      if (!text?.includes(expected)) errors.push(`${code} ${selector}: ${expected}`);
    }
    if (menus[code]) {
      const toggle = page.locator("[data-menu-toggle]");
      for (const expanded of ["false", "true"]) {
        if (await toggle.getAttribute("aria-expanded") !== expanded ||
            await toggle.getAttribute("aria-label") !== menus[code]) errors.push(`${code} menu, expanded=${expanded}`);
        if (expanded === "false") await toggle.click();
      }
    }
  }
  assert.deepEqual(errors, []);
});

// PR 30, threads 4605609448 and 4605609457. A glossary term can appear
// more than once, and the German subordinate clause crosses an inline link.
test("localized home paragraphs retain album terminology and inline-link punctuation", async (t) => {
  const page = await openPage(t, { javaScriptEnabled: false });
  await page.goto("http://site.test/index.html");
  const count = (text, term) => text.split(term).length - 1;
  const occurrences = count(await page.locator("main").textContent(), "Recently Deleted");
  assert.ok(occurrences > 1);
  await page.goto("http://site.test/hi.html");
  const hindi = await page.locator("main").textContent();
  const untranslated = count(hindi, "Recently Deleted");
  const translated = count(hindi, "हाल ही में हटाए गए");
  await page.goto("http://site.test/de.html");
  const prefixes = await page.locator("main a").evaluateAll((links) =>
    links.map((a) => a.previousSibling?.textContent.trimEnd()).filter((s) => /\bSiehe,?$/.test(s)));
  assert.deepEqual({ untranslated, translated, punctuation: prefixes.length > 0 && prefixes.every((s) => s.endsWith("Siehe,")) },
    { untranslated: 0, translated: occurrences, punctuation: true });
});

// PR 30, thread 4605609341. An abandoned pointer must not consume the
// first swipe from the next pointer, independently of direction and pointer ID.
test("a swipe remains usable after a pointer ends away from the deck", async (t) => {
  const page = await openPage(t, { reducedMotion: "reduce" });
  await page.goto("http://site.test/index.html");
  for (const action of ["pointerup", "pointercancel", "blur"]) {
    for (const dx of [-90, 90]) {
      const result = await page.evaluate(({ action, dx }) => {
        const deck = document.querySelector("[data-ios-deck]");
        const active = () => [...deck.querySelectorAll("[data-deck-card]")].findIndex((card) => card.dataset.pos === "0");
        const send = (target, type, id, x) => target.dispatchEvent(new PointerEvent(type, {
          bubbles: true, isPrimary: true, pointerId: id, button: 0, clientX: x, clientY: 50,
        }));
        const before = active();
        send(deck, "pointerdown", 17, 100);
        if (action === "blur") window.dispatchEvent(new Event("blur"));
        else send(document.body, action, 17, 102);
        send(deck, "pointerdown", 23, 100);
        send(deck, "pointermove", 23, 100 + dx);
        send(deck, "pointerup", 23, 100 + dx);
        const after = active();
        document.querySelector("[data-deck-undo]").click();
        return [before, after, active(), deck.querySelectorAll("[data-deck-card]").length];
      }, { action, dx });
      const [before, after, restored, cards] = result;
      assert.ok(before >= 0 && cards > 1);
      assert.equal(after, (before + 1) % cards, `${action}, dx ${dx}`);
      assert.equal(restored, before);
    }
  }
});

// PR 25 discussion 4590583751 and PR 30 discussion 4605609395.
// The menu may replace desktop links. Every visible control must still fit.
test("published languages keep their header controls reachable at navigation breakpoints", async (t) => {
  const page = await openPage(t, { javaScriptEnabled: false });
  const errors = [];
  for (const { code, file } of await publishedHomes(page)) {
    await page.goto(`http://site.test/${file}.html`);
    await page.evaluate(() => document.fonts.ready);
    for (const width of [320, 360, 375, 399, 400, 640, 1024, 1279, 1280, 1440]) {
      await page.setViewportSize({ width, height: 844 });
      const outside = await page.locator("header").first().evaluate((header) => {
        const controls = [...header.querySelectorAll('nav > a, a[href*="apps.apple.com"], [data-menu-toggle], [data-theme-toggle], details > summary')];
        return controls.filter((el) => {
          const rect = el.getBoundingClientRect();
          if (rect.width === 0) return false;
          const hit = document.elementFromPoint(rect.x + rect.width / 2, rect.y + rect.height / 2);
          return rect.left < -1 || rect.right > innerWidth + 1 || !el.contains(hit);
        }).map((el) => el.textContent.trim() || el.getAttribute("aria-label"));
      });
      if (outside.length) errors.push(`${code} ${width}px: ${outside.join(", ")}`);
    }
  }
  assert.deepEqual(errors, []);
});

// PR 30 discussions 4605665249 and 4605779901. An already-ended pointer is
// routine. Other platform failures must be visible in the default console,
// and neither kind of failure may discard or strand the user's next swipe.
test("pointer capture errors preserve swipes and warn only for unexpected failures", async (t) => {
  const page = await openPage(t, { reducedMotion: "reduce" });
  await page.goto("http://site.test/index.html");
  const diagnostics = [];
  page.on("console", (event) => {
    if (event.text().includes("capture-case-")) diagnostics.push([event.type(), event.text()]);
  });
  for (const method of ["setPointerCapture", "releasePointerCapture"]) {
    for (const name of ["NotFoundError", "InvalidStateError"]) {
      const marker = `capture-case-${method}-${name}`;
      const advanced = await page.evaluate(({ method, name, marker }) => {
        const deck = document.querySelector("[data-ios-deck]");
        const card = deck.querySelector('[data-pos="0"]');
        const overrides = { setPointerCapture() {}, hasPointerCapture() { return true; }, releasePointerCapture() {} };
        overrides[method] = () => { throw new DOMException(marker, name); };
        Object.assign(card, overrides);
        try {
          for (const [type, x] of [["pointerdown", 100], ["pointermove", 190], ["pointerup", 190]]) {
            deck.dispatchEvent(new PointerEvent(type, { bubbles: true, isPrimary: true, button: 0, pointerId: 33, clientX: x }));
          }
          return card !== deck.querySelector('[data-pos="0"]');
        } finally {
          for (const key of Object.keys(overrides)) delete card[key];
        }
      }, { method, name, marker });
      assert.equal(advanced, true, marker);
      assert.deepEqual(diagnostics.filter(([, message]) => message.includes(marker)).map(([type]) => type),
        name === "NotFoundError" ? [] : ["warning"], marker);
    }
  }
});

// PR 34 published a pending version, and PR 35 kept an older version live.
// Check each built surface against a dated public App Store record, offline.
test("published iPhone versions and changelog notes match the App Store release history", async (t) => {
  const record = JSON.parse(readFileSync(new URL("../../src/data/app-store-releases.json", import.meta.url), "utf8"));
  assert.equal(new URL(record.source).hostname, "apps.apple.com");
  assert.ok(record.source.endsWith("/id6775769763"));
  assert.match(record.verifiedOn, /^\d{4}-\d{2}-\d{2}$/);
  const dates = record.releases.map(({ date }) => date);
  assert.deepEqual(dates, [...dates].sort().reverse(), "App Store entries must be newest first");
  assert.equal(new Set(record.releases.map(({ version }) => version)).size, dates.length);
  for (const release of record.releases) {
    assert.match(release.date, /^\d{4}-\d{2}-\d{2}$/);
    assert.ok(release.date <= record.verifiedOn);
    assert.match(release.version, /^\d+\.\d+\.\d+$/);
    assert.ok(release.notes.trim());
  }
  const latest = record.releases[0];
  assert.ok(latest);
  const page = await openPage(t, { javaScriptEnabled: false });
  const published = [];
  for (const { file } of await publishedHomes(page)) {
    await page.goto(`http://site.test/${file}.html`);
    const versions = await page.locator('script[type="application/ld+json"]').evaluateAll((scripts) =>
      scripts.map((s) => JSON.parse(s.textContent))
        .filter((schema) => ["MobileApplication", "SoftwareApplication"].includes(schema["@type"]) && String(schema.operatingSystem).includes("iOS"))
        .map((schema) => schema.softwareVersion));
    assert.ok(versions.length, file);
    for (const version of versions) published.push({ surface: file, version });
  }
  const summary = readFileSync(new URL("../../dist/llms.txt", import.meta.url), "utf8")
    .match(/^- Current version: (\d+\.\d+\.\d+)(.*)$/m);
  assert.ok(summary, "llms.txt must identify the published iPhone version");
  published.push({ surface: "llms.txt", version: summary[1] });
  await page.goto("http://site.test/changelog.html");
  const entries = await page.locator("main article").evaluateAll((articles) => articles.map((article) => ({
    version: article.querySelector("h2").textContent.match(/\bv(\d+\.\d+\.\d+)\b/)?.[1],
    date: article.querySelector("time")?.dateTime,
    paragraphs: [...article.querySelectorAll("p")].map((p) => p.textContent.trim()),
    latest: [...article.querySelectorAll(".badge")].some((b) => b.textContent.trim() === "Latest iPhone release"),
  })));
  const marked = entries.filter((entry) => entry.latest);
  assert.equal(marked.length, 1);
  published.push({ surface: "latest changelog badge", version: marked[0].version });
  assert.deepEqual(published.filter(({ version }) => version !== latest.version), [],
    `Apple lists ${latest.version}, released ${latest.date}`);
  assert.equal(summary[2], ` (released ${latest.date})`);
  for (const release of record.releases) {
    const matches = entries.filter((entry) => entry.version === release.version && entry.date === release.date);
    assert.equal(matches.length, 1, release.version);
    assert.ok(matches[0].paragraphs.includes(release.notes), release.version);
  }
  assert.ok(await page.locator("main article a").evaluateAll((links, source) =>
    links.some((a) => a.href === source), record.source));
});

// PR #48: the initial controls were translated, but the click handlers wrote
// English strings back into both demos. Check the visible result after each action.
test("home demo actions preserve translated controls, results and undo in every language", async (t) => {
  const page = await openPage(t, { reducedMotion: "reduce" });
  const normalize = (text) => text.replace(/\s+/g, " ").trim();
  const mismatches = [];
  for (const { code, file } of await publishedHomes(page)) {
    await page.goto(`http://site.test/${file}.html#how-it-works`);
    const dictionary = code === "en" ? null : readBodyTranslations(code);
    const translated = (key) => {
      if (dictionary) assert.ok(Object.hasOwn(dictionary, key), `${code} missing ${key}`);
      return normalize(plainText(dictionary ? dictionary[key] : key));
    };
    function check(actual, expected) {
      if (normalize(actual) !== expected) mismatches.push({ code, actual, expected });
    }

    const desktop = page.locator("[data-desk-item]");
    const first = desktop.first();
    const status = page.locator("[data-desk-status]");
    await first.scrollIntoViewIfNeeded();
    const originalLabel = normalize(await first.innerText());
    check(await status.innerText(), translated("Tap to clean"));
    await first.click();
    check(await first.innerText(), translated("Cleaned &middot; Trash"));
    check(await status.innerText(), `1 / ${await desktop.count()} ${translated("tidy")}`);
    await first.click();
    check(await first.innerText(), originalLabel);
    check(await status.innerText(), translated("Tap to clean"));

    const tidy = page.locator("[data-bento-tidy-btn]");
    const rows = page.locator("[data-bento-tidy] li");
    await tidy.scrollIntoViewIfNeeded();
    const initialRows = await rows.allInnerTexts();
    check(await tidy.innerText(), translated("Tidy Up"));
    await tidy.click();
    check(await tidy.innerText(), translated("Undo"));
    const expectedRows = ["Cleaned &middot; 4.2 MB", "Removed &middot; 3.1 MB", "Compressed &middot; 310 MB"];
    const rendered = await rows.allInnerTexts();
    assert.equal(rendered.length, expectedRows.length);
    for (const [i, key] of expectedRows.entries()) {
      if (!normalize(rendered[i]).includes(translated(key))) mismatches.push({ code, row: rendered[i], expected: translated(key) });
    }
    await tidy.click();
    check(await tidy.innerText(), translated("Tidy Up"));
    assert.deepEqual(await rows.allInnerTexts(), initialRows, code);
  }
  assert.deepEqual(mismatches, []);
});

async function themedHome(t, theme, anchor = "") {
  const page = await openPage(t, { reducedMotion: "reduce" });
  await page.addInitScript((choice) => localStorage.setItem("tidybyte-theme", choice), theme);
  await page.goto("http://site.test/index.html" + anchor);
  assert.equal(await page.locator("html").evaluate(el => el.classList.contains("dark")), theme === "dark");
  return page;
}

// The tested components have opaque, solid foregrounds and backgrounds. Use
// Chromium's computed sRGB colors and WCAG's relative-luminance formula.
function assertTextContrast({ foreground, background }, description) {
  function luminance(color) {
    const match = /^rgb\((\d+), (\d+), (\d+)\)$/.exec(color);
    assert.ok(match, `${description}: expected a solid sRGB color, got ${color}`);
    const [r, g, b] = match.slice(1).map(channel => {
      const value = Number(channel) / 255;
      return value <= 0.04045 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4;
    });
    return 0.2126 * r + 0.7152 * g + 0.0722 * b;
  }
  const a = luminance(foreground), b = luminance(background);
  const ratio = (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
  assert.ok(ratio >= 4.5, `${description}: ${foreground} on ${background} gives ${ratio.toFixed(2)}:1`);
}

test("FAQ numbers meet text contrast on their cards in both themes", async (t) => {
  for (const theme of ["light", "dark"]) {
    const page = await themedHome(t, theme, "#faq");
    const colors = await page.locator("#faq .faq-num:visible").evaluateAll(numbers => numbers.map(number => ({
      foreground: getComputedStyle(number).color,
      background: getComputedStyle(number.closest(".faq-item")).backgroundColor,
      label: number.textContent.trim(),
    })));
    assert.ok(colors.length > 0, theme);
    for (const color of colors) assertTextContrast(color, `${theme} FAQ ${color.label}`);
  }
});

test("primary button labels meet text contrast on their fills in both themes", async (t) => {
  for (const theme of ["light", "dark"]) {
    const page = await themedHome(t, theme);
    const colors = await page.locator(".btn-primary:visible").evaluateAll(buttons => buttons.map(button => ({
      foreground: getComputedStyle(button).color,
      background: getComputedStyle(button).backgroundColor,
      label: button.textContent.trim(),
    })));
    assert.ok(colors.length > 0, theme);
    for (const color of colors) assertTextContrast(color, `${theme} button ${color.label}`);
  }
});

// PR 48, r4726418071. The mobile and desktop comparison share the same table.
test("the Activity Monitor comparison headers stay legible in both themes", async (t) => {
  for (const theme of ["light", "dark"]) {
    const page = await openPage(t, { reducedMotion: "reduce" });
    await page.addInitScript(choice => localStorage.setItem("tidybyte-theme", choice), theme);
    await page.goto("http://site.test/activity-monitor-alternative.html");
    assert.equal(await page.locator("html").evaluate(el => el.classList.contains("dark")), theme === "dark");
    const product = page.getByRole("columnheader", { name: "TidyByte Monitor", exact: true });
    const headers = page.getByRole("table").filter({ has: product }).getByRole("columnheader");
    for (const width of [375, 1280]) {
      await page.setViewportSize({ width, height: 800 });
      const colors = await headers.evaluateAll(cells => cells.map(cell => {
        let painted = cell;
        while (painted.parentElement && getComputedStyle(painted).backgroundColor === "rgba(0, 0, 0, 0)") {
          painted = painted.parentElement;
        }
        return { foreground: getComputedStyle(cell).color, background: getComputedStyle(painted).backgroundColor,
          label: cell.textContent.trim() };
      }));
      assert.ok(colors.length >= 2, "both products must have a heading");
      for (const color of colors) assertTextContrast(color, `${theme}, ${width}px, ${color.label}`);
    }
  }
});
