// Content-file loading and the visible "Quick answer" box.
//
// Page bodies (other than the home page, which is the HomeMain.astro
// component) live in src/content/pages/*.html. This module is the one
// loader for them; routes import it and inject the result with
// <Fragment set:html> inside src/layouts/SiteLayout.astro.
import faqChevron from "../content/faq-chevron.svg?raw";
import blogHeader from "../content/blog/header.html?raw";
import blogHero from "../content/blog/hero.html?raw";
import homeSource from "../components/HomeMain.astro?raw";
import type { PageMeta } from "../data/page-meta";
import { PAGES } from "../data/pages";
import appStore from "../data/app-store-releases.json";
import { IOS_VERSION, MAC_RELEASE } from "../data/releases";
import { blogCards, blogFilters, blogPosts, categoryLabel, dateLabel, relatedPosts } from "./blog-index";
import { renderBlogSections } from "./blog-sections";
import { MAC_SOURCE_URL } from "./mac-release.mjs";
import { escapeHtml } from "./escape-html.mjs";
import { sanitizeEvidenceHtml } from "./evidence-claims.mjs";

const contentFiles = import.meta.glob("../content/pages/*.html", {
  query: "?raw",
  import: "default",
  eager: true,
}) as Record<string, string>;

const authoredPages = new Map<string, string>();

export function authoredBody(contentFile: string): string {
  const cached = authoredPages.get(contentFile);
  if (cached !== undefined) return cached;
  const key = `../content/pages/${contentFile}.html`;
  const raw = contentFile === "index" ? homeSource.replace(/^---[\s\S]*?---\s*\n/, "") : contentFiles[key];
  if (!raw) throw new Error(`missing content file ${key}`);
  const body = renderBlogSections(raw).replaceAll("<!-- FAQ_CHEVRON -->", () => faqChevron.trimEnd());
  authoredPages.set(contentFile, body);
  return body;
}

/**
 * The authored body of a page, with release and blog placeholders filled in
 * from the page metadata before it is returned.
 */
export function bodyFor(contentFile: string): string {
  const raw = authoredBody(contentFile);
  let body = raw.replaceAll("{iosVersion}", IOS_VERSION);
  if (body.includes("<!-- MAC_RELEASE_CTA -->")) {
    const cta = MAC_RELEASE
      ? `<a href="${escapeHtml(MAC_RELEASE.downloadUrl)}" class="btn-primary px-6 py-3 text-base" data-mac-download>Download for Mac</a>
         <p class="text-sm text-muted" data-mac-release>Status: Direct v${escapeHtml(MAC_RELEASE.version)}, signed and notarized.</p>`
      : `<p class="font-semibold text-ink" data-mac-release>The Mac app is not available to download yet.</p>
         <a href="${MAC_SOURCE_URL}" class="btn-primary px-6 py-3 text-base">View Mac source on GitHub</a>`;
    body = body.replace("<!-- MAC_RELEASE_CTA -->", () => cta);
  }
  if (contentFile === "changelog") {
    const entries = appStore.releases.map(({ version, date, notes }, index) => `
        <article>
          <header class="flex flex-wrap items-baseline justify-between gap-3">
            <h2 class="h-section text-2xl sm:text-3xl">iPhone v${escapeHtml(version)}</h2>
            <time class="muted text-sm" datetime="${escapeHtml(date)}">${dateLabel(date)}</time>
          </header>
          ${index === 0 ? '<p class="mt-2"><span class="badge">Latest iPhone release</span></p>' : ""}
          <p class="muted mt-3 text-base leading-relaxed">${escapeHtml(notes)}</p>
          ${index === 0 ? `<p class="mt-3"><a class="link" href="${escapeHtml(appStore.source)}">App Store version history</a></p>` : ""}
        </article>
        <hr class="my-12 border-hairline">`);
    body = body.replace("<!-- APP_STORE_RELEASES -->", () => entries.join("\n"))
      .replace("<!-- MAC_RELEASE_STATUS -->", () => MAC_RELEASE
        ? `<span class="badge">Mac Direct v${escapeHtml(MAC_RELEASE.version)}</span>`
        : '<span class="badge">Mac &middot; Unreleased</span>');
  }
  const meta = PAGES.find((page) => page.contentFile === contentFile);
  if (meta?.blog) {
    if (!meta.datePublished) throw new Error(`missing publication date for ${meta.route}`);
    const date = meta.datePublished.slice(0, 10);
    const { blog } = meta;
    const category = blog.categories[0];
    body = body.replace("<!-- BLOG_HEADER -->", () => blogHeader.trimEnd())
      .replace("<!-- BLOG_HERO -->", () => blogHero.trimEnd())
      .replace("<!-- BLOG_RELATED -->", () => relatedPosts(blog.related, PAGES));
    // Function replacers keep "$&", "$'" and "$$" in metadata literal.
    body = body.replaceAll("{{BLOG_SLUG}}", () => meta.route.slice("/blog/".length))
      .replaceAll("{{BLOG_HEADING}}", () => escapeHtml(blog.heading))
      .replaceAll("{{BLOG_IMAGE_ALT}}", () => escapeHtml(blog.imageAlt))
      .replaceAll("{{BLOG_DATE}}", () => date)
      .replaceAll("{{BLOG_DATE_LABEL}}", () => dateLabel(date))
      .replaceAll("{{BLOG_READING_MINUTES}}", () => String(blog.readingMinutes))
      .replaceAll("{{BLOG_PRIMARY_CATEGORY}}", () => category)
      .replaceAll("{{BLOG_PRIMARY_LABEL}}", () => categoryLabel(category));
  }
  if (contentFile === "blog-index") {
    body = body.replaceAll("{{BLOG_COUNT}}", String(blogPosts(PAGES).length))
      .replace("<!-- BLOG_FILTERS -->", () => blogFilters(PAGES))
      .replace("<!-- BLOG_CARDS -->", () => blogCards(PAGES));
  }
  return sanitizeEvidenceHtml(body);
}

/**
 * The visible "Quick answer" box. Featured snippets, voice assistants, and
 * AI citations all prefer a short direct answer near the top; the meta
 * description already is one, so it is reused verbatim.
 */
export function quickAnswerBox(description: string): string {
  return (
    `  <aside class="clay-card mt-8 p-5 sm:p-6" data-quick-answer>\n` +
    `    <h2 class="font-display text-sm font-semibold uppercase tracking-[0.12em] text-muted">Quick answer</h2>\n` +
    `    <p class="mt-2 text-base leading-relaxed text-body sm:text-lg">${escapeHtml(description)}</p>\n` +
    `  </aside>\n`
  );
}

/**
 * Places the quick-answer box in an authored body. Placement is decided by
 * an explicit marker, in this order:
 *   1. `<!-- quick-answer -->` in the content file, if the author placed one
 *   2. `</figure>`  — blog posts (under the hero image)
 *   3. `</header>`  — pages with a header block (support, privacy, changelog)
 * If none is present the box is skipped; scripts/seo-audit.mjs fails the
 * check when an indexable page ends up without one.
 */
export function withQuickAnswer(mainHtml: string, m: PageMeta): string {
  if (m.route === "/404") return mainHtml;
  if (mainHtml.includes("data-quick-answer")) return mainHtml;
  const box = quickAnswerBox(m.description);
  const MARKER = "<!-- quick-answer -->";
  if (mainHtml.includes(MARKER)) {
    return mainHtml.replace(MARKER, box.trimEnd());
  }
  const fallback = m.route.startsWith("/blog/") ? "</figure>" : "</header>";
  const i = mainHtml.indexOf(fallback);
  if (i < 0) return mainHtml;
  return (
    mainHtml.slice(0, i + fallback.length) +
    "\n\n" +
    box +
    mainHtml.slice(i + fallback.length)
  );
}
