import assert from "node:assert/strict";
import test from "node:test";
import { fileURLToPath } from "node:url";
import { parse, TEXT_NODE } from "ultrahtml";
import { querySelector, querySelectorAll } from "ultrahtml/selector";
import { createServer } from "vite";

// These articles repeat the page title in a breadcrumb. Six also repeat the
// publication date and reading time in the body of the article.
const articles = [
  ["iphone-storage-full-but-no-photos", "published"],
  ["find-similar-photos-on-iphone", "published"],
  ["how-to-find-large-files-in-iphone-photo-library", "published"],
  ["how-to-clean-iphone-before-selling", "published"],
  ["how-to-clean-up-iphone-for-free", "published"],
  ["how-to-check-iphone-storage-breakdown", null],
  ["how-to-find-duplicate-photos-on-iphone-without-app", "time"],
  ["can-i-undo-deleting-photos-cleaner-app", null],
];

function text(node) {
  if (node.type === TEXT_NODE) return node.value;
  return (node.children ?? []).map(text).join("");
}

function label(node) {
  return text(node).replaceAll("&middot;", "·").replace(/\s+/g, " ").trim();
}

function visibleLabels(html) {
  const main = querySelector(parse(html), "main");
  const article = querySelector(main, "article");
  const time = querySelectorAll(article, "time").find((el) => el.parent.name === "div" && el.parent.parent === article);
  const crumbs = querySelectorAll(main, 'nav[aria-label="Breadcrumb"]')
    .map((nav) => querySelectorAll(nav, "li").at(-1)).filter((item) => !querySelector(item, "a"));
  const innerArticle = querySelector(main, "article article");
  const lines = querySelectorAll(innerArticle, "p").filter((p) =>
    /^Published\b/.test(label(p)) || (querySelector(p, "time") && /\bmin read$/.test(label(p))));
  return {
    titles: querySelectorAll(main, "h1").map(label), breadcrumbs: crumbs.map(label),
    date: [time.attributes.datetime, label(time)], minutes: label(querySelectorAll(time.parent, "span").at(-1)),
    secondaryLines: lines.map(label), secondaryDates: lines.flatMap((p) => querySelectorAll(p, "time").map((el) => el.attributes.datetime)),
  };
}

test("visible article titles, breadcrumbs and publication lines follow edited metadata", async (t) => {
  const server = await createServer({
    root: fileURLToPath(new URL("../../", import.meta.url)), configFile: false, appType: "custom",
    server: { middlewareMode: true, hmr: false, watch: null }, optimizeDeps: { noDiscovery: true, include: [] },
  });
  t.after(() => server.close());
  const { bodyFor } = await server.ssrLoadModule("/src/lib/content.ts");
  const { PAGES } = await server.ssrLoadModule("/src/data/pages.ts");
  const dates = [["2028-02-29", "February 29, 2028"], ["2031-12-01", "December 1, 2031"]];

  for (const [slug, secondaryLine] of articles) {
    await t.test(slug, () => {
      const page = PAGES.find((item) => item.route === "/blog/" + slug);
      const { datePublished, blog } = page;
      try {
        for (const [date, dateLabel] of dates) {
          for (const minutes of [1, 23]) {
            for (const heading of ["Revised article title", "Another title for this guide"]) {
              page.datePublished = date + "T00:00:00Z";
              page.blog = { ...blog, heading, readingMinutes: minutes };
              const prefix = secondaryLine === "published" ? "Published " : "";
              assert.deepEqual(visibleLabels(bodyFor(page.contentFile)), {
                titles: [heading], breadcrumbs: [heading], date: [date, dateLabel], minutes: minutes + " min read",
                secondaryLines: secondaryLine ? [`${prefix}${dateLabel} · ${minutes} min read`] : [],
                secondaryDates: secondaryLine === "time" ? [date] : [],
              });
            }
          }
        }
      } finally {
        Object.assign(page, { datePublished, blog });
      }
    });
  }
});
