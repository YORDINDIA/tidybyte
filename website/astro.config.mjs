// @ts-check
import { defineConfig } from 'astro/config';
import sitemap from '@astrojs/sitemap';
import { buildSiteTranslations } from './scripts/localization/site/build-site-translations.mjs';
import { TOOLS } from './src/data/tools.ts';
import { ALL_LANGUAGES, SITE_LANGUAGES } from './src/data/languages.ts';
import { PAGES } from './src/data/pages.ts';

// Static marketing site. HTML is minified at build time; pretty URLs use
// build.format 'preserve' (blog/index.astro -> blog/index.html,
// [slug].astro -> blog/<slug>.html) plus Netlify redirects.
//
// Sitemap priority follows the same route data used to build the pages.
const TOOL_ROUTES = new Set(TOOLS.map((tool) => `/${tool.slug}`));
const LANG_ROUTES = new Set(SITE_LANGUAGES.map((language) => `/${language.slug}`));

// Route to dateModified, from the same metadata that renders each page's
// JSON-LD. Routes without a real date are absent, so they get no lastmod.
const ROUTE_LASTMOD = new Map(
  PAGES.filter((page) => page.dateModified).map((page) => [page.route, page.dateModified]),
);

// The hreflang set the home page declares in <head> (SiteLayout.astro): every
// language, then x-default for the English home URL. The URL rule matches
// urlForRoute() in src/lib/localized-page.ts. That module cannot be imported
// here because it uses import.meta.glob.
const SITE_URL = 'https://tidybyte.site';
const HREFLANG_ALTERNATES = [
  ...ALL_LANGUAGES.map((language) => ({
    lang: language.htmlLang,
    url: language.slug ? `${SITE_URL}/${language.slug}` : `${SITE_URL}/`,
  })),
  { lang: 'x-default', url: `${SITE_URL}/` },
];

export default defineConfig({
  site: 'https://tidybyte.site',
  output: 'static',
  compressHTML: true,
  trailingSlash: 'never',
  build: { format: 'preserve' },
  integrations: [
    {
      name: 'localized-home',
      hooks: {
        'astro:config:setup': ({ addWatchFile }) => buildSiteTranslations(SITE_LANGUAGES, addWatchFile),
      },
    },
    sitemap({
      // Machine-readable alternates and the 404 page are not search content.
      filter: (page) => !/\/404\/?$/.test(page) && !/\.(txt|md)\/?$/.test(page),
      serialize(item) {
        const path = new URL(item.url).pathname;
        if (ROUTE_LASTMOD.has(path)) {
          item.lastmod = ROUTE_LASTMOD.get(path);
        }
        // Localized landing pages are the same page as "/" in another
        // language: same priority, and the hreflang block in the HTML and the
        // sitemap alternates below tell a crawler they are alternates rather
        // than 21 pages fighting for one query.
        if (path === '/' || LANG_ROUTES.has(path)) {
          item.changefreq = 'weekly';
          item.priority = 1.0;
          item.links = HREFLANG_ALTERNATES;
        } else if (TOOL_ROUTES.has(path)) {
          item.changefreq = 'monthly';
          item.priority = 0.9;
        } else if (path === '/blog') {
          item.changefreq = 'weekly';
          item.priority = 0.8;
        } else if (path.startsWith('/blog/')) {
          item.changefreq = 'monthly';
          item.priority = 0.7;
        } else if (path === '/mac' || path === '/activity-monitor-alternative') {
          // Both Mac pages carry the same commercial intent as a tool
          // landing page; the monitor page uses the same icon OG pattern
          // as /mac, and /mac sits at 0.9, so the two match.
          item.changefreq = 'monthly';
          item.priority = 0.9;
        } else if (path === '/support') {
          item.changefreq = 'monthly';
          item.priority = 0.6;
        } else if (path === '/changelog') {
          item.changefreq = 'monthly';
          item.priority = 0.5;
        } else {
          item.changefreq = 'yearly';
          item.priority = 0.3;
        }
        return item;
      },
    }),
  ],
});
