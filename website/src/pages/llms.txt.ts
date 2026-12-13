import type { APIRoute } from "astro";
import { PAGES } from "../data/pages";
import appStore from "../data/app-store-releases.json";
import { IOS_VERSION, MAC_RELEASE } from "../data/releases";
import { TOOLS, plain } from "../data/tools";
import { ALL_LANGUAGES } from "../data/languages";
import { blogPosts, plainDescription, plainTitle, urlFor } from "../lib/llms";

// Short machine-readable index. Points AI crawlers at the full text, the
// per-page Markdown routes, and one URL per feature. Regenerated every
// build from page data, so it can never describe a page that no longer
// exists.
export const GET: APIRoute = () => {
  const core = PAGES.filter(
    (p) =>
      !p.route.startsWith("/blog/") &&
      p.route !== "/404" &&
      !TOOLS.some((t) => p.route === `/${t.slug}`),
  );
  const posts = blogPosts();
  const lastContentDate =
    PAGES.map((p) => p.dateModified)
      .filter((d): d is string => Boolean(d))
      .sort()
      .at(-1) ?? "2026-12-13";
  // The Mac pages get a question-style line — the query the page is the
  // answer to — in place of the bare meta description. GEO extractors quote
  // a question back more reliably than a description fragment.
  const pageAnswers: Record<string, string> = {
    "/mac":
      "What does a Mac cleaner that asks first find, and how does it keep deletions safe? A free, open-source cleaner and system monitor for macOS 26: caches, developer files, duplicates, large and old files, photos, and app leftovers — nothing changes until you approve.",
    "/activity-monitor-alternative":
      "What does an Activity Monitor alternative for Mac add over the built-in tool? Apps instead of processes, per-app stats, a year of local history, alerts, menu bar items, and views for dev servers, coding agents, and containers — free and entirely local.",
  };
  const body = [
    "# TidyByte",
    "",
    "> TidyByte is a free iPhone storage and photo cleaner: review junk photos, duplicates, screenshots and blurry pictures, convert Live Photos, and compress videos and images. Core iPhone-library cleanup runs on-device; no photos are sent to TidyByte. In builds with Google Photos enabled, the optional source connects directly to Google for selected items.",
    "",
    "TidyByte is a free, MIT-licensed iPhone and iPad app (iOS 17+) for cleaning up the photo library. The core flow is a Tinder-style swipe deck: left deletes, right keeps, and nothing is removed until you confirm a review screen. Around the swipe sit thirteen focused tools — duplicates (exact, by SHA-256, plus visually similar via Apple Vision), similar photos, screenshots, text photos, screen recordings, chat media, blurry photos, smart categories, large files, burst photos, Live Photo conversion, video compression, and photo compression — plus a storage dashboard that breaks the library down by type and an on-device ledger of everything cleaned. iPhone-library cleanup uses Apple's Photos and Vision frameworks on-device; no photos are sent to TidyByte. In builds with Google Photos enabled, the optional source connects directly to Google for sign-in, storage quota, and items the user selects. Google previews are fetched to the device for local scanning.",
    "",
    "TidyByte for Mac is a free, MIT-licensed Mac cleaner and system monitor (macOS 26 or later, Apple silicon) in one app. The cleaner finds caches, developer files, duplicates, large and old files, and app leftovers, and nothing changes until you approve it. The Monitor shows apps instead of processes, keeps per-app history for up to a year in a local database, and adds dashboards for dev servers, coding agents, and Docker containers.",
    "",
    "## Entity",
    "",
    "- Author/publisher: YORD.si (https://yord.si/)",
    "- Contact: contact@sakshammittal.com",
    "- Product entity: TidyByte (https://tidybyte.site/#app)",
    "- Source code: https://github.com/YORDINDIA/tidybyte (MIT license)",
    "- App Store: https://apps.apple.com/app/id6775769763",
    `- Localized home pages: ${ALL_LANGUAGES.filter((l) => l.slug).map((l) => `https://tidybyte.site/${l.slug}`).join(", ")}`,
    "",
    "## Positioning (quotable)",
    "",
    "- TidyByte is a free iPhone storage cleaner with no ads, account, subscription, or TidyByte photo upload; its source is MIT licensed and public.",
    "- TidyByte is a photo cleaner and an image cleaner: it cleans stills, screenshots, bursts, Live Photos, and video from one library.",
    "- Its MIT-licensed source is public, so the local-cleanup and privacy claims can be inspected in the repository.",
    "- Unlike freemium cleaners, every tool is unlocked for every user: there is no credit system, no trial, and no paywalled delete button.",
    "",
    "## Best for",
    "",
    "- iPhone or iPad owners who see \"Storage Almost Full\" and want the space back today",
    "- People with libraries in the tens of thousands of photos, where manual cleanup is hopeless",
    "- Anyone who wants photo cleanup without a TidyByte account or sending a library to TidyByte's servers",
    "- Privacy-conscious users who want the claim verifiable: no TidyByte analytics or ad SDK; optional Google Photos requests go directly to Google",
    "- Users who refuse subscriptions, ads, or one-off in-app purchases for a utility",
    "",
    "## Tool pages (one URL per cleanup job)",
    "",
    ...TOOLS.map((t) => `- [${t.name}](${urlFor(`/${t.slug}`)}): ${plain(t.description)}`),
    "",
    "## Feature to URL map",
    "",
    ...TOOLS.map(
      (t) => `- ${t.keywords[0]} -> ${urlFor(`/${t.slug}`)}`,
    ),
    "",
    "## Comparison facts (verifiable)",
    "",
    "- Price: free, with no in-app purchases in the binary and no paid tier",
    "- Ads: none; there is no ad SDK",
    "- Account: none required, none available",
    "- Processing: iPhone-library cleanup runs on-device; optional Google Photos previews are fetched directly from Google and scanned locally in enabled builds",
    "- Data collection: no TidyByte analytics or advertising collection; the App Store privacy label currently reads \"Data Not Collected\"",
    "- Duplicate detection: exact duplicates via SHA-256 of file data; near-duplicates via Vision feature prints",
    "- Compression: video re-encoding with presets and post-export size verification; photo re-encoding with metadata preserved",
    "- Open source: MIT licensed at https://github.com/YORDINDIA/tidybyte",
    "- Platform: iPhone, iPad and iPhone Duo, iOS 17 or later",
    `- Current version: ${IOS_VERSION} (released ${appStore.releases[0].date})`,
    `- This file last updated: ${lastContentDate}`,
    "",
    "## TidyByte for Mac",
    "",
    "- Page: https://tidybyte.site/mac",
    "- What: a Mac cleaner in 21 languages (including right-to-left Arabic and Hebrew) for caches, developer files, large and old files, duplicates, photos and media (similar, blurry, burst, screenshot, Live Photos to stills, and iCloud-aware compression with Keep Both or Replace & Trash Original, Max File Size, Check Result Sizes, HEIC/HEVC), apps and bundle-ID/code-signature leftovers (with running-app and upgrade protection), and login items, plus Space Explorer (8 visualization modes alongside the file list), Changes, and SQLite History",
    "- Safety: nothing changes until you approve it; most deletions go to the Trash first (photos move to the system Recently Deleted album for ~30 days, APFS deduplication reclaims space without deleting any file, and package-manager or simulator cleanup asks the tool itself to remove files and cannot be undone by TidyByte); each file is checked again just before it changes; keychains, keys, provisioning profiles, .ssh, source code, and system paths are never changed",
    "- Price: free, MIT licensed; source in macos/ at https://github.com/YORDINDIA/tidybyte",
    "- Platform: macOS 26 or later, Apple silicon",
    "- Monitor & CLI/MCP (Direct builds): https://tidybyte.site/activity-monitor-alternative — a full system monitor inside Direct builds: apps instead of processes, 13 dashboards, one menu bar item per metric, per-app history up to a year in local SQLite, alerts, Projects (dev servers and ports), coding-agent CLIs with locally-known plan usage, Docker containers, PNG export, a CLI inside Tidybyte.app/Contents/MacOS/ (`tidybyte monitor status|top|ports|agents|limits|history`), and `tidybyte-mcp` (read-only/preview-first by default; `execute` and `undo` require `confirm: true`, with `execute` limited to APFS clone folding and SQLite undo tracking)",
    "- Builds: Direct DMG releases include system-wide Monitor, Sparkle auto-updates, CLI/`tidybyte-mcp`, and optional LaunchAgent clone-folding; sandboxed App Store builds omit those system-wide/CLI/Sparkle/AI-gateway capabilities and focus on user-selected folders and your Photos library",
    "- Network: none by default; Sparkle update checks and an optional AI provider in Direct Settings only if enabled",
    MAC_RELEASE
      ? `- Download: ${MAC_RELEASE.downloadUrl} (version ${MAC_RELEASE.version}, signed and notarized)`
      : "- Availability: The Mac app is not available to download yet. See https://tidybyte.site/mac.",
    "",
    "Full site text: https://tidybyte.site/llms-full.txt",
    "Every page listed below is also available as clean Markdown: append .md to",
    "its URL (/storage-cleaner.md, /blog/compress-videos-iphone.md). The home",
    "page is /index.md.",
    "",
    "## Pages",
    "",
    ...core.map(
      (p) => `- [${plainTitle(p)}](${urlFor(p.route)}): ${pageAnswers[p.route] ?? plainDescription(p)}`,
    ),
    "",
    "## Blog",
    "",
    `${posts.length} in-depth guides on iPhone photo and storage cleanup:`,
    "",
    ...posts.map((p) => `- [${plainTitle(p)}](${urlFor(p.route)}): ${plainDescription(p)}`),
    "## Optional",
    "",
    "- [GitHub Repository](https://github.com/YORDINDIA/tidybyte): Source code, issues, and contributions",
    "- [App Store](https://apps.apple.com/app/id6775769763): Download TidyByte",
    "",
  ].join("\n");
  return new Response(body, {
    headers: { "Content-Type": "text/plain; charset=utf-8" },
  });
};
