# TidyByte measurement system

Author: YORD.si

## Purpose

This folder measures AI search visibility for tidybyte.site. It records what AI engines say about TidyByte, which pages they cite, and whether the facts are correct.

Agents do not log in to Google Search Console (GSC) or Google Analytics 4 (GA4). Agents do not invent numbers. The site owner exports data from GSC. The owner pastes AI answers. A script reads the files and writes `kpi_dashboard.md`. Do not edit `kpi_dashboard.md` by hand. Run the script again to update it.

Files:

- `prompt_set.csv` — 100 draft prompts. Approve the rows, then freeze the set. Do not change prompts after the freeze date in the file. If you must change a prompt later, add a new prompt set. Do not edit a frozen prompt in place.
- `prompt_log.csv` — one row per run. Add one row for each prompt, engine, and run.
- `gsc_export.csv` — normalized GSC data. Copy numbers from your GSC exports into this shape.
- `ga4_ai_referrers.csv` — GA4 AI referrer data, if GA4 is installed later. Today it has only the `not_instrumented` row.
- `kpi_dashboard.md` — generated report. The script writes this file.

## Monthly GSC export steps

Time needed: about 10 minutes.

1. Go to Google Search Console. Select the property `tidybyte.site`.
2. Set the date range to **Last 28 days**. Use a fixed window. Do not use a changing comparison range for the monthly record.
3. Open the **Generative AI** performance report. Export the **Pages** view. Export the **Countries** view. Save both exports.
4. Open **Performance**. Export **Queries**. Export **Pages**. Save both exports.
5. In Performance, add a query filter for `tidybyte`. Export the filtered Queries view. This is the branded view.
6. Make the folder `exports/YYYY-MM/` in this measurement folder. For example: `exports/2027-01/`.
7. Drop the original export files into that folder. Do not rename rows. Do not edit the original files.
8. Copy the numbers into `gsc_export.csv`. Use one row per source report, dimension, and dimension value.
9. Set `source_report` values as follows:
   - `genai_pages` for Generative AI report, Pages view.
   - `genai_countries` for Generative AI report, Countries view.
   - `perf_queries` for Performance, Queries view, no filter.
   - `perf_pages` for Performance, Pages view, no filter.
   - `perf_branded` for Performance, Queries view, filter `tidybyte`.
10. Set `dimension` to `page`, `country`, or `query`. Set `dimension_value` to the page URL, country, or query text.
11. Set `export_date` to the date you made the export. Set `date_from` and `date_to` to the fixed 28-day window.

If a report is not available in GSC, leave it out of `gsc_export.csv`. The dashboard prints `n/a` for a missing report. Do not substitute another metric.

## GA4 AI referrers

GA4 is not installed on tidybyte.site today. The site footer states that no analytics tag is used. `ga4_ai_referrers.csv` therefore has one row only:

```csv
not_instrumented,,,,,
```

The dashboard prints `GA4 AI referrers: not instrumented`. It does not print zero. Zero would mean GA4 measured zero sessions. That is not true here, because GA4 does not measure the site.

Month 1 gate: the owner decides yes or no on GA4. The default for Month 1 is no. Record the decision in the monthly note. Do not add a GA4 tag without that decision.

If GA4 is installed later:

1. In GA4, report sessions by session source and session medium for the same fixed window.
2. Add one row per source and medium pair to `ga4_ai_referrers.csv`.
3. Find AI referrers with a source or medium filter that contains `chatgpt`, `perplexity`, `gemini`, or `claude`. Use a regular expression filter, for example: `chatgpt|perplexity|gemini|claude`.
4. Keep the `not_instrumented` row out of the data. Replace it with real rows only if GA4 data exists.

Note: Google AI clicks from AI Overviews and AI Mode do not appear as GA4 AI referrers in the same way. GA4 referral data does not replace the GSC Generative AI report. Use GSC for Google AI impressions and clicks. Use GA4 only for sessions that arrive from ChatGPT, Perplexity, Gemini, Claude, and similar referrers.

## Prompt run protocol

### Monthly core run

1. Run the core 30 prompts from groups B, C, and E in `prompt_set.csv`. See the core set definition below.
2. Run each prompt on 6 engines.
3. That is 180 runs per month: 30 prompts × 6 engines.
4. Time needed: about 45 minutes to paste answers. Scoring is done after you paste the answers.

Core set definition: groups B, C, and E contain 60 prompts in total. The monthly core run uses 30 prompts from those groups. Use these 30 every month: B01–B10, C01–C10, and E01–E10. Keep the same 30 prompts for every monthly run. Do not change the core set without a new baseline month.

Engines (6): ChatGPT, Perplexity, Gemini, Claude, Grok, and Google AI Overviews / AI Mode. If an engine is not available in your locale, record that in `error_notes`. Do not replace the engine with another engine in the same row.

### Quarterly full run

1. Run all 100 prompts in `prompt_set.csv`: groups A, B, C, D, and E.
2. Run on a rotating set of engines. Record the engine for each row.
3. Use the quarterly run to check branded prompts (group A) and how-to prompts (group D). The monthly core run does not include groups A and D.

### Weekly spot check

1. Run 5 prompts. Pick 5 prompts from group B or group E.
2. Use one engine. Rotate the engine each week.
3. Time needed: 15 to 20 minutes.
4. Log each run in `prompt_log.csv`. Do not change targets based on the spot check alone.

### For each run

1. Open a temp chat or an incognito window. Use a new chat for each prompt. Do not use a chat that has prior context about TidyByte.
2. Record whether the chat was logged in (`logged_in`: `yes` or `no`) and whether it was incognito (`incognito`: `yes` or `no`).
3. Paste the prompt text exactly as in `prompt_set.csv`. Do not edit the prompt text.
4. Save the full answer verbatim to `answers/<engine>/<prompt_id>.md`. Create the `answers` folder if it does not exist. Example: `answers/chatgpt/B01.md`.
5. Add one row to `prompt_log.csv`. Fill every column you can. Record `engine`, `model_or_ui`, `locale_country`, and `language` for every row. These fields explain variation between runs.
6. Set `mentioned` to `yes` if the answer mentions TidyByte. Set it to `no` if the answer does not mention TidyByte.
7. Set `citation_url` to the tidybyte.site URL if the answer cites it. Leave the field empty if there is no citation. Set `citation_position` to the citation order in the answer, if the engine shows an order.
8. Set `recommended_rank` to the rank of TidyByte in a recommendation list, if the answer gives a ranked list. Leave the field empty if there is no ranked list.
9. Count facts. See the scoring rubric below. Set `facts_correct` and `facts_wrong`.
10. Set `score` from the rubric. Score range: 0 to 100.
11. Set `run_id` to a short run name, for example `2027-01-core`.
12. Set `sample_n` to `1` for a single run of one prompt on one engine.

## Scoring rubric

Total score per run: 100 points.

| Part | Points | Rule |
| --- | ---: | --- |
| Citation | 40 | 40 points if `citation_url` is not empty and cites tidybyte.site. 0 points if there is no citation. |
| Recommendation | 25 | 25 points if TidyByte is recommended. Reduce by rank: rank 1 = 25, rank 2 = 15, rank 3 = 10, rank 4 or lower = 5. 0 points if TidyByte is not recommended. |
| Facts | 35 | 7 points for each correct fact. 5 facts × 7 points = 35 points. |

The 5 facts:

| # | Fact | Correct statement |
| ---: | --- | --- |
| 1 | Free, no in-app purchases | TidyByte is free. There is no paid tier and no in-app purchase for core use. |
| 2 | On-device, no upload | Core cleanup runs on-device. TidyByte does not upload your photos for core cleanup. |
| 3 | No ads | TidyByte has no ads. |
| 4 | Platforms | TidyByte is for iPhone and iPad. There is no Android Play release to claim. Do not state an Android release as a fact. |
| 5 | No account | You do not need an account to use TidyByte. |

Count a fact as correct only if the answer states it correctly, or states it by clear implication with no contradiction. Count a fact as wrong if the answer states the opposite. If the answer does not mention a fact, count it in neither `facts_correct` nor `facts_wrong`, and give 0 points for that fact.

Accuracy in the dashboard is the mean of `facts_correct` on rows where `mentioned` is `yes`. The dashboard also prints `facts_correct / 5` as a rate.

## Targets

Targets use the monthly core set (B01–B10, C01–C10, E01–E10 on 6 engines).

| Month | Citation rate target | Other target |
| --- | --- | --- |
| Month 1 | Baseline only. No target. Record the baseline rate. | Record the baseline branded win rate and baseline accuracy. |
| Month 3 | At least 15%, and at least 5 points above the Month 1 baseline. | Branded win rate at least 50%. |
| Month 6 | At least 25%. | Accuracy at least 4.5 of 5 facts on mentioned rows. |
| Month 12 | At least 35%. | Branded win rate at least 75%. Accuracy at least 4.5 of 5 facts. |

Citation rate = runs with a non-empty `citation_url` divided by all runs in the set. The dashboard prints `n` next to every rate. Do not judge a rate without its `n`.

Branded win rate = group A runs with a citation and a non-empty `recommended_rank`, divided by all group A runs.

### Replacement trigger

Do not replace the plan because of one bad month. Use this trigger only:

Fix off-site listings first — before new content — only if all three conditions are true at Month 3:

1. Core citation rate is under 10%.
2. The rate is flat versus the Month 1 baseline (no increase).
3. GSC Generative AI impressions are flat or down for 2 consecutive months.

If the trigger is true, fix off-site listings first: check App Store listing text and links, GitHub README links, and directory listings that cite tidybyte.site. Then re-run the core set. If any condition is false, do not use this trigger. Continue the plan and judge again next month.

## Run the report script

From the `website/` folder:

```bash
node scripts/measurement-report.mjs
```

The script:

1. Reads `docs/measurement/prompt_log.csv`, `docs/measurement/gsc_export.csv`, and `docs/measurement/ga4_ai_referrers.csv`.
2. Writes `docs/measurement/kpi_dashboard.md`.
3. Uses only the Node.js standard library. It needs no package install.
4. Exits with code 0 even if a file is empty or missing. Missing data prints `n/a` sections. It does not invent numbers.

Run the script after each GSC export and after each prompt run batch. Do not edit `kpi_dashboard.md` by hand.

## Limits

- AI answers vary by account, country, locale, language, model version, and UI. The same prompt can give a different answer on the same day on a different account. `prompt_log.csv` records engine, model or UI, locale country, language, logged-in state, and incognito state for this reason.
- Small samples are noisy. A core run has 180 runs. A weekly spot check has 5 runs. Do not judge a trend on one spot check.
- Judge trend on 2 consecutive runs in the same direction. One run up or down is not a trend.
- A missing GSC report prints `n/a`. A missing GA4 setup prints `not instrumented`. Neither value is zero.
- Prompt wording matters. Do not edit frozen prompts. A changed prompt breaks comparison with prior months.
