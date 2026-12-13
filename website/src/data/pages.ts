// Per-route head metadata + JSON-LD blocks for the marketing site.
// Originally extracted from the static site; now maintained by hand.
// Render-time rules in src/layouts/SiteLayout.astro may override individual
// fields (e.g. /404 robots, og:image dimensions, hero preloads).
//
// The generated tool landing pages (src/data/tools.ts) are appended at the
// bottom of this file, so every consumer that reads PAGES — the sitemap,
// llms.txt, the Markdown alternates, related-link lookups — sees one list.

import type { PageMeta } from "./page-meta";
import HOME_META from "./home-meta.json";
import { breadcrumbScript, pageFaqScript } from "../lib/page-schema";
import supportBody from "../content/pages/support.html?raw";
import pricingBody from "../content/pages/pricing.html?raw";
import privacyBody from "../content/pages/privacy.html?raw";
import macBody from "../content/pages/mac.html?raw";
import monitorBody from "../content/pages/activity-monitor-alternative.html?raw";
import { TOOL_PAGES } from "./tools";
import { IOS_VERSION, MAC_RELEASE } from "./releases";

export type { PageMeta };

const SITE = "https://tidybyte.site";
const MAC_FAQ_LABEL = "FAQPage (mirrors the visible FAQ on this page)";

function corePage(
  route: string,
  fields: Pick<PageMeta, "title" | "description"> &
    Partial<Pick<PageMeta, "fontPreload" | "extraScripts" | "dateModified" | "headTail" | "contentFile" | "ogHeight">> &
    { useAppIcon?: boolean },
): PageMeta {
  const slug = route.slice(1) || "home";
  const canonical = SITE + route;
  return {
    route,
    title: fields.title,
    description: fields.description,
    robots: "index, follow",
    ogType: "website",
    ogImage: fields.useAppIcon ? SITE + "/assets/img/icon-1024.png" : `${SITE}/assets/img/og/${slug}.jpg`,
    ogWidth: fields.useAppIcon ? "1024" : "1200",
    ogHeight: fields.ogHeight ?? "630",
    ogUrl: canonical,
    canonical,
    fontPreload: fields.fontPreload ?? false,
    extraScripts: fields.extraScripts ?? [],
    ...(fields.dateModified ? { dateModified: fields.dateModified } : {}),
    headTail: fields.headTail ?? "\n\n",
    contentFile: fields.contentFile ?? slug,
  };
}

const BLOG_LAUNCH = "2026-06-13T00:00:00Z";

function blogPage(
  slug: string,
  datePublished: string,
  fields: Required<Pick<PageMeta, "title" | "description" | "blog">> & {
    dateModified?: string;
    breadcrumb?: string;
  },
): PageMeta {
  const route = `/blog/${slug}`;
  const canonical = SITE + route;
  const { breadcrumb, ...post } = fields;
  const headTail = breadcrumb ? breadcrumbScript(route, breadcrumb, { name: "Blog", route: "/blog" }) : "";
  return {
    ...(breadcrumb ? { headTail } : {}),
    ...post,
    datePublished,
    dateModified: post.dateModified ?? datePublished.slice(0, 10),
    route,
    canonical,
    ogUrl: canonical,
    contentFile: `blog-${slug}`,
    headTail,
    ogType: "article",
    robots: "index, follow",
    ogImage: `${SITE}/assets/img/blog/${slug}-og.jpg`,
    ogWidth: "1200",
    ogHeight: "630",
    fontPreload: false,
    extraScripts: [],
  };
}

const CORE_PAGES: PageMeta[] = [
  corePage("/", {
    title: HOME_META.title,
    description: HOME_META.description,
    dateModified: "2026-12-13",
    fontPreload: true,
    contentFile: "index",
    headTail: `

  <!-- Structured Data: SoftwareApplication -->
  <script type="application/ld+json">
  {
    "@context": "https://schema.org",
    "@type": "SoftwareApplication",
    "@id": "https://tidybyte.site/#app",
    "name": "TidyByte",
    "operatingSystem": ["iOS 17+", "macOS 26+"],
    "applicationCategory": "UtilitiesApplication",
    "applicationSubCategory": "Photo & Video",
    "description": "Free iPhone photo cleanup. Core iPhone-library processing runs on-device; no photos are sent to TidyByte. Optional Google Photos connects directly to Google in enabled builds.",
    "offers": {
      "@type": "Offer",
      "price": "0",
      "priceCurrency": "USD"
    },
    "softwareVersion": "${IOS_VERSION}",
    "screenshot": [
      "https://tidybyte.site/assets/img/screenshots/05-swipe-session.webp",
      "https://tidybyte.site/assets/img/screenshots/03-storage-dashboard.webp",
      "https://tidybyte.site/assets/img/screenshots/01-swipe-home.webp"
    ],
    "author": {
      "@type": "Organization",
      "name": "TidyByte",
      "url": "https://tidybyte.site"
    },
    "creator": {
      "@type": "Person",
      "@id": "https://yord.si/#person",
      "name": "YORD.si",
      "url": "https://yord.si/"
    },
    "softwareRequirements": "iOS 17.0 or later",
    "featureList": [
      "Swipe to delete or keep photos",
      "Exact duplicate detection (SHA-256)",
      "Near-duplicate and similar photo grouping",
      "Screenshot cleanup",
      "Blurry photo detection",
      "Large file finder",
      "Burst photo management",
      "Live Photo to still conversion",
      "Video compression",
      "Photo compression",
      "Storage dashboard with category breakdown",
      "Smart categories for photo browsing",
      "Screen recording cleanup",
      "Chat media cleanup (WhatsApp, Telegram, Signal and more)",
      "On-device AI photo search in plain language",
      "Swipe to organize into albums"
    ],
    "dateModified": "{{dateModified}}",
    "isAccessibleForFree": true,
    "url": "https://tidybyte.site",
    "downloadUrl": "https://apps.apple.com/app/id6775769763",
    "sameAs": [
      "https://github.com/YORDINDIA/tidybyte",
      "https://apps.apple.com/app/id6775769763"
    ]
  }
  </script>
  <!-- Structured Data: WebSite -->
  <script type="application/ld+json">
  {
    "@context": "https://schema.org",
    "@type": "WebSite",
    "@id": "https://tidybyte.site/#website",
    "name": "TidyByte",
    "url": "https://tidybyte.site",
    "publisher": { "@id": "https://tidybyte.site/#org" },
    "inLanguage": "en"
  }
  </script>
  <!-- Structured Data: Organization -->
  <script type="application/ld+json">
  {
    "@context": "https://schema.org",
    "@type": "Organization",
    "@id": "https://tidybyte.site/#org",
    "name": "TidyByte",
    "url": "https://tidybyte.site",
    "logo": "https://tidybyte.site/assets/img/icon-1024.png",
    "founder": { "@id": "https://yord.si/#person" },
    "sameAs": [
      "https://github.com/YORDINDIA/tidybyte"
    ],
    "contactPoint": {
      "@type": "ContactPoint",
      "email": "contact@sakshammittal.com",
      "contactType": "customer support",
      "availableLanguage": "English"
    }
  }
  </script>
  <!-- HOME_FAQ_SCHEMA -->
`,
  }),
  corePage("/404", {
    title: "Page not found — TidyByte",
    description: "The page you’re looking for doesn’t exist. Return to the TidyByte home page or contact support.",
    useAppIcon: true,
  }),
  corePage("/privacy", {
    title: "Privacy Policy — TidyByte",
    description: "TidyByte processes local iPhone photos on-device and operates no server that receives them. Optional Google Photos connects directly to Google in enabled builds.",
    dateModified: "2026-12-13",
    headTail: "\n\n" + breadcrumbScript("/privacy", "Privacy Policy") + pageFaqScript(privacyBody),
  }),
  corePage("/terms", {
    title: "Terms of Service — TidyByte",
    description: "Terms of Service for TidyByte across iPhone, iPad, and Mac (App Store and Direct builds). No accounts, subscriptions, or ads; local-first cleanup.",
    headTail: "\n\n" + breadcrumbScript("/terms", "Terms of Service"),
  }),
  corePage("/support", {
    title: "TidyByte Support — FAQ, Bug Reports & Feature Requests",
    description: "Get help with TidyByte for iPhone, iPad, and Mac. FAQs covering local cleanup, compression, iCloud Photos, Direct vs. App Store builds, CLI, and privacy.",
    headTail: "\n\n" + breadcrumbScript("/support", "Support") + pageFaqScript(supportBody),
  }),
  corePage("/pricing", {
    title: "TidyByte Pricing: Free, No Ads, No Subscription",
    description: "TidyByte is free on iPhone, iPad, and Mac. No ads, no subscription, no in-app purchases. Core cleanup needs no account. Optional sign-ins are listed.",
    useAppIcon: true,
    ogHeight: "1024",
    dateModified: "2026-12-13",
    headTail: "\n\n" + breadcrumbScript("/pricing", "Pricing") + pageFaqScript(pricingBody),
  }),
  corePage("/mac", {
    title: "TidyByte for Mac: Mac Cleaner & Activity Monitor Alternative",
    description: "TidyByte for Mac is a free, open-source Mac cleaner and system monitor. It finds caches, developer files, duplicates, leftovers. Nothing changes until you approve.",
    fontPreload: true,
    dateModified: "2026-12-13",
    headTail: `

  <!-- Structured Data: SoftwareApplication -->
  <script type="application/ld+json">
  {
    "@context": "https://schema.org",
    "@type": "SoftwareApplication",
    "@id": "https://tidybyte.site/mac#app",
    "isRelatedTo": { "@id": "https://tidybyte.site/#app" },
    "name": "TidyByte for Mac",
    "operatingSystem": "macOS 26",
    "applicationCategory": "UtilitiesApplication",
    "description": "Free, open-source Mac cleaner and system monitor in 21 languages. Finds caches, developer clutter, duplicates, Photos bloat, and bundle-ID leftovers. Nothing changes until you approve.",
    "offers": {
      "@type": "Offer",
      "price": "0",
      "priceCurrency": "USD"
    },
    "softwareRequirements": "macOS 26 or later on a Mac with Apple silicon",
    "screenshot": [
      "https://tidybyte.site/assets/img/mac/01-overview-1200.webp"
    ],
    "featureList": [
      "System junk: caches, logs, and browser data",
      "Developer cleanup: node_modules, build folders, Xcode DerivedData, simulators, and package caches",
      "Large and old files, and old installers",
      "Exact duplicates checked with SHA-256, folded into APFS clones or moved to the Trash",
      "Photos and media: similar, blurry, burst, screenshot, Live Photos to stills, and iCloud-aware compression (Keep Both or Replace & Trash Original, HEIC/HEVC, Max File Size, Check Result Sizes)",
      "App removal with settings, caches, containers, and helpers",
      "Leftovers matched by bundle IDs, code-signature app groups, and launch jobs with running-app and upgrade protection",
      "Login items",
      "Space Explorer with eight visualization modes alongside the file list",
      "Storage forecast and scan comparison",
      "SQLite undo history with restore, plus preview-first tidybyte-mcp and CLI in Direct builds"
    ],
    "isAccessibleForFree": true,
    "url": "https://tidybyte.site/mac",
${MAC_RELEASE ? `    "downloadUrl": ${JSON.stringify(MAC_RELEASE.downloadUrl)},
    "softwareVersion": ${JSON.stringify(MAC_RELEASE.version)},` : ""}
    "author": {
      "@type": "Organization",
      "name": "TidyByte",
      "url": "https://tidybyte.site"
    },
    "creator": {
      "@type": "Person",
      "@id": "https://yord.si/#person",
      "name": "YORD.si",
      "url": "https://yord.si/"
    },
    "sameAs": [
      "https://github.com/YORDINDIA/tidybyte"
    ]
  }
  </script>
${breadcrumbScript("/mac", "TidyByte for Mac")}${pageFaqScript(macBody, { label: MAC_FAQ_LABEL })}`,
  }),
  corePage("/activity-monitor-alternative", {
    title: "TidyByte Monitor: the Activity Monitor alternative for Mac",
    description: "A free Activity Monitor alternative for Mac that shows apps, not processes: per-app CPU, memory, disk, network and energy, a year of local history, and alerts.",
    useAppIcon: true,
    ogHeight: "1024",
    fontPreload: true,
    headTail: `

  <!-- Structured Data: SoftwareApplication -->
  <script type="application/ld+json">
  {
    "@context": "https://schema.org",
    "@type": "SoftwareApplication",
    "@id": "https://tidybyte.site/activity-monitor-alternative#app",
    "name": "TidyByte Monitor",
    "alternateName": [
      "TidyByte Monitor",
      "TidyByte activity monitor alternative",
      "TidyByte system monitor"
    ],
    "operatingSystem": "macOS 26",
    "applicationCategory": "UtilitiesApplication",
    "applicationSubCategory": "System Utility",
    "description": "The system monitor inside Direct builds of TidyByte for Mac. Groups helper processes under the app that owns them, records per-app history for up to a year in local SQLite, and adds dashboards for dev servers, coding agents, and Docker containers.",
    "offers": {
      "@type": "Offer",
      "price": "0",
      "priceCurrency": "USD"
    },
    "softwareRequirements": "macOS 26 or later on a Mac with Apple silicon (Direct release)",
    "featureList": [
      "Thirteen dashboards: Overview, CPU, Memory, Disk, Network, GPU, Neural, Battery, Sound, Bluetooth, Projects, Agents, Containers",
      "Apps, not processes: helper processes grouped under the parent app",
      "Process Inspector: code signature, Team ID, sandbox status, parent and child processes, command line, open files, listening ports",
      "Quit and Force Quit from the Inspector, each with a confirmation",
      "One live menu bar item per metric, plus a combined panel with the busiest apps",
      "Per-app history for up to a year in a local SQLite database (raw samples plus hourly rollups)",
      "Alerts for sustained high CPU, fast memory growth, and heavy disk or network use",
      "Projects: dev servers and open ports grouped by project folder, idle servers flagged",
      "Coding agents (Claude Code, Codex, Gemini CLI, Cursor Agent, Copilot, Aider and more) with project, child processes, and locally-known plan usage",
      "Docker containers with CPU, memory, network, and ports",
      "Battery, sound, sensors, GPU, and Bluetooth accessory battery levels",
      "PNG export of any view",
      "CLI: Tidybyte.app/Contents/MacOS/tidybyte monitor status|top|ports|agents|limits|history, table or JSON (Direct builds)",
      "MCP tools (tidybyte-mcp): read-only monitor_* tools plus preview-first cleanup tools where execute and undo require confirm: true and execute is restricted to APFS clone folding with SQLite undo tracking"
    ],
    "howto": "https://tidybyte.site/activity-monitor-alternative#how-to",
    "isAccessibleForFree": true,
    "url": "https://tidybyte.site/activity-monitor-alternative",
${MAC_RELEASE ? `    "downloadUrl": ${JSON.stringify(MAC_RELEASE.downloadUrl)},
    "softwareVersion": ${JSON.stringify(MAC_RELEASE.version)},` : ""}
    "author": {
      "@type": "Organization",
      "name": "TidyByte",
      "url": "https://tidybyte.site"
    },
    "creator": {
      "@type": "Person",
      "@id": "https://yord.si/#person",
      "name": "YORD.si",
      "url": "https://yord.si/"
    },
    "sameAs": [
      "https://github.com/YORDINDIA/tidybyte"
    ]
  }
  </script>
${breadcrumbScript("/activity-monitor-alternative", "TidyByte Monitor", { name: "TidyByte for Mac", route: "/mac" })}  <!-- Structured Data: HowTo (mirrors the visible steps on this page) -->
  <script type="application/ld+json">
  {
    "@context": "https://schema.org",
    "@type": "HowTo",
    "@id": "https://tidybyte.site/activity-monitor-alternative#how-to",
    "name": "How to use TidyByte Monitor",
    "description": "Four steps to a live number in your menu bar with a Direct build.",
    "step": [
      {
        "@type": "HowToStep",
        "position": 1,
        "name": "Open the Direct build",
        "text": "When the verified Direct download is available, open the disk image and drag TidyByte to Applications. System-wide Monitor requires the Direct build, not the sandboxed App Store build."
      },
      {
        "@type": "HowToStep",
        "position": 2,
        "name": "Click Monitor in the sidebar",
        "text": "The cleaner and the monitor share one app. Monitor opens on Overview, with the busiest apps on top."
      },
      {
        "@type": "HowToStep",
        "position": 3,
        "name": "Read the dashboards",
        "text": "Thirteen views, from CPU to Containers. Each row is an app, so the overview number drills down to the process causing it."
      },
      {
        "@type": "HowToStep",
        "position": 4,
        "name": "Watch it from the menu bar",
        "text": "Give each metric a live menu bar item — CPU, memory, network, disk, energy — and let alerts flag whatever stays wrong."
      }
    ]
  }
  </script>
${pageFaqScript(monitorBody, { label: MAC_FAQ_LABEL, id: "https://tidybyte.site/activity-monitor-alternative#faq" })}`,
  }),
  corePage("/changelog", {
    title: "Changelog — TidyByte for Mac and iPhone",
    description: "Release notes for TidyByte on Mac and iPhone. See what's new in each version — features, fixes, and improvements, newest first.",
    headTail: "\n\n" + breadcrumbScript("/changelog", "Changelog"),
  }),
  corePage("/blog", {
    title: "Blog — iPhone Photo Cleanup Tips & Guides | TidyByte",
    description: "{{BLOG_COUNT}} expert guides on iPhone photo management. Learn how to free up storage, delete duplicates, compress videos, and clean up your photo library.",
    useAppIcon: true,
    extraScripts: ["/assets/js/blog.js"],
    contentFile: "blog-index",
  }),
  blogPage("are-photo-cleaner-apps-safe", BLOG_LAUNCH, {
    blog: {
      heading: "Are Photo Cleaner Apps Safe? What to Look For",
      imageAlt: "Clay illustration: a sturdy mint clay shield with a small padlock standing guard in front of a neat stack of clay photo prints",
      categories: ["privacy"],
      readingMinutes: 9,
      related: [
        { slug: "best-iphone-cleaner-app-no-subscription" },
        { slug: "can-i-undo-deleting-photos-cleaner-app" },
        { slug: "do-photo-cleaner-apps-delete-icloud-photos" },
      ],
    },
    title: "Are Photo Cleaner Apps Safe? Privacy Guide | TidyByte",
    description: "Are photo cleaner apps safe? Learn what permissions they request, risks of cloud processing, and how to verify on-device privacy.",
  }),
  blogPage("best-alternative-to-cleanmyphone", BLOG_LAUNCH, {
    blog: {
      heading: "Best Free Alternative to CleanMyPhone for iPhone",
      imageAlt: "Clay illustration: two rounded clay smartphones side by side on a small podium",
      categories: ["reviews", "comparisons"],
      readingMinutes: 8,
      related: [
        { slug: "best-app-to-delete-similar-photos-iphone-free" },
        { slug: "best-duplicate-photo-finder-free-iphone-2026" },
        { slug: "best-free-photo-cleaner-apps-iphone-2026" },
      ],
    },
    title: "Best Free Alternative to CleanMyPhone | TidyByte",
    description: "Looking for a free alternative to CleanMyPhone? TidyByte offers duplicate detection, blur removal, and storage cleanup — completely free, on your iPhone.",
  }),
  blogPage("best-app-to-delete-similar-photos-iphone-free", BLOG_LAUNCH, {
    breadcrumb: "Best Free App to Delete Similar Photos on iPhone",
    blog: {
      heading: "Best Free App to Delete Similar Photos on iPhone",
      imageAlt: "Clay illustration: a fan of near-identical clay photographs spread like playing cards",
      categories: ["reviews", "tutorials", "comparisons"],
      readingMinutes: 12,
      related: [
        { slug: "best-alternative-to-cleanmyphone" },
        { slug: "best-duplicate-photo-finder-free-iphone-2026" },
        { slug: "best-free-photo-cleaner-apps-iphone-2026" },
      ],
    },
    title: "Best Free App to Delete Similar Photos | TidyByte",
    description: "Find and delete similar photos on iPhone for free. Compare TidyByte, Slidebox, and built-in iOS tools. Vision-based detection, no subscription.",
  }),
  blogPage("best-duplicate-photo-finder-free-iphone-2026", BLOG_LAUNCH, {
    blog: {
      heading: "Best Duplicate Photo Finder for iPhone — Free, 2026",
      imageAlt: "Clay illustration: an oversized clay magnifying glass hovering over two identical clay photographs",
      categories: ["features", "reviews", "comparisons"],
      readingMinutes: 8,
      related: [
        { slug: "best-free-photo-cleaner-apps-iphone-2026" },
        { slug: "best-iphone-cleaner-app-no-subscription" },
        { slug: "best-photo-cleaner-app-iphone-2026" },
      ],
    },
    title: "Best Free Duplicate Photo Finder 2026 | TidyByte",
    description: "Find the best duplicate photo finder for iPhone in 2026. TidyByte, iOS built-in Duplicates, Remo, Slidebox compared. Free tools, honest reviews.",
  }),
  blogPage("best-free-photo-cleaner-apps-iphone-2026", BLOG_LAUNCH, {
    dateModified: "2026-12-13",
    blog: {
      heading: "7 Best Free Photo Cleaner Apps for iPhone in 2026",
      imageAlt: "Clay illustration: three small clay smartphones on a winners podium with a few chunky clay coins scattered at the base",
      categories: ["reviews", "comparisons"],
      readingMinutes: 7,
      related: [
        { slug: "best-duplicate-photo-finder-free-iphone-2026" },
        { slug: "best-iphone-cleaner-app-no-subscription" },
        { slug: "best-photo-cleaner-app-iphone-2026" },
      ],
    },
    title: "7 Best Free Photo Cleaner Apps for iPhone in 2026 | TidyByte",
    description: "Comparing the best free photo cleaner apps for iPhone. TidyByte, CleanMy Phone, Slidebox, and more — features, privacy, and pricing compared.",
  }),
  blogPage("best-iphone-cleaner-app-no-subscription", BLOG_LAUNCH, {
    breadcrumb: "Best iPhone Cleaner App — No Subscription",
    blog: {
      heading: "Best iPhone Cleaner App With No Subscription (2026)",
      imageAlt: "Clay illustration: a clay smartphone leaning against a chubby pink piggy bank with a coin slot",
      categories: ["privacy", "reviews", "comparisons"],
      readingMinutes: 9,
      related: [
        { slug: "best-duplicate-photo-finder-free-iphone-2026" },
        { slug: "best-free-photo-cleaner-apps-iphone-2026" },
        { slug: "best-photo-cleaner-app-iphone-2026" },
      ],
    },
    title: "Best iPhone Cleaner App — No Subscription | TidyByte",
    description: "Looking for the best iPhone cleaner app with no subscription? Compare TidyByte, built-in iOS tools, and one-time-purchase alternatives in this 2026 guide.",
  }),
  blogPage("best-photo-cleaner-app-iphone-2026", BLOG_LAUNCH, {
    dateModified: "2026-12-13",
    breadcrumb: "Best Photo Cleaner App for iPhone 2026",
    blog: {
      heading: "Best Photo Cleaner App for iPhone in 2026",
      imageAlt: "Clay illustration: a clay smartphone wearing a tiny gold trophy hat",
      categories: ["reviews", "comparisons"],
      readingMinutes: 11,
      related: [
        { slug: "best-duplicate-photo-finder-free-iphone-2026" },
        { slug: "best-free-photo-cleaner-apps-iphone-2026" },
        { slug: "best-iphone-cleaner-app-no-subscription" },
      ],
    },
    title: "Best Photo Cleaner App for iPhone 2026 | TidyByte",
    description: "We tested every major iPhone photo cleaner in 2026. Compare privacy, features, pricing, and UX to find the best photo cleaner app for your needs.",
  }),
  blogPage("can-i-undo-deleting-photos-cleaner-app", BLOG_LAUNCH, {
    dateModified: "2026-12-13",
    blog: {
      heading: "Can I Undo Deleting Photos from a Photo Cleaner App?",
      imageAlt: "Clay illustration: a clay photograph hopping back out of a small clay trash bin along a dotted motion arc",
      categories: ["privacy"],
      readingMinutes: 11,
      related: [
        { slug: "are-photo-cleaner-apps-safe" },
        { slug: "best-iphone-cleaner-app-no-subscription" },
        { slug: "do-photo-cleaner-apps-delete-icloud-photos" },
      ],
    },
    title: "Can I Undo Deleting Photos from a Cleaner? | TidyByte",
    description: "Can I undo deleting photos from a cleaner app? Learn about the 30-day recovery window, Recently Deleted, and how TidyByte protects your photos.",
  }),
  blogPage("compress-videos-iphone", BLOG_LAUNCH, {
    dateModified: "2026-12-13",
    blog: {
      heading: "How to Compress Videos on iPhone to Save Space",
      imageAlt: "Clay illustration: a chunky clay film clapperboard being gently pressed into a much smaller cube by two symmetric downward arrows",
      categories: ["tutorials"],
      readingMinutes: 7,
      related: [
        { slug: "how-to-compress-photos-on-iphone" },
        { slug: "convert-live-photos-to-stills-iphone" },
        { slug: "how-to-manage-live-photos-iphone" },
      ],
    },
    title: "How to Compress Videos on iPhone to Save Space | TidyByte",
    description: "iPhone videos too large? Learn how to compress videos directly on your iPhone. Compare quality presets, see real file size reductions, and save gigabytes.",
  }),
  blogPage("convert-live-photos-to-stills-iphone", BLOG_LAUNCH, {
    blog: {
      heading: "How to Convert Live Photos to Still Images on iPhone (Save Space)",
      imageAlt: "Clay illustration: a clay photograph with wavy motion ripple lines on its left half and a crisp flat surface on its right half",
      categories: ["tutorials"],
      readingMinutes: 9,
      related: [
        { slug: "how-to-manage-live-photos-iphone" },
        { slug: "compress-videos-iphone" },
        { slug: "how-to-compress-photos-on-iphone" },
      ],
    },
    title: "Convert Live Photos to Still Images | TidyByte",
    description: "Learn how to convert Live Photos to still images on iPhone. Use the built-in method or batch convert with TidyByte to save storage space fast.",
  }),
  blogPage("do-photo-cleaner-apps-delete-icloud-photos", BLOG_LAUNCH, {
    breadcrumb: "Do Photo Cleaner Apps Delete iCloud Photos Too?",
    blog: {
      heading: "Do Photo Cleaner Apps Delete iCloud Photos Too?",
      imageAlt: "Clay illustration: a chubby clay cloud floating safely above a clay smartphone",
      categories: ["storage", "privacy", "tutorials"],
      readingMinutes: 11,
      summary: "Do photo cleaner apps delete iCloud photos? Learn how iCloud sync works, what happens when you delete via a third-party app, and how TidyByte keeps your…",
      related: [
        { slug: "free-up-icloud-storage-without-deleting-photos" },
        { slug: "how-to-check-iphone-storage-breakdown" },
        { slug: "how-to-clean-iphone-storage-without-deleting-photos" },
      ],
    },
    title: "Do Photo Cleaner Apps Delete iCloud Photos? | TidyByte",
    description: "Do photo cleaner apps delete iCloud photos? Learn how iCloud sync works, what happens when you delete via a third-party app, and how TidyByte keeps your photos safe.",
  }),
  blogPage("duplicate-photo-finder-iphone-free", BLOG_LAUNCH, {
    blog: {
      heading: "Free Duplicate Photo Finder for iPhone",
      imageAlt: "Clay illustration: two identical clay flowers in pots side by side",
      categories: ["features"],
      readingMinutes: 8,
      summary: "Find and remove duplicate photos on your iPhone for free. SHA-256 exact matching and Vision near-duplicate detection run locally; photos are not sent to TidyByte.",
      related: [
        { slug: "best-duplicate-photo-finder-free-iphone-2026" },
        { slug: "how-to-use-tidybyte" },
        { slug: "swipe-left-right-organize-photos" },
      ],
    },
    title: "Free Duplicate Photo Finder for iPhone | TidyByte",
    description: "Find and remove duplicate photos on your iPhone for free. SHA-256 exact matching and Vision near-duplicate detection. 100% on-device, no ads.",
  }),
  blogPage("find-blurry-photos-iphone", BLOG_LAUNCH, {
    dateModified: "2026-12-13",
    blog: {
      heading: "Find & Delete Blurry Photos on Your iPhone",
      imageAlt: "Clay illustration: two clay photographs leaning against each other",
      categories: ["tutorials"],
      readingMinutes: 6,
      summary: "Thousands of blurry, dark, or shaky photos in your camera roll? Learn how TidyByte automatically detects blurry and poorly-exposed photos so you can delete…",
      schemaHeadline: "Find & Delete Blurry Photos on iPhone | Step-by-Step Guide",
      related: [
        { slug: "best-app-to-delete-similar-photos-iphone-free" },
        { slug: "compress-videos-iphone" },
        { slug: "convert-live-photos-to-stills-iphone" },
      ],
    },
    title: "Find & Delete Blurry Photos on iPhone | Step-by-Step Guide",
    description: "Thousands of blurry, dark, or shaky photos in your camera roll? Learn how TidyByte automatically detects blurry and poorly-exposed photos so you can delete them.",
  }),
  blogPage("find-delete-duplicate-photos-iphone", BLOG_LAUNCH, {
    dateModified: "2026-12-13",
    blog: {
      heading: "How to Find and Delete Duplicate Photos on Your iPhone",
      imageAlt: "Clay illustration: a small clay trash bin with a twin pair of identical photographs leaning over its edge",
      categories: ["tutorials"],
      readingMinutes: 4,
      schemaHeadline: "How to Find and Delete Duplicate Photos on Your iPhone (2026 Guide)",
      related: [
        { slug: "how-to-find-duplicate-photos-on-iphone-without-app" },
        { slug: "how-to-stop-duplicate-photos-iphone" },
        { slug: "why-are-there-duplicate-photos-in-my-iphone" },
      ],
    },
    title: "How to Delete Duplicate Photos on iPhone (Free Method) | TidyByte",
    description: "Find and delete exact and similar duplicate photos on your iPhone. Free, step-by-step guide using TidyByte's SHA-256 and Vision-based duplicate finder.",
  }),
  blogPage("find-similar-photos-on-iphone", BLOG_LAUNCH, {
    blog: {
      heading: "How to Find and Remove Similar Photos on iPhone",
      imageAlt: "Clay illustration: a neat row of near-identical clay photographs pinned to a string with tiny clothespins",
      categories: ["tutorials"],
      readingMinutes: 10,
      related: [
        { slug: "best-app-to-delete-similar-photos-iphone-free" },
        { slug: "compress-videos-iphone" },
        { slug: "convert-live-photos-to-stills-iphone" },
      ],
    },
    title: "Find Similar Photos on Your iPhone | TidyByte",
    description: "Learn how to find and remove similar photos on iPhone using TidyByte. Detect near-duplicates with Apple Vision and reclaim storage in minutes.",
  }),
  blogPage("free-up-icloud-storage-without-deleting-photos", BLOG_LAUNCH, {
    breadcrumb: "How to Free Up iCloud Storage Without Deleting Your Photos",
    blog: {
      heading: "How to Free Up iCloud Storage Without Deleting Your Photos",
      imageAlt: "Clay illustration: a plump clay cloud sitting on a tidy stack of photographs with a round gauge beside it pointing to full",
      categories: ["storage", "tutorials"],
      readingMinutes: 9,
      related: [
        { slug: "do-photo-cleaner-apps-delete-icloud-photos" },
        { slug: "how-to-check-iphone-storage-breakdown" },
        { slug: "how-to-clean-iphone-storage-without-deleting-photos" },
      ],
    },
    title: "Free Up iCloud Storage Without Deleting Photos | TidyByte",
    description: "Learn how to free up iCloud storage without deleting photos. Compress videos, remove duplicates, convert Live Photos, and reclaim space with TidyByte.",
  }),
  blogPage("how-much-space-do-live-photos-take", BLOG_LAUNCH, {
    blog: {
      heading: "How Much Space Do Live Photos Take Up on iPhone?",
      imageAlt: "Clay illustration: a yellow clay measuring tape wrapped around a thick stack of photographs",
      categories: ["storage"],
      readingMinutes: 10,
      related: [
        { slug: "do-photo-cleaner-apps-delete-icloud-photos" },
        { slug: "free-up-icloud-storage-without-deleting-photos" },
        { slug: "how-to-check-iphone-storage-breakdown" },
      ],
    },
    title: "How Much Space Do Live Photos Take? | TidyByte",
    description: "Find out how much space Live Photos take on your iPhone. Real file-size numbers, comparison tables, and tips to reclaim storage.",
  }),
  blogPage("how-to-check-iphone-storage-breakdown", BLOG_LAUNCH, {
    blog: {
      heading: "How to Check Your iPhone Storage Breakdown",
      imageAlt: "Clay illustration: a clay smartphone whose screen is a colorful round donut chart with chunky segments",
      categories: ["storage", "tutorials"],
      readingMinutes: 9,
      related: [
        { slug: "do-photo-cleaner-apps-delete-icloud-photos" },
        { slug: "free-up-icloud-storage-without-deleting-photos" },
        { slug: "how-to-clean-iphone-storage-without-deleting-photos" },
      ],
    },
    title: "How to Check iPhone Storage Breakdown | TidyByte",
    description: "Learn how to check your iPhone storage breakdown in Settings. Understand each category, what Other storage means, and how TidyByte gives deeper insight.",
  }),
  blogPage("how-to-clean-iphone-before-selling", BLOG_LAUNCH, {
    blog: {
      heading: "How to Clean Up Your iPhone Before Selling or Trading In",
      imageAlt: "Clay illustration: a clay smartphone tucked into a gift box with a big bow on top",
      categories: ["tutorials"],
      readingMinutes: 11,
      related: [
        { slug: "best-app-to-delete-similar-photos-iphone-free" },
        { slug: "compress-videos-iphone" },
        { slug: "convert-live-photos-to-stills-iphone" },
      ],
    },
    title: "Clean Your iPhone Before Selling It | TidyByte",
    description: "Step-by-step guide to clean your iPhone before selling. Back up photos, remove personal data, and factory reset safely with TidyByte.",
  }),
  blogPage("how-to-clean-iphone-storage-without-deleting-photos", BLOG_LAUNCH, {
    blog: {
      heading: "How to Clean iPhone Storage Without Deleting a Single Photo",
      imageAlt: "Clay illustration: a balanced clay scale: a smartphone on one side and a glass jar full of tiny photographs on the other",
      categories: ["storage", "tutorials"],
      readingMinutes: 8,
      related: [
        { slug: "do-photo-cleaner-apps-delete-icloud-photos" },
        { slug: "free-up-icloud-storage-without-deleting-photos" },
        { slug: "how-to-check-iphone-storage-breakdown" },
      ],
    },
    title: "Clean iPhone Storage Without Deleting Photos | TidyByte",
    description: "Free up storage on iPhone without deleting photos. Compress videos, shrink photos, and convert Live Photos with TidyByte — free and on-device.",
  }),
  blogPage("how-to-clean-up-iphone-for-free", BLOG_LAUNCH, {
    blog: {
      heading: "How to Clean Up Your iPhone Storage for Free",
      imageAlt: "Clay illustration: a clay smartphone being swept by a small broom with a few dust puffs",
      categories: ["tutorials"],
      readingMinutes: 9,
      related: [
        { slug: "best-app-to-delete-similar-photos-iphone-free" },
        { slug: "compress-videos-iphone" },
        { slug: "convert-live-photos-to-stills-iphone" },
      ],
    },
    title: "How to Clean Up Your iPhone for Free | TidyByte",
    description: "Free guide to clean up iPhone storage: photos, apps, cache, messages, and Safari data. Step-by-step checklist to reclaim gigabytes without paying anything.",
  }),
  blogPage("how-to-clean-up-iphone-photo-library-fast", BLOG_LAUNCH, {
    blog: {
      heading: "How to Clean Up Your iPhone Photo Library in 15 Minutes",
      imageAlt: "Clay illustration: a chunky clay stopwatch next to a tall stack of photographs with the top few photos sliding off into a tray",
      categories: ["tutorials"],
      readingMinutes: 10,
      related: [
        { slug: "how-to-find-large-files-in-iphone-photo-library" },
        { slug: "how-to-finish-photo-cleanup-in-one-session" },
        { slug: "why-are-there-duplicate-photos-in-my-iphone" },
      ],
    },
    title: "Clean Up Your iPhone Photo Library Fast | TidyByte",
    description: "Learn how to clear iPhone photos fast with TidyByte's swipe workflow. Review 500+ photos in 15 minutes with this speed-focused cleanup protocol.",
  }),
  blogPage("how-to-clean-up-screenshots-on-iphone", BLOG_LAUNCH, {
    blog: {
      heading: "How to Clean Up Screenshots on Your iPhone",
      imageAlt: "Clay illustration: a clay smartphone tipping forward and dropping screenshot cards into a neat clay tray below",
      categories: ["tutorials"],
      readingMinutes: 8,
      summary: "Learn how to clean up screenshots on your iPhone. Find, batch delete, and organize screenshots fast with TidyByte's free screenshot cleaner.",
      related: [
        { slug: "how-to-delete-screenshots-from-iphone" },
        { slug: "best-app-to-delete-similar-photos-iphone-free" },
        { slug: "compress-videos-iphone" },
      ],
    },
    title: "How to Clean Up Screenshots on Your iPhone | TidyByte",
    description: "Learn how to clean up screenshots on your iPhone. Find, batch delete, and organize screenshots fast with TidyByte's free screenshot cleaner tool.",
  }),
  blogPage("how-to-compress-photos-on-iphone", BLOG_LAUNCH, {
    blog: {
      heading: "How to Compress Photos on Your iPhone to Save Space",
      imageAlt: "Clay illustration: a thick stack of clay photographs being pressed by a flat clay press into a much thinner stack",
      categories: ["tutorials"],
      readingMinutes: 8,
      related: [
        { slug: "compress-videos-iphone" },
        { slug: "convert-live-photos-to-stills-iphone" },
        { slug: "how-to-manage-live-photos-iphone" },
      ],
    },
    title: "How to Compress Photos on Your iPhone | TidyByte",
    description: "Learn how to compress photos on your iPhone to save storage. Compare HEIF vs JPEG, quality presets, batch compression, and when to compress vs delete.",
  }),
  blogPage("how-to-delete-photos-fast-on-iphone", BLOG_LAUNCH, {
    blog: {
      heading: "How to Delete Photos from iPhone Fast",
      imageAlt: "Clay illustration: a small conveyor belt carrying clay photographs toward a rounded trash bin",
      categories: ["tutorials"],
      readingMinutes: 11,
      related: [
        { slug: "how-to-delete-screenshots-from-iphone" },
        { slug: "best-app-to-delete-similar-photos-iphone-free" },
        { slug: "compress-videos-iphone" },
      ],
    },
    title: "How to Delete Photos Fast on Your iPhone | TidyByte",
    description: "Compare every method to delete photos from iPhone fast: manual, batch select, and TidyByte swipe. See real time estimates for 1,000 photos.",
  }),
  blogPage("how-to-delete-screenshots-from-iphone", BLOG_LAUNCH, {
    blog: {
      heading: "How to Delete Screenshots from Your iPhone",
      imageAlt: "Clay illustration: a marching line of clay screenshot cards walking up a tiny ramp into an open trash bin",
      categories: ["tutorials"],
      readingMinutes: 9,
      related: [
        { slug: "how-to-clean-up-screenshots-on-iphone" },
        { slug: "how-to-delete-photos-fast-on-iphone" },
        { slug: "best-app-to-delete-similar-photos-iphone-free" },
      ],
    },
    title: "How to Delete Screenshots from Your iPhone | TidyByte",
    description: "Learn how to delete screenshots from your iPhone step by step. Use the manual method or TidyByte's batch cleaner to reclaim storage fast.",
  }),
  blogPage("how-to-find-burst-photos-on-iphone", BLOG_LAUNCH, {
    blog: {
      heading: "How to Find and Clean Up Burst Photos on Your iPhone",
      imageAlt: "Clay illustration: a wide fan of clay photographs spread like a deck of cards",
      categories: ["tutorials"],
      readingMinutes: 8,
      related: [
        { slug: "best-app-to-delete-similar-photos-iphone-free" },
        { slug: "compress-videos-iphone" },
        { slug: "convert-live-photos-to-stills-iphone" },
      ],
    },
    title: "How to Find and Clean Up Burst Photos on iPhone | TidyByte",
    description: "Learn how to find and delete burst photos iPhone users accumulate. Free step-by-step guide using TidyByte's burst picker workflow.",
  }),
  blogPage("how-to-find-duplicate-photos-on-iphone-without-app", BLOG_LAUNCH, {
    blog: {
      heading: "How to Find Duplicate Photos on iPhone Without an App",
      imageAlt: "Clay illustration: a clay magnifying glass held over a smartphone showing two identical photo thumbnails",
      categories: ["tutorials"],
      readingMinutes: 2,
      related: [
        { slug: "find-delete-duplicate-photos-iphone" },
        { slug: "how-to-stop-duplicate-photos-iphone" },
        { slug: "why-are-there-duplicate-photos-in-my-iphone" },
      ],
    },
    title: "Find Duplicate Photos Without an App | TidyByte",
    description: "Find Duplicates in Apple Photos, merge copies safely, and learn when to review similar shots instead. Includes steps for a missing Duplicates collection.",
  }),
  blogPage("how-to-find-large-files-in-iphone-photo-library", BLOG_LAUNCH, {
    blog: {
      heading: "How to Find Large Files in Your iPhone Photo Library",
      imageAlt: "Clay illustration: a giant clay photograph on a seesaw outweighing a pile of tiny photographs on the other end",
      categories: ["storage", "tutorials"],
      readingMinutes: 9,
      related: [
        { slug: "do-photo-cleaner-apps-delete-icloud-photos" },
        { slug: "free-up-icloud-storage-without-deleting-photos" },
        { slug: "how-to-check-iphone-storage-breakdown" },
      ],
    },
    title: "Find Large Files in Your iPhone Photo Library | TidyByte",
    description: "Learn how to find large files in your iPhone photo library. Identify videos, ProRes clips, panoramas, and slow-mo files eating your storage with TidyByte.",
  }),
  blogPage("how-to-finish-photo-cleanup-in-one-session", BLOG_LAUNCH, {
    blog: {
      heading: "How to Actually Finish Cleaning Your Photo Library (In One Session)",
      imageAlt: "Clay illustration: a checkered finish flag planted beside a tidy shelf of labeled clay photo albums",
      categories: ["tutorials"],
      readingMinutes: 11,
      related: [
        { slug: "how-to-clean-up-iphone-photo-library-fast" },
        { slug: "how-to-find-large-files-in-iphone-photo-library" },
        { slug: "why-are-there-duplicate-photos-in-my-iphone" },
      ],
    },
    title: "Finish Photo Cleanup in One Session | TidyByte",
    description: "Stop abandoning photo cleanup halfway through. Learn how binary swipe decisions and a 30-minute protocol help you finish photo cleanup in a single session.",
  }),
  blogPage("how-to-manage-live-photos-iphone", BLOG_LAUNCH, {
    blog: {
      heading: "How to Manage Live Photos and Save Space on iPhone",
      imageAlt: "Clay illustration: a clay photograph with gentle ripple lines around it and a chunky pause button floating at its corner",
      categories: ["tutorials"],
      readingMinutes: 10,
      related: [
        { slug: "convert-live-photos-to-stills-iphone" },
        { slug: "compress-videos-iphone" },
        { slug: "how-to-compress-photos-on-iphone" },
      ],
    },
    title: "How to Manage Live Photos on Your iPhone | TidyByte",
    description: "Learn how to manage Live Photos on iPhone — what they are, how much space they use, how to convert or turn them off, and batch cleanup with TidyByte.",
  }),
  blogPage("how-to-organize-iphone-photos", BLOG_LAUNCH, {
    blog: {
      heading: "How to Organize Thousands of iPhone Photos",
      imageAlt: "Clay illustration: a set of small labeled clay drawer trays",
      categories: ["tutorials"],
      readingMinutes: 10,
      summary: "A practical system to organize iPhone photos at scale. Use TidyByte's swipe workflow and smart categories to cut decision fatigue and sort your library fast.",
      related: [
        { slug: "best-app-to-delete-similar-photos-iphone-free" },
        { slug: "compress-videos-iphone" },
        { slug: "convert-live-photos-to-stills-iphone" },
      ],
    },
    title: "How to Organize Thousands of iPhone Photos | TidyByte",
    description: "A practical system to organize iPhone photos at scale. Use TidyByte's swipe workflow and smart categories to cut decision fatigue and sort fast.",
  }),
  blogPage("how-to-organize-thousands-of-photos-iphone", BLOG_LAUNCH, {
    blog: {
      heading: "How to Organize 10,000+ Photos on Your iPhone",
      imageAlt: "Clay illustration: a tiny clay forklift stacking pallets of miniature photographs into a tall neat tower",
      categories: ["tutorials"],
      readingMinutes: 11,
      related: [
        { slug: "best-app-to-delete-similar-photos-iphone-free" },
        { slug: "compress-videos-iphone" },
        { slug: "convert-live-photos-to-stills-iphone" },
      ],
    },
    title: "Organize 10,000+ Photos on Your iPhone | TidyByte",
    description: "Learn how to organize thousands of photos on iPhone with a proven swipe system, smart categories, and album habits that actually stick.",
  }),
  blogPage("how-to-stop-duplicate-photos-iphone", BLOG_LAUNCH, {
    blog: {
      heading: "How to Stop Getting Duplicate Photos on Your iPhone",
      imageAlt: "Clay illustration: a rounded stop sign on a short post with two identical clay photographs bouncing off it in mid-air",
      categories: ["tutorials"],
      readingMinutes: 11,
      related: [
        { slug: "find-delete-duplicate-photos-iphone" },
        { slug: "how-to-find-duplicate-photos-on-iphone-without-app" },
        { slug: "why-are-there-duplicate-photos-in-my-iphone" },
      ],
    },
    title: "How to Stop Getting Duplicate Photos | TidyByte",
    description: "Stop duplicate photos on your iPhone for good. Learn how HDR settings, iCloud sync, and messaging apps create copies and how to prevent them.",
  }),
  blogPage("how-to-use-tidybyte", BLOG_LAUNCH, {
    blog: {
      heading: "How to Use TidyByte: Complete Beginner's Guide",
      imageAlt: "Clay illustration: a chunky clay hand flicking a photograph card off a smartphone screen",
      categories: ["features", "tutorials"],
      readingMinutes: 8,
      related: [
        { slug: "swipe-left-right-organize-photos" },
        { slug: "iphone-storage-full-free-up-space" },
        { slug: "tidybyte-review" },
      ],
    },
    title: "How to Use TidyByte: Complete Guide | TidyByte",
    description: "Learn how to use TidyByte with this step-by-step guide. Download, set up permissions, swipe through photos, and master every cleanup tool.",
  }),
  blogPage("iphone-storage-full-but-no-photos", BLOG_LAUNCH, {
    blog: {
      heading: "iPhone Storage Full But I Have No Photos? Here's Why",
      imageAlt: "Clay illustration: an overstuffed clay smartphone bulging like a stuffed suitcase",
      categories: ["storage"],
      readingMinutes: 8,
      summary: "Your iPhone says storage is full but you have no photos? Learn what's eating your space — from Other storage to app caches — and how TidyByte's dashboard…",
      related: [
        { slug: "iphone-storage-full-free-up-space" },
        { slug: "do-photo-cleaner-apps-delete-icloud-photos" },
        { slug: "free-up-icloud-storage-without-deleting-photos" },
      ],
    },
    title: "iPhone Storage Full But No Photos? Here's Why | TidyByte",
    description: "Your iPhone says storage is full but you have no photos? Learn what's eating your space — from Other storage to app caches — and how TidyByte's dashboard reveals it.",
  }),
  blogPage("iphone-storage-full-free-up-space", BLOG_LAUNCH, {
    dateModified: "2026-12-13",
    blog: {
      heading: "iPhone Storage Full? Here's Exactly How to Free Up Space in 2026",
      imageAlt: "Clay illustration: a suitcase-shaped clay phone with its lid open and a few items gently floating up and out",
      categories: ["storage", "tutorials"],
      readingMinutes: 8,
      summary: "Your iPhone says storage is full but you don't know what to delete. This guide walks you through every method — from built-in tools to TidyByte's…",
      schemaDescription: "Your iPhone says storage is full but you don't know what to delete. This guide walks you through every method — from built-in tools to TidyByte's swipe-to-clean workflow.",
      related: [
        { slug: "iphone-storage-full-but-no-photos" },
        { slug: "do-photo-cleaner-apps-delete-icloud-photos" },
        { slug: "free-up-icloud-storage-without-deleting-photos" },
      ],
    },
    title: "iPhone Storage Full? How to Free Up Space | TidyByte",
    description: "Your iPhone says storage is full but you don't know what to delete. Every method, from built-in tools to TidyByte's swipe-to-clean workflow — free, on-device.",
  }),
  blogPage("open-source-iphone-photo-cleaner", BLOG_LAUNCH, {
    blog: {
      heading: "Why Open Source Photo Apps Are Safer (And TidyByte Is One)",
      imageAlt: "Clay illustration: a clay smartphone with a small hinged lid flipped open",
      categories: ["privacy"],
      readingMinutes: 10,
      related: [
        { slug: "are-photo-cleaner-apps-safe" },
        { slug: "best-iphone-cleaner-app-no-subscription" },
        { slug: "can-i-undo-deleting-photos-cleaner-app" },
      ],
    },
    title: "Open Source iPhone Photo Cleaner — Why It Matters | TidyByte",
    description: "Learn why an open source photo cleaner for iOS is safer. Audit TidyByte's code on GitHub, verify zero network calls, and take control of your privacy.",
  }),
  blogPage("swipe-left-right-organize-photos", BLOG_LAUNCH, {
    blog: {
      heading: "Swipe Left to Delete, Right to Keep: Organize Photos Fast",
      imageAlt: "Clay illustration: a large arrow pointing left and a large arrow pointing right with a single photograph card caught mid-swipe between them",
      categories: ["features", "tutorials"],
      readingMinutes: 8,
      related: [
        { slug: "how-to-use-tidybyte" },
        { slug: "best-app-to-delete-similar-photos-iphone-free" },
        { slug: "best-duplicate-photo-finder-free-iphone-2026" },
      ],
    },
    title: "Swipe Left Right to Organize Photos | TidyByte",
    description: "Learn how to swipe left right to organize photos fast. Delete or keep images with a single gesture and clean up your iPhone library in minutes.",
  }),
  blogPage("tidybyte-review", BLOG_LAUNCH, {
    blog: {
      heading: "TidyByte Review: Is It the Best Free Photo Cleaner?",
      imageAlt: "Clay illustration: a clay magnifying glass resting over a smartphone that shows a small checklist with check marks",
      categories: ["features", "reviews"],
      readingMinutes: 9,
      related: [
        { slug: "best-duplicate-photo-finder-free-iphone-2026" },
        { slug: "how-to-use-tidybyte" },
        { slug: "best-alternative-to-cleanmyphone" },
      ],
    },
    title: "TidyByte Review: The Free Photo Cleaner | TidyByte",
    description: "An honest TidyByte review covering features, privacy, speed, and limitations. Find out if this free, on-device photo cleaner is right for you.",
    dateModified: "2026-12-12",
  }),
  blogPage("tidybyte-vs-gemini-photos", BLOG_LAUNCH, {
    breadcrumb: "TidyByte vs CleanMy Phone (formerly Gemini Photos): Free vs Paid Compared",
    blog: {
      heading: "TidyByte vs CleanMy Phone (formerly Gemini Photos): Free vs Paid Compared",
      imageAlt: "Clay illustration: two clay smartphones facing off on a background split into a pink half and a teal half",
      categories: ["comparisons"],
      readingMinutes: 11,
      schemaHeadline: "TidyByte vs CleanMy Phone (formerly Gemini Photos): Free vs Paid Compared",
      related: [
        { slug: "tidybyte-vs-slidebox" },
        { slug: "tidybyte-vs-smart-cleaner" },
        { slug: "best-iphone-cleaner-app-no-subscription" },
      ],
    },
    title: "TidyByte vs CleanMy Phone (formerly Gemini Photos): Free vs Paid",
    description: "TidyByte vs CleanMy Phone, formerly Gemini Photos: compare features, pricing, and privacy. TidyByte is free and processes photos on your device.",
  }),
  blogPage("tidybyte-vs-slidebox", BLOG_LAUNCH, {
    breadcrumb: "TidyByte vs Slidebox: Swipe Photo Cleaners Compared",
    blog: {
      heading: "TidyByte vs Slidebox: Swipe Photo Cleaners Compared",
      imageAlt: "Clay illustration: two clay smartphones side by side",
      categories: ["comparisons"],
      readingMinutes: 8,
      related: [
        { slug: "tidybyte-vs-gemini-photos", heading: "TidyByte vs CleanMy Phone (formerly Gemini Photos)" },
        { slug: "tidybyte-vs-smart-cleaner" },
        { slug: "best-alternative-to-cleanmyphone" },
      ],
    },
    title: "TidyByte vs Slidebox: Swipe Photo Cleaners Compared",
    description: "Compare TidyByte and Slidebox, two swipe-based iPhone photo cleaners. Compare features, pricing, and privacy.",
  }),
  blogPage("tidybyte-vs-smart-cleaner", BLOG_LAUNCH, {
    breadcrumb: "TidyByte vs Smart Cleaner: Free Photo Cleanup Compared",
    blog: {
      heading: "TidyByte vs Smart Cleaner: Free Photo Cleanup Compared",
      imageAlt: "Clay illustration: three clay smartphones of slightly different heights standing on a podium",
      categories: ["comparisons"],
      readingMinutes: 11,
      related: [
        { slug: "tidybyte-vs-gemini-photos", heading: "TidyByte vs CleanMy Phone: Free vs Paid" },
        { slug: "tidybyte-vs-slidebox" },
        { slug: "best-alternative-to-cleanmyphone" },
      ],
    },
    title: "TidyByte vs Smart Cleaner: Free vs Paid | TidyByte",
    description: "TidyByte vs Smart Cleaner: free, open-source photo cleanup vs an app with in-app purchases. Compare price, privacy, and features.",
  }),
  blogPage("tinder-for-photos-app", BLOG_LAUNCH, {
    breadcrumb: "The 'Tinder for Photos' Method",
    blog: {
      heading: "The 'Tinder for Photos' Method: Why Swiping Works for Photo Cleanup",
      imageAlt: "Clay illustration: a chunky clay hand flicking a heart-topped photograph card to the right while a plain card exits to the left",
      categories: ["features"],
      readingMinutes: 9,
      related: [
        { slug: "best-duplicate-photo-finder-free-iphone-2026" },
        { slug: "duplicate-photo-finder-iphone-free" },
        { slug: "how-to-use-tidybyte" },
      ],
    },
    title: "The 'Tinder for Photos' Method | TidyByte",
    description: "Discover why the swipe interface works for photo cleanup. Learn the psychology behind binary decisions and how a Tinder for photos app helps you clean faster.",
  }),
  blogPage("why-are-there-duplicate-photos-in-my-iphone", BLOG_LAUNCH, {
    breadcrumb: "Why Are There Duplicate Photos in My iPhone Library?",
    blog: {
      heading: "Why Are There Duplicate Photos in My iPhone Library?",
      imageAlt: "Clay illustration: a clay smartphone with a tiny conveyor belt printing pairs of identical photographs out of its screen",
      categories: ["tutorials"],
      readingMinutes: 10,
      related: [
        { slug: "find-delete-duplicate-photos-iphone" },
        { slug: "how-to-clean-up-iphone-photo-library-fast" },
        { slug: "how-to-find-duplicate-photos-on-iphone-without-app" },
      ],
    },
    title: "Why Are There Duplicate Photos on My iPhone? | TidyByte",
    description: "Learn why duplicate photos appear in your iPhone library from iCloud sync, HDR mode, burst shots, messaging apps, editing, and backup restores. Fix it free.",
  }),
  blogPage("tidybyte-vs-google-photos", "2026-12-13T00:00:00Z", {
    blog: {
      heading: "TidyByte vs Google Photos: On-Device Cleanup vs Cloud Backup",
      imageAlt: "Clay illustration: a clay cloud with uploaded photographs beside a clay smartphone cleaning its own photo stack on the device.",
      categories: ["comparisons"],
      readingMinutes: 5,
      related: [
        { slug: "are-photo-cleaner-apps-safe" },
        { slug: "open-source-iphone-photo-cleaner" },
        { slug: "can-i-undo-deleting-photos-cleaner-app" },
      ],
    },
    title: "TidyByte vs Google Photos: Cleanup vs Cloud | TidyByte",
    description: "Compare TidyByte and Google Photos: on-device iPhone cleanup vs cloud backup. See cost, accounts, processing location, and what deletion affects.",
  }),
  blogPage("empty-recently-deleted-free-space", "2026-12-13T00:00:00Z", {
    blog: {
      heading: "Empty Recently Deleted to Free Space on iPhone",
      imageAlt: "Clay illustration: a small clay trash bin being emptied of clay photographs while a clay smartphone shows free space.",
      categories: ["storage"],
      readingMinutes: 4,
      related: [
        { slug: "can-i-undo-deleting-photos-cleaner-app" },
        { slug: "iphone-storage-full-free-up-space" },
        { slug: "do-photo-cleaner-apps-delete-icloud-photos" },
      ],
    },
    title: "Empty Recently Deleted to Free Space Now | TidyByte",
    description: "Deleted photos stay in Recently Deleted for about 30 days and still take space. Learn how to empty the album safely and free space now.",
  }),
  blogPage("cleanup-limited-photo-access", "2026-12-13T00:00:00Z", {
    blog: {
      heading: "Clean Up Photos With Limited Photo Access",
      imageAlt: "Clay illustration: a clay smartphone with a small gate open to a selected row of clay photographs and the rest closed off.",
      categories: ["tutorials"],
      readingMinutes: 4,
      related: [
        { slug: "how-to-organize-thousands-of-photos-iphone" },
        { slug: "are-photo-cleaner-apps-safe" },
        { slug: "how-to-use-tidybyte" },
      ],
    },
    title: "Cleanup With Limited Photo Access on iPhone | TidyByte",
    description: "Use Limited Photo Access with TidyByte. Clean only the photos you select, add more in iOS Settings, and resume where you stopped.",
  }),
  blogPage("clean-up-ipad-photos", "2026-12-13T00:00:00Z", {
    blog: {
      heading: "How to Clean Up Photos on iPad",
      imageAlt: "Clay illustration: a wide clay tablet in landscape orientation showing a neat grid of clay photographs.",
      categories: ["tutorials"],
      readingMinutes: 4,
      related: [
        { slug: "how-to-organize-iphone-photos" },
        { slug: "how-to-use-tidybyte" },
        { slug: "how-to-organize-thousands-of-photos-iphone" },
      ],
    },
    title: "Clean Up iPad Photos: A Simple Guide | TidyByte",
    description: "Clean up iPad photos with TidyByte's universal app. Same tools on a larger screen, in portrait and landscape, free with no account needed.",
  }),
  blogPage("compress-prores-4k-video-iphone", "2026-12-13T00:00:00Z", {
    blog: {
      heading: "How to Compress ProRes and 4K Video on iPhone",
      imageAlt: "Clay illustration: a large clay video frame being pressed into a smaller clay video frame by two downward arrows.",
      categories: ["tutorials"],
      readingMinutes: 4,
      related: [
        { slug: "compress-videos-iphone" },
        { slug: "how-to-find-large-files-in-iphone-photo-library" },
        { slug: "how-to-compress-photos-on-iphone" },
      ],
    },
    title: "Compress ProRes and 4K Video on iPhone | TidyByte",
    description: "Compress ProRes and 4K video on iPhone with sharing presets. Check the result size first, then decide whether to keep the original file.",
  }),
  blogPage("convert-heic-to-jpeg-iphone", "2026-12-13T00:00:00Z", {
    blog: {
      heading: "How to Convert HEIC Photos to JPEG on iPhone",
      imageAlt: "Clay illustration: two clay photograph cards side by side, one smaller than the other.",
      categories: ["tutorials"],
      readingMinutes: 6,
      related: [
        { slug: "how-to-compress-photos-on-iphone" },
        { slug: "how-to-manage-live-photos-iphone" },
        { slug: "compress-videos-iphone" },
      ],
    },
    title: "Convert HEIC to JPEG on iPhone | TidyByte",
    description: "Convert HEIC photos to JPEG copies on iPhone for websites, printers, and non-Apple devices. Keep your originals and choose what to delete.",
  }),
  blogPage("find-oldest-photos-iphone", "2026-12-13T00:00:00Z", {
    blog: {
      heading: "How to Find the Oldest Photos on Your iPhone",
      imageAlt: "Clay illustration: a stack of clay photographs with the oldest, faded card on top.",
      categories: ["tutorials"],
      readingMinutes: 7,
      related: [
        { slug: "how-to-organize-thousands-of-photos-iphone" },
        { slug: "how-to-clean-up-iphone-for-free" },
        { slug: "how-to-clean-up-iphone-photo-library-fast" },
      ],
    },
    title: "How to Find Oldest Photos on iPhone | TidyByte",
    description: "Find the oldest photos on iPhone by date. Review the earliest months first, sort by album, and delete only after you confirm each item.",
  }),
  blogPage("iphone-storage-not-going-down-after-deleting", "2026-12-13T00:00:00Z", {
    blog: {
      heading: "iPhone Storage Not Going Down After Deleting Photos?",
      imageAlt: "Clay illustration: a clay smartphone with a round storage gauge that stays at full beside a small trash bin.",
      categories: ["storage"],
      readingMinutes: 6,
      related: [
        { slug: "empty-recently-deleted-free-space" },
        { slug: "iphone-storage-full-but-no-photos" },
        { slug: "iphone-storage-full-free-up-space" },
      ],
    },
    title: "Storage Not Going Down After Deleting? | TidyByte",
    description: "iPhone storage did not go down after you deleted photos? Check Recently Deleted, sync status, and other storage to find where the space is held.",
  }),
  blogPage("archive-iphone-photos-before-deleting", "2026-12-13T00:00:00Z", {
    blog: {
      heading: "How to Archive iPhone Photos Before You Delete Them",
      imageAlt: "Clay illustration: a clay smartphone beside a labeled clay storage box, with photo cards moving into the box.",
      categories: ["tutorials"],
      readingMinutes: 7,
      related: [
        { slug: "how-to-clean-iphone-before-selling" },
        { slug: "iphone-storage-full-free-up-space" },
        { slug: "how-to-clean-up-iphone-for-free" },
      ],
    },
    title: "Archive iPhone Photos Before Deleting | TidyByte",
    description: "Archive iPhone photos to a computer before you delete them. Copy, verify that files open and counts match, then delete with a safety window.",
  }),
  blogPage("keep-both-vs-replace-trash-original", "2026-12-13T00:00:00Z", {
    blog: {
      heading: "Keep Both vs Replace & Trash Original on Mac",
      imageAlt: "Clay illustration: two clay photo copies side by side, one marked with a plus sign and one next to a small clay trash bin.",
      categories: ["features"],
      readingMinutes: 5,
      related: [
        { slug: "compress-videos-iphone" },
        { slug: "how-to-compress-photos-on-iphone" },
        { slug: "how-to-clean-iphone-storage-without-deleting-photos" },
      ],
    },
    title: "Keep Both vs Replace & Trash Original on Mac | TidyByte",
    description: "TidyByte for Mac offers Keep Both and Replace & Trash Original for compressed photos. Learn what each mode does, when to use it, and how to recover the original.",
  }),
  blogPage("verify-photo-cleaner-no-network-calls", "2026-12-13T00:00:00Z", {
    blog: {
      heading: "How to Verify a Photo Cleaner Makes No Network Calls",
      imageAlt: "Clay illustration: a clay magnifying glass held over a clay smartphone showing small photo thumbnails.",
      categories: ["privacy"],
      readingMinutes: 7,
      related: [
        { slug: "open-source-iphone-photo-cleaner" },
        { slug: "are-photo-cleaner-apps-safe" },
        { slug: "can-i-undo-deleting-photos-cleaner-app" },
      ],
    },
    title: "Verify a Photo Cleaner Makes No Network Calls | TidyByte",
    description: "Learn how to verify a photo cleaner makes no network calls for core cleanup. Read the source, check permissions and SDKs, read the privacy label, and watch traffic.",
  }),
  blogPage("clean-whatsapp-media-iphone", "2026-12-13T00:00:00Z", {
    blog: {
      heading: "How to Clean WhatsApp Media on Your iPhone",
      imageAlt: "Clay illustration: a round clay chat bubble filled with small clay photo cards.",
      categories: ["tutorials"],
      readingMinutes: 6,
      related: [
        { slug: "how-to-clean-up-screenshots-on-iphone" },
        { slug: "how-to-clean-up-iphone-photo-library-fast" },
        { slug: "iphone-storage-full-free-up-space" },
      ],
    },
    title: "How to Clean WhatsApp Media on Your iPhone | TidyByte",
    description: "WhatsApp media fills your iPhone photo library. Turn down auto-download, review saved chat media in TidyByte, and check in-app storage in WhatsApp settings.",
  }),
  blogPage("find-receipts-text-screenshots-iphone", "2026-12-13T00:00:00Z", {
    blog: {
      heading: "Find Receipts and Text Screenshots on iPhone",
      imageAlt: "Clay illustration: a clay receipt with chunky clay text lines next to a clay magnifying glass.",
      categories: ["features"],
      readingMinutes: 6,
      related: [
        { slug: "how-to-clean-up-screenshots-on-iphone" },
        { slug: "how-to-delete-screenshots-from-iphone" },
        { slug: "how-to-organize-iphone-photos" },
      ],
    },
    title: "Find Receipts in Text Screenshots on iPhone | TidyByte",
    description: "Find receipts, tickets, and documents in iPhone photos with on-device plain-language search. Review text screenshots, then delete only files you confirm.",
  }),
];

// Article schema and dates come from typed metadata.
function withDates(meta: PageMeta): PageMeta {
  let headTail = meta.headTail;
  for (const field of ["datePublished", "dateModified"] as const) {
    const marker = `{{${field}}}`;
    if (!headTail.includes(marker)) continue;
    const value = meta[field];
    if (!value) throw new Error(`missing ${field} for ${meta.route}`);
    headTail = headTail.replaceAll(marker, value);
  }
  return { ...meta, headTail };
}

const blogPostCount = CORE_PAGES.filter((page) => page.blog).length;
export const PAGES: PageMeta[] = [...CORE_PAGES, ...TOOL_PAGES].map((page) =>
  withDates({ ...page, description: page.description.replaceAll("{{BLOG_COUNT}}", String(blogPostCount)) }),
);
