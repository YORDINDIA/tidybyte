# TidyByte AEO, GEO, and SEO: 12-Month Plan

Author: YORD.si (https://yord.si/).
Date: 2026-12-13.
Status: Month 1 baseline pending user GSC export. No target is set until the baseline export lands in `docs/measurement/exports/YYYY-MM/`.

This document is the master plan. `GEO-Playbook.md` in this folder is the off-site playbook. This plan does not replace it. This plan adds the verified rules, the 12-month calendar, the KPI targets, and the 20 content briefs.

## Scope facts

Use only these facts in site copy, schema, listings, and answers to AI engines:

- Price: free. No paid tier exists.
- Ads: none.
- Account: none is required for core cleanup.
- Core cleanup: on-device on iPhone and iPad. The optional Google Photos connection connects directly to Google in enabled builds. It is not part of the core cleanup claim.
- Platforms: iPhone, iPad, and Mac only.
- Android: **No Android claim is made in this plan, on the site, or in any listing until a public Play release is verified with a live link.**

No other product claim is approved. Do not add speed claims, savings claims, or lossless claims. The build strips unsupported claims through `evidence-claims.mjs`.

## 1. How to use this plan

| Role | Work |
|---|---|
| User (YORD.si) | Approve each listing before submit. Export GSC data each month (about 10 minutes). Paste AI answers for prompt runs (about 45 minutes per monthly core run). Decide the GA4 gate in Month 1. |
| Agent | Draft and build pages, schema, and checks. Score prompt runs. Write the KPI dashboard through the script. Never hand-edit the dashboard. Never log in to GSC or GA4. Never invent a number. |

Cadence:

- Weekly: 5-prompt spot check. Time: 15 to 20 minutes.
- Monthly: core run of 30 prompts across 6 engines (180 runs). User pastes answers. Agent scores.
- Quarterly: full 100-prompt run on a rotating engine.
- After each batch: `npm run build`, then `npm run check`, then `node scripts/aeo-audit.mjs --dist dist` from `website/`.

Effort: 55 to 85 hours of human-equivalent work. Elapsed time with agents in parallel batches: 8 weeks for the build. User time: about 3 hours in Month 1, then 45 to 60 minutes per month.

## 2. Verified rules

Apply only the rules in this section. Each rule has a source in Section 9.

### Google Search and AI features

- Google documents attribution and factuality for generative AI features. Use visible sources on the page. Do not hide the source of a fact. Source: developers.google.com/search/docs/fundamentals/gen-ai-attribution-factuality.
- Google Search Console (1 December 2026) adds AI query groups and impression share in Insights. The Generative AI performance report shows clicks, impressions, and CTR. It has no Queries dimension. Use platform properties and property groups to separate surfaces. Source: developers.google.com/search/blog/2026/12/search-generative-ai-insights and support.google.com/webmasters/answer/16984139.
- Google states that its AI optimization guide needs no special schema and no `llms.txt` file for Google Search or AI features. Do not present `llms.txt` as a Google lever. Source: developers.google.com/search/docs/fundamentals/ai-optimization-guide.
- `Google-Extended` does not control inclusion in Google Search or AI Overviews. Source: developers.google.com/search/docs/fundamentals/gen-ai-controls.

### Per-bot robots controls

- OpenAI: `OAI-SearchBot` controls ChatGPT Search display. `GPTBot` controls training. Source: developers.openai.com/api/docs/bots.
- Anthropic: `Claude-SearchBot` controls Claude search. `ClaudeBot` controls training. Source: support.anthropic.com/en/articles/8896518.
- Perplexity: `PerplexityBot` follows `robots.txt`. `Perplexity-User` ignores `robots.txt` when a user asks for a page. Source: docs.perplexity.ai/docs/resources/perplexity-crawlers.
- Current `robots.txt` allows all named AI crawlers. Keep the `aeo-audit.mjs` guard. Make no robots change without a product decision, because allow rules permit training and grounding access as well as search display. See `GEO-Playbook.md`.

### Schema

- FAQPage and HowTo are deprecated for Google rich results. Visible FAQ text stays on the page. Schema must match the visible text. Sources: developers.google.com/search/blog/2023/08/howto-faq-changes and developers.google.com/search/updates.
- `SoftwareApplication` is still eligible. Keep `SoftwareApplication` with `Offer`. Do not add `Product` schema. Do not add `aggregateRating` or `Review` without genuine visible reviews. Source: developers.google.com/search/docs/appearance/structured-data/software-app.

### Dropped claims

Do not use these claims in any copy:

1. Lumentir public top-3 lists. The data is gated behind request-access. No citable numbers exist.
2. RankAI claim that Perplexity uses 5 to 8 sources. The claim was not found in the RankAI guide.
3. SEMAI checklist attribution. Cite the Addlly 25-check list only.
4. `llms.txt` as a Google ranking or citation lever. Google does not use it.
5. Speed superlatives and savings percentages. No measured values exist on the site.

## 3. Tactic table

Owner key: Agent = agent executes. User = user (YORD.si) executes or approves first. Gate key: Month 1 = ship in Month 1. M2-12 = Months 2 to 12. User gate = do not start until the user approves that row.

| # | Tactic | Action in this repo/site | Owner | Evidence | Gate |
|---|---|---|---|---|---|
| 1 | Answer-first writing with visible sources | Quick-answer box at the top of each page. Every fact has a visible source on the page. | Agent | Google attribution and factuality doc (Section 9) | Month 1 |
| 2 | Entity consistency (YORD.si author) | One author entity at `https://yord.si/` in `pages.ts`, `blog-article.mjs`, `SiteLayout.astro`, and the footer. Keep all `@id` values stable. | Agent builds, User approves | Spec Deliverable 2.1 | Month 1 |
| 3 | `llms.txt` hygiene | Keep `llms.txt` and `llms-full.txt` correct for agents. Add the YORD.si entity block. Use the latest real content date. Do not claim a Google benefit. | Agent | llmstxt.org origin doc (Section 9) | Month 1 |
| 4 | Robots allow + `aeo-audit` guard | Allow all named AI crawlers in `robots.txt`. Run `scripts/aeo-audit.mjs` after each build. | Agent | OpenAI, Perplexity, Anthropic bot docs (Section 9) | Month 1 |
| 5 | `SoftwareApplication` + visible FAQ | Keep `SoftwareApplication` and `Offer`. Keep FAQ as visible text that matches schema. | Agent | Google structured data docs (Section 9) | Month 1 |
| 6 | Freshness only on real edits (`dateModified`) | Add `dateModified` only when the page content really changes. Sitemap `lastmod` follows. No monthly freshness banner. | Agent | Spec Deliverable 2.2 | Month 1 |
| 7 | Direct-answer quick-answer boxes | Keep the shipped quick-answer box on tool and blog pages. One paragraph, 40 to 60 words, no preamble. | Agent | `website/README.md`; `GEO-Playbook.md` Section 4 | Month 1 |
| 8 | Comparison tables with verifiable columns only | Add columns only for facts a reader can check. No speed numbers. No scores without a source. | Agent | Spec Deliverable 3, item 5 | M2-12 |
| 9 | Genuine third-party listings | AlternativeTo, Product Hunt, Slant, awesome-lists, and directory submissions. Each item needs user approval before submit. No fake or paid-undisclosed posts. | User | `GEO-Playbook.md` Sections 2 and 6 | User gate |
| 10 | Prompt testing library (100 prompts) | Freeze `docs/measurement/prompt_set.csv`: 5 groups of 20 (branded, category, comparison, how-to, privacy). Agent drafts. User approves. Then freeze. | Agent drafts, User approves | Spec Deliverable 4.1 | Month 1 |
| 11 | GSC Generative AI reporting | Export clicks, impressions, and CTR from the Generative AI report. Record `n/a` when a report is absent. Never substitute a metric. | User exports, Agent records | GSC 1 Dec 2026 sources (Section 9) | Month 1 |
| 12 | Impression share via Insights | Read AI query groups and impression share in GSC Insights. Use platform properties to split surfaces. | User exports, Agent records | GSC 1 Dec 2026 sources (Section 9) | Month 1 |
| 13 | AI clicks page-attributed | Attribute AI clicks to the landing page. Do not claim a query-level measure. The Generative AI report has no Queries dimension. | Agent | GSC 1 Dec 2026 sources (Section 9) | Month 1 |
| 14 | Factuality alignment | Fix wrong facts that engines repeat. Correct the site first, then re-run the prompt set. Log engine, locale, and login state for each run. | Agent | Google attribution and factuality doc (Section 9) | M2-12 |
| 15 | Addlly 25-check compliance pass | Run the Addlly checklist against each new page before publish. Cite Addlly only. | Agent | addlly.ai 25-check list (Section 9) | M2-12 |
| 16 | RankAI tactics | Apply the tactics in the RankAI guide where they fit the scope facts. Do not use the dropped 5 to 8 sources claim. | Agent | rankai.ai guide (Section 9) | M2-12 |
| 17 | No-ads, no-collection signals | State the scope facts on `/privacy`, `/pricing`, and tool pages in the same words everywhere. | Agent | Scope facts box in this plan | Month 1 |
| 18 | Author schema | Article author and publisher use `@id` references to the YORD.si entity. Organization founder uses the same entity. | Agent builds, User approves | Spec Deliverable 2.1 | Month 1 |
| 19 | Mobile-first layout | Layout reads the window or view size, never the device. Enforced by `npm run check:duo`. | Agent | `website/README.md`; repo `AGENTS.md` | Month 1 |
| 20 | Cross-platform canonical entities + KPI dashboard | GitHub org `YORDINDIA` and App Store `id6775769763` stay canonical in `sameAs` and listings. Generate the dashboard with `scripts/measurement-report.mjs`. Run a quarterly re-audit. | Agent; User approves listings | Spec Deliverable 4.5; `GEO-Playbook.md` Sections 2 and 5 | Month 1, then M2-12 |

Five tactics from the original 25 were cut. Cut reasons: two relied on dropped claims in Section 2, one relied on `llms.txt` as a Google lever, and two duplicated rows 1 and 7. No cut tactic carries a verifiable action in this repo.

Forbidden in all rows: fabricated data citations, savings percentages, and speed superlatives.

## 4. Platform sections

### 4.1 Google AI Overviews and AI Mode

- Controlling token: none for inclusion. `Google-Extended` does not control AI Overviews inclusion.
- Official guidance: https://developers.google.com/search/docs/fundamentals/ai-optimization-guide and https://developers.google.com/search/docs/fundamentals/gen-ai-attribution-factuality
- TidyByte does: visible sources, answer-first text, `SoftwareApplication` schema, real `dateModified` on real edits.
- Do not claim: `llms.txt` helps Google. Special schema helps beyond eligibility. FAQPage or HowTo earns a Google rich result.

### 4.2 ChatGPT Search

- Controlling tokens: `OAI-SearchBot` for search display; `GPTBot` for training.
- Official guidance: https://developers.openai.com/api/docs/bots
- TidyByte does: allows `OAI-SearchBot` in `robots.txt`. States the scope facts in one form on every page.
- Do not claim: training access equals search display. The two tokens control different uses.

### 4.3 Perplexity

- Controlling tokens: `PerplexityBot` follows `robots.txt`; `Perplexity-User` ignores `robots.txt` on a user fetch.
- Official guidance: https://docs.perplexity.ai/docs/resources/perplexity-crawlers
- TidyByte does: allows `PerplexityBot`. Keeps facts consistent across the site, GitHub, and the App Store listing.
- Do not claim: a fixed number of sources per answer. Do not claim `robots.txt` blocks a user-requested fetch.

### 4.4 Gemini

- Controlling token: `Google-Extended` is a separate control. It does not govern Google Search or AI Overviews inclusion.
- Official guidance: https://developers.google.com/search/docs/fundamentals/gen-ai-controls
- TidyByte does: allows the named crawlers. Records Gemini answers in the prompt log with model or UI, locale, and login state.
- Do not claim: blocking `Google-Extended` removes a page from Search or AI Overviews.

### 4.5 Claude

- Controlling tokens: `Claude-SearchBot` for search; `ClaudeBot` for training.
- Official guidance: https://support.anthropic.com/en/articles/8896518
- TidyByte does: allows `Claude-SearchBot` in `robots.txt`. Keeps the same scope facts on every page.
- Do not claim: `ClaudeBot` controls search display.

### 4.6 Grok

- Controlling token: no official guidance was found during verification.
- Official guidance: none cited. Monitor only.
- TidyByte does: includes Grok in the monthly prompt run. Records the answer text in the prompt log.
- Do not claim: a robots rule, a citation rule, or a ranking rule for Grok.

## 5. 12-month calendar

| Phase | Work | Exit criteria |
|---|---|---|
| Month 1 | Technical fixes (Spec Deliverable 2): YORD.si author entity, truthful `dateModified`, `llms.txt` entity block, 301 redirects (`/features` to `/photo-cleaner`, `/how-it-works` to `/blog/how-to-use-tidybyte`, `/contact` to `/support`, `/download` to `/mac`), check wiring (fresh build first, then suites plus `aeo-audit.mjs`), missing FAQ sections on 4 blog posts. User exports the GSC baseline. Freeze the 100-prompt set. GA4 yes/no gate (default: no). | `npm run check` and `aeo-audit.mjs` pass on a fresh build. Baseline export is in `exports/YYYY-MM/`. `prompt_set.csv` is frozen. GA4 decision is recorded. |
| Months 2 to 3 | Publish the 14 new URLs in batches of 4 to 5 (Section 8). Each blog post needs a clay hero, card, and OG image in `public/assets/img/blog/<slug>.*`. No image, no publish. Submit genuine third-party listings. Each listing needs user approval before submit. | 14 URLs live. `npm run og` and `npm run check` pass. First monthly core prompt run is scored. |
| Months 4 to 6 | First quarterly prompt rerun. Fix wrong facts that engines repeat. Upgrade comparison pages with verifiable columns only. Add `dateModified` only on real edits. | Rerun is scored in `kpi_dashboard.md`. Repeated wrong facts have a site fix or a logged `n/a`. Month 6 targets in Section 6 are measured. |
| Months 7 to 9 | Second quarterly prompt rerun. Expand only briefs that show citation movement. Run a second listing wave only if Month 6 targets miss. | Rerun is scored. Expansion list names the briefs with movement. Second wave decision is recorded with the Month 6 numbers. |
| Months 10 to 12 | Full 100-prompt rerun. Annual re-audit with `npm run check` and `audit:aeo`. Refresh this plan with measured results. Set Year 2 targets from data. | Full run is scored. Audit passes. This plan carries measured results, not projections. Year 2 targets exist. |

Page mechanics follow `website/README.md` exactly. A new blog post is one `blogPage(...)` entry in `src/data/pages.ts` and one body file in `src/content/pages/blog-<slug>.html` with the standard markers. A new tool page is one `TOOLS` entry in `src/data/tools.ts` and one `tool-<slug>.html` file. New pages are English-only, as the current non-home pages are. Do not touch `HomeMain.astro` strings for this plan.

## 6. KPI targets and replacement trigger

Month 1 sets the baseline. No target applies in Month 1.

| Metric | Month 3 | Month 6 | Month 12 |
|---|---|---|---|
| Citation rate (core set) | At least 15%, and up 5 points from baseline | At least 25% | At least 35% |
| Branded win rate | 50% | — | 75% |
| Fact accuracy (5 facts per answer) | — | At least 4.5 of 5 | — |

Scoring for each prompt run: citation 40 points, recommendation 25 points, facts 35 points. Total: 100 points.

Replacement trigger. Replace the old flat under-15% rule with this rule: iterate on off-site listings first only if all three conditions hold at Month 3 — citation rate stays under 10%, flat against baseline, and GSC AI impressions are flat or down for 2 months. If one condition fails, fix on-site facts first.

Measurement files:

- `docs/measurement/README.md` — the GSC export steps and the file layout. Follow that file. Do not copy the steps into new documents.
- `docs/measurement/prompt_set.csv` — 100 frozen prompts.
- `docs/measurement/prompt_log.csv` — one row per run: engine, locale, login state, citation, recommendation rank, 5-fact accuracy, 0 to 100 score.
- `docs/measurement/gsc_export.csv` — normalized monthly export shape.
- `docs/measurement/ga4_ai_referrers.csv` — header plus a `not_instrumented` row. The dashboard prints `not instrumented`, never zero, while the site has no analytics tag.
- `scripts/measurement-report.mjs` — the only writer of `kpi_dashboard.md`. Never hand-edit the dashboard.

GSC export summary: property `tidybyte.site`, fixed Last 28 days window, Generative AI report (Pages and Countries), Performance Queries and Pages, branded query filter. Drop files unchanged into `exports/YYYY-MM/`. Full steps live in `docs/measurement/README.md`.

## 7. Risks

1. Android: launch status is unverifiable. All copy stays iPhone, iPad, and Mac until a public Play release is confirmed with a link.
2. Blog images: 13 posts need new clay assets (hero, card, OG). Images set the schedule. No image, no publish.
3. Engine answers vary by account, country, and model version. Every log row records engine, model or UI, locale, and login state. Judge a trend on 2 runs in the same direction.
4. GSC feature names can drift. Exports land in stable buckets. A missing report prints `n/a`. Never substitute a metric.
5. Robots policy: allowing all named AI crawlers permits training and grounding access. Change the policy only with an explicit product decision.

## 8. Content appendix: 20 briefs

Rules for every brief: answer-first headline with verifiable facts only. Three proof points. One table or list. Three to five internal links from the approved slug list. Status shows the batch and the publish window (Months 2 to 3).

### Brief 1 — Does deleting junk permanently free space?

- Type: FAQ upgrade on existing page. Target: `/blog/can-i-undo-deleting-photos-cleaner-app`
- Headline: Deleting a photo in TidyByte moves it to Recently Deleted. Space returns only after you empty Recently Deleted in Photos.
- Proof points: (1) Undo exists before permanent deletion. (2) Recently Deleted holds items for a fixed iOS period. (3) Emptying Recently Deleted is a manual Photos action.
- Table/list: Step list — delete, check Recently Deleted, empty it, confirm free space in Settings.
- Internal links: `/blog/can-i-undo-deleting-photos-cleaner-app`, `/photo-cleaner`, `/storage-cleaner`, `/blog/iphone-storage-full-but-no-photos`
- Status: Months 2 to 3, batch A (briefs 1 to 7). No new URL.

### Brief 2 — TidyByte vs Google Photos

- Type: new blog post. Target slug: `tidybyte-vs-google-photos` (`/blog/tidybyte-vs-google-photos`)
- Headline: TidyByte cleans the library on iPhone and iPad with no account and no ads. Google Photos is a cloud photo service with an optional connection in TidyByte enabled builds.
- Proof points: (1) Core TidyByte cleanup runs on-device. (2) TidyByte has no paid tier and no ads. (3) The optional Google Photos connection in enabled builds connects directly to Google.
- Table/list: Comparison table — account required, ads, price, where cleanup runs, platform.
- Internal links: `/blog/tidybyte-vs-google-photos`, `/photo-cleaner`, `/pricing`, `/privacy`, `/blog/how-to-clean-up-iphone-photo-library-fast`
- Status: Months 2 to 3, batch A. New URL 1 of 14. Needs clay hero, card, and OG images.

### Brief 3 — Compress videos without losing quality

- Type: FAQ upgrade on existing pages. Targets: `/blog/compress-videos-iphone` and `/video-compression`
- Headline: TidyByte compresses video with presets. This plan makes no lossless claim. Choose a preset by output size and resolution, then check the result before you delete the original.
- Proof points: (1) Presets set the output size and resolution. (2) The original stays until you choose to delete it. (3) The output file size is visible before you act.
- Table/list: Preset list — preset name, output resolution, typical use (share, archive).
- Internal links: `/blog/compress-videos-iphone`, `/video-compression`, `/large-file-cleaner`, `/image-compression`
- Status: Months 2 to 3, batch A. No new URL. No lossless claim.

### Brief 4 — Free vs paid

- Type: FAQ upgrade on existing page. Target: `/pricing`
- Headline: TidyByte is free. No paid tier exists, so there is nothing to upgrade to.
- Proof points: (1) Price is free on iPhone, iPad, and Mac. (2) No paid tier exists. (3) No account is required for core cleanup.
- Table/list: Fact list — price, paid tier, ads, account.
- Internal links: `/pricing`, `/free-photo-cleaner-no-subscription`, `/privacy`, `/support`
- Status: Months 2 to 3, batch A. No new URL.

### Brief 5 — TidyByte vs other cleaners: speed and privacy

- Type: FAQ/column upgrade on existing page. Target: `/blog/best-photo-cleaner-app-iphone-2026`
- Headline: Compare cleaners on facts you can check: price, ads, account, and whether photos leave the device. This page adds a privacy column for TidyByte only. It publishes no speed numbers.
- Proof points: (1) TidyByte: free, no ads, no account for core cleanup. (2) TidyByte core cleanup runs on-device. (3) No speed value is stated, because no measured value exists.
- Table/list: Table with a privacy column (TidyByte row completed; other rows only where a public source states the fact).
- Internal links: `/blog/best-photo-cleaner-app-iphone-2026`, `/privacy`, `/pricing`, `/free-photo-cleaner-no-subscription`, `/blog/are-photo-cleaner-apps-safe`
- Status: Months 2 to 3, batch A. No new URL. Privacy column only.

### Brief 6 — Emptying Recently Deleted frees space

- Type: new blog post. Target slug: `empty-recently-deleted-free-space` (`/blog/empty-recently-deleted-free-space`)
- Headline: Photos does not return the space when you delete. Empty Recently Deleted in Photos to return the space.
- Proof points: (1) Delete moves items to Recently Deleted. (2) Storage stays in use while items sit in Recently Deleted. (3) Emptying Recently Deleted removes the items for good.
- Table/list: Step list — open Photos, open Recently Deleted, select items, delete permanently, check Settings storage.
- Internal links: `/blog/empty-recently-deleted-free-space`, `/blog/can-i-undo-deleting-photos-cleaner-app`, `/storage-cleaner`, `/blog/iphone-storage-full-but-no-photos`
- Status: Months 2 to 3, batch A. New URL 2 of 14. Needs clay images.

### Brief 7 — Cleanup with Limited Photo Access

- Type: new blog post. Target slug: `cleanup-limited-photo-access` (`/blog/cleanup-limited-photo-access`)
- Headline: With Limited Photo Access, an app sees only the photos you granted. Grant access to an album or switch to Full access in iOS Settings before a full-library cleanup.
- Proof points: (1) Limited access restricts the visible library. (2) The grant lives in iOS Settings, not in the app. (3) Full access shows the full library to the app.
- Table/list: Step list — open Settings, open Privacy and Security, open Photos, pick the app, set Full access or select albums.
- Internal links: `/blog/cleanup-limited-photo-access`, `/photo-cleaner`, `/blog/how-to-clean-up-iphone-photo-library-fast`, `/support`
- Status: Months 2 to 3, batch A. New URL 3 of 14. Needs clay images.

### Brief 8 — iPad library cleanup

- Type: new blog post. Target slug: `clean-up-ipad-photos` (`/blog/clean-up-ipad-photos`)
- Headline: TidyByte cleans iPad photo libraries on-device, with the same free price and no account as the iPhone app.
- Proof points: (1) iPad is a supported platform. (2) Core cleanup runs on-device. (3) Price is free with no paid tier.
- Table/list: List — iPhone and iPad differences (screen size, multitasking) with the same cleanup steps.
- Internal links: `/blog/clean-up-ipad-photos`, `/photo-cleaner`, `/duplicate-photo-cleaner`, `/blog/how-to-clean-up-iphone-photo-library-fast`
- Status: Months 2 to 3, batch B (briefs 8 to 14). New URL 4 of 14. Needs clay images.

### Brief 9 — Compress ProRes and 4K video for sharing

- Type: new blog post. Target slug: `compress-prores-4k-video-iphone` (`/blog/compress-prores-4k-video-iphone`)
- Headline: ProRes and 4K files are large. Compress a copy for sharing and keep the original until the shared copy checks out.
- Proof points: (1) 4K and ProRes files use more storage per minute than compressed formats. (2) A preset sets the output size. (3) The original is not deleted by compression.
- Table/list: Table — source format, sharing preset, output size check step.
- Internal links: `/blog/compress-prores-4k-video-iphone`, `/video-compression`, `/blog/compress-videos-iphone`, `/large-file-cleaner`
- Status: Months 2 to 3, batch B. New URL 5 of 14. Needs clay images. No lossless claim.

### Brief 10 — Convert HEIC to JPEG

- Type: new blog post. Target slug: `convert-heic-to-jpeg-iphone` (`/blog/convert-heic-to-jpeg-iphone`)
- Headline: HEIC is the default iPhone photo format. Convert a copy to JPEG when a service or person needs JPEG. Keep the HEIC original until the copy checks out.
- Proof points: (1) iPhone cameras save HEIC by default in the common camera setting. (2) JPEG trades file size and editing data for wider support. (3) Conversion writes a new file. It does not delete the original.
- Table/list: Table — HEIC vs JPEG: support, editing data, size.
- Internal links: `/blog/convert-heic-to-jpeg-iphone`, `/image-compression`, `/live-photo-converter`, `/video-compression`
- Status: Months 2 to 3, batch B. New URL 6 of 14. Needs clay images.

### Brief 11 — Find your oldest photos

- Type: new blog post. Target slug: `find-oldest-photos-iphone` (`/blog/find-oldest-photos-iphone`)
- Headline: Sort the library by capture date to find the oldest photos. Archive or back up those items before you delete any of them.
- Proof points: (1) Capture date is stored with each photo. (2) Oldest-first order surfaces the earliest items. (3) Archive before delete protects irreplaceable items.
- Table/list: Step list — sort oldest first, review in batches, archive, then delete.
- Internal links: `/blog/find-oldest-photos-iphone`, `/photo-organizer`, `/on-device-ai-photo-search`, `/blog/how-to-clean-up-iphone-photo-library-fast`
- Status: Months 2 to 3, batch B. New URL 7 of 14. Needs clay images.

### Brief 12 — Storage did not drop after deleting

- Type: new blog post. Target slug: `iphone-storage-not-going-down-after-deleting` (`/blog/iphone-storage-not-going-down-after-deleting`)
- Headline: Storage does not drop until Recently Deleted is empty and iOS finishes its background work. Check Recently Deleted first.
- Proof points: (1) Deleted items sit in Recently Deleted. (2) iOS also holds system and cache data that an app cannot clear. (3) The Settings storage view updates after iOS completes background tasks.
- Table/list: Checklist — empty Recently Deleted, restart the device, check Settings, check large attachments.
- Internal links: `/blog/iphone-storage-not-going-down-after-deleting`, `/blog/iphone-storage-full-but-no-photos`, `/storage-cleaner`, `/large-file-cleaner`
- Status: Months 2 to 3, batch B. New URL 8 of 14. Needs clay images.

### Brief 13 — Archive to a computer before deleting

- Type: new blog post. Target slug: `archive-iphone-photos-before-deleting` (`/blog/archive-iphone-photos-before-deleting`)
- Headline: Copy photos to a computer and verify the copy before you delete from iPhone. A copy you have not opened is not a backup.
- Proof points: (1) A transfer moves files to the computer. (2) Verification opens a sample of files on the computer. (3) Delete from iPhone only after verification passes.
- Table/list: Step list — connect, copy, open samples, confirm counts, then delete.
- Internal links: `/blog/archive-iphone-photos-before-deleting`, `/blog/find-oldest-photos-iphone`, `/large-file-cleaner`, `/support`
- Status: Months 2 to 3, batch B. New URL 9 of 14. Needs clay images.

### Brief 14 — Keep Both vs Replace and Trash Original

- Type: new blog post. Target slug: `keep-both-vs-replace-trash-original` (`/blog/keep-both-vs-replace-trash-original`)
- Headline: Keep Both keeps the original and the edited copy. Replace and Trash Original keeps one file. Pick by whether you still need the original.
- Proof points: (1) Keep Both writes a second file. (2) Replace and Trash Original removes the original from the library. (3) Undo covers mistakes before permanent deletion.
- Table/list: Table — mode, files kept, storage effect, when to use it.
- Internal links: `/blog/keep-both-vs-replace-trash-original`, `/photo-cleaner`, `/similar-photo-cleaner`, `/blog/can-i-undo-deleting-photos-cleaner-app`
- Status: Months 2 to 3, batch B. New URL 10 of 14. Needs clay images.

### Brief 15 — Verify a cleaner makes no network calls

- Type: new blog post. Target slug: `verify-photo-cleaner-no-network-calls` (`/blog/verify-photo-cleaner-no-network-calls`)
- Headline: You can test a cleaner yourself: run it on a metered or blocked network and confirm cleanup still works. TidyByte core cleanup runs on-device.
- Proof points: (1) On-device cleanup needs no network. (2) Airplane mode is a valid test. (3) The optional Google Photos connection in enabled builds is a separate, user-started action that connects directly to Google.
- Table/list: Test list — airplane mode on, run a cleanup batch, confirm results, airplane mode off.
- Internal links: `/blog/verify-photo-cleaner-no-network-calls`, `/privacy`, `/on-device-ai-photo-search`, `/blog/are-photo-cleaner-apps-safe`, `/blog/open-source-iphone-photo-cleaner`
- Status: Months 2 to 3, batch C (briefs 15 to 20). New URL 11 of 14. Needs clay images.

### Brief 16 — WhatsApp media cleanup, step by step

- Type: new blog post. Target slug: `clean-whatsapp-media-iphone` (`/blog/clean-whatsapp-media-iphone`)
- Headline: WhatsApp media sits in the Photos library and in chat storage. Review by chat, delete in batches, then confirm the freed space in Settings.
- Proof points: (1) Chat media saves to Photos when the chat setting allows it. (2) Large videos drive most chat storage. (3) `/chat-media-cleaner` is the tool page for this task.
- Table/list: Step list — open the tool page steps, sort by size, review per chat, delete, verify in Settings.
- Internal links: `/blog/clean-whatsapp-media-iphone`, `/chat-media-cleaner`, `/large-file-cleaner`, `/video-compression`
- Status: Months 2 to 3, batch C. New URL 12 of 14. Needs clay images.

### Brief 17 — Find receipts and text screenshots by word search

- Type: new blog post. Target slug: `find-receipts-text-screenshots-iphone` (`/blog/find-receipts-text-screenshots-iphone`)
- Headline: On-device word search finds text inside screenshots, including receipts. Search a word, review the matches, then archive or delete.
- Proof points: (1) Search reads text in images on the device. (2) Receipts and messages are common screenshot subjects. (3) The search runs on-device in TidyByte.
- Table/list: List — example searches (store name, total, date) and what to do with each match.
- Internal links: `/blog/find-receipts-text-screenshots-iphone`, `/on-device-ai-photo-search`, `/screenshot-cleaner`, `/photo-cleaner`
- Status: Months 2 to 3, batch C. New URL 13 of 14. Needs clay images.

### Brief 18 — Offline and airplane mode cleanup

- Type: new tool page. Target slug: `offline-photo-cleaner` (`/offline-photo-cleaner`)
- Headline: TidyByte core cleanup works offline, including in airplane mode, because it runs on-device. No account sign-in is needed for core cleanup.
- Proof points: (1) Core cleanup runs on-device. (2) No account is required. (3) The optional Google Photos connection is user-started and separate from core cleanup.
- Table/list: Table — task, needs network (no/yes), notes. Core tasks: no. Optional Google Photos connection: yes, user-started.
- Internal links: `/offline-photo-cleaner`, `/on-device-ai-photo-search`, `/privacy`, `/blog/verify-photo-cleaner-no-network-calls`, `/free-photo-cleaner-no-subscription`
- Status: Months 2 to 3, batch C. New URL 14 of 14. One `TOOLS` entry in `src/data/tools.ts`, one `tool-offline-photo-cleaner.html` file, reuse a screenshot, then build, `sync:netlify`, `og`, and `check`.

### Brief 19 — Does TidyByte work offline?

- Type: FAQ upgrade on existing page. Target: `/privacy`
- Headline: Yes. Core cleanup works offline. The optional Google Photos connection in enabled builds needs a network and connects directly to Google.
- Proof points: (1) Core cleanup runs on-device. (2) No account is required for core cleanup. (3) No ads are shown.
- Table/list: FAQ list — works offline, account, ads, what data leaves core cleanup (none).
- Internal links: `/privacy`, `/offline-photo-cleaner`, `/blog/verify-photo-cleaner-no-network-calls`, `/pricing`
- Status: Months 2 to 3, batch C. No new URL.

### Brief 20 — What the Mac app cleans in Photos

- Type: FAQ upgrade on existing page. Target: `/mac`
- Headline: TidyByte for Mac cleans the Mac Photos library with the same scope facts: free, no ads, no account for core cleanup.
- Proof points: (1) Mac is a supported platform. (2) Price is free with no paid tier. (3) Core cleanup does not need an account.
- Table/list: FAQ list — what it cleans, platform, price, account.
- Internal links: `/mac`, `/privacy`, `/pricing`, `/photo-cleaner`, `/support`
- Status: Months 2 to 3, batch C. No new URL.

URL count check: 13 new blog posts (briefs 2, 6 to 17) plus 1 new tool page (brief 18) = 14 new URLs. Briefs 1, 3, 4, 5, 19, and 20 are upgrades on existing pages.

## 9. Corrected citation appendix

Use only these sources for external claims. Copy the URL exactly.

| # | Source | URL | Date |
|---|---|---|---|
| 1 | Google — Attribution and factuality in generative AI features | https://developers.google.com/search/docs/fundamentals/gen-ai-attribution-factuality | 2026-11-24, updated 2026-12-10 |
| 2 | Google Search Central Blog — Generative AI reporting in Search Console | https://developers.google.com/search/blog/2026/12/search-generative-ai-insights | 2026-12-01 |
| 3 | Google — AI optimization guide | https://developers.google.com/search/docs/fundamentals/ai-optimization-guide | Updated 2026-12-02 |
| 4 | Google — Generative AI controls for site owners | https://developers.google.com/search/docs/fundamentals/gen-ai-controls | Updated 2026-11-24 |
| 5 | Google Search Console Help — Generative AI performance report | https://support.google.com/webmasters/answer/16984139 | Current help page |
| 6 | OpenAI — Bots (GPTBot, OAI-SearchBot) | https://developers.openai.com/api/docs/bots | Current docs |
| 7 | Perplexity — Crawler documentation | https://docs.perplexity.ai/docs/resources/perplexity-crawlers | Current docs |
| 8 | Anthropic — Crawlers (ClaudeBot, Claude-SearchBot) | https://support.anthropic.com/en/articles/8896518 | 2026-11-04 |
| 9 | llmstxt.org — The llms.txt proposal (Jeremy Howard) | https://llmstxt.org/ | 2024-09-03, v2.1 |
| 10 | Google Search Central Blog — FAQ and HowTo rich result changes | https://developers.google.com/search/blog/2023/08/howto-faq-changes | 2023-08 |
| 11 | Google Search status updates | https://developers.google.com/search/updates | Current updates |
| 12 | Google — SoftwareApplication structured data | https://developers.google.com/search/docs/appearance/structured-data/software-app | Updated 2026-09-08 |
| 13 | Addlly — Answer Engine Optimization checklist (25 checks) | https://addlly.ai/blog/answer-engine-optimization-aeo-checklist/ | Updated 2026-11-03 |
| 14 | RankAI — Generative Engine Optimization guide | https://rankai.ai/generative-engine-optimization | Updated 2026-05-28 |

Note on the count: the spec calls this appendix "13 sources" and lists 14 URLs, because source 10 is one announcement with a companion updates page (rows 10 and 11). Keep both URLs together. Do not drop either one.

Dropped sources. Do not cite: Lumentir public lists (gated data), the RankAI 5 to 8 sources claim (not found in the guide), and any SEMAI checklist attribution (the verified checklist is Addlly, row 13).

## 10. Validation

From `website/`, after every batch, in this order:

1. `npm run build`
2. `npm run check`
3. `node scripts/aeo-audit.mjs --dist dist`

After deploy, check live: `/robots.txt`, `/llms.txt`, `/sitemap-index.xml`, one new page, and one `.md` alternate.

Prompt testing starts only after the user pastes answers from logged-in engines. Agents do not report AI citations they cannot observe.

Next: user exports the Month 1 GSC baseline into `docs/measurement/exports/YYYY-MM/` (about 10 minutes). Full steps: `docs/measurement/README.md`.
