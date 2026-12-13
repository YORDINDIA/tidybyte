#!/usr/bin/env node
/**
 * Measurement report for tidybyte.site AI visibility.
 *
 * Usage: node scripts/measurement-report.mjs
 *
 * Reads docs/measurement/prompt_log.csv, gsc_export.csv, and
 * ga4_ai_referrers.csv relative to website/. Writes
 * docs/measurement/kpi_dashboard.md. Standard library only.
 */

import { resolve, dirname } from "node:path";
import { pathToFileURL, fileURLToPath } from "node:url";
import { existsSync, readFileSync, writeFileSync } from "node:fs";

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const DIR = resolve(ROOT, "docs/measurement");
const CORE_GROUPS = ["B_category", "C_comparison", "E_privacy"];

export function parseCsv(text) {
  const rows = [];
  let row = [];
  let field = "";
  let inQuotes = false;
  for (let i = 0; i < text.length; i++) {
    const ch = text[i];
    if (inQuotes) {
      if (ch === '"') {
        if (text[i + 1] === '"') { field += '"'; i++; }
        else inQuotes = false;
      } else field += ch;
    } else if (ch === '"') inQuotes = true;
    else if (ch === ",") { row.push(field); field = ""; }
    else if (ch === "\n" || ch === "\r") {
      if (ch === "\r" && text[i + 1] === "\n") i++;
      row.push(field); field = "";
      if (row.length > 1 || row[0] !== "") rows.push(row);
      row = [];
    } else field += ch;
  }
  if (field !== "" || row.length) { row.push(field); rows.push(row); }
  if (!rows.length) return [];
  const header = rows[0].map((h) => h.trim());
  return rows.slice(1).filter((r) => r.some((c) => c.trim() !== "")).map((r) => {
    const obj = {};
    header.forEach((h, i) => { obj[h] = (r[i] ?? "").trim(); });
    return obj;
  });
}

function readCsv(name) {
  const path = resolve(DIR, name);
  if (!existsSync(path)) return [];
  return parseCsv(readFileSync(path, "utf8"));
}

function pct(numerator, denominator) {
  if (!denominator) return `n/a (n=${denominator})`;
  return `${((numerator / denominator) * 100).toFixed(1)}% (n=${denominator})`;
}

function rateLine(label, rows) {
  const cited = rows.filter((r) => r.citation_url).length;
  return `- ${label}: ${pct(cited, rows.length)}`;
}

function countBy(rows, key) {
  const counts = new Map();
  for (const row of rows) {
    const value = row[key] || "(empty)";
    counts.set(value, (counts.get(value) ?? 0) + 1);
  }
  return [...counts.entries()].sort((a, b) => a[0].localeCompare(b[0]));
}

function sum(rows, key) {
  return rows.reduce((total, r) => total + (Number(r[key]) || 0), 0);
}

function latestDate(...values) {
  const dates = values.filter((v) => v && /^\d{4}-\d{2}-\d{2}/.test(v)).map((v) => v.slice(0, 10)).sort();
  return dates.length ? dates[dates.length - 1] : null;
}

export function buildDashboard({ promptLog, gsc, ga4 }) {
  const lines = ["# TidyByte measurement KPI dashboard", "", "Author: YORD.si", ""];
  const generated = latestDate(
    ...promptLog.map((r) => r.run_date),
    ...gsc.map((r) => r.export_date),
    ...ga4.map((r) => r.date_from),
  );
  lines.push(`Generated from data through: ${generated ?? "n/a (no data logged)"}`, "");

  lines.push("## Prompt runs", "");
  if (!promptLog.length) {
    lines.push("- Runs: n/a (n=0)", "- Citation rate: n/a (n=0)", "");
  } else {
    lines.push(`- Runs: ${promptLog.length} (n=${promptLog.length})`);
    lines.push(rateLine("Citation rate (overall)", promptLog));
    for (const group of CORE_GROUPS) {
      lines.push(rateLine(`Citation rate (${group})`, promptLog.filter((r) => r.group === group)));
    }
    lines.push("", "### Runs per group", "");
    for (const [group, n] of countBy(promptLog, "group")) lines.push(`- ${group}: n=${n}`);
    lines.push("", "### Runs per engine", "");
    for (const [engine, n] of countBy(promptLog, "engine")) lines.push(`- ${engine}: n=${n}`);
    lines.push("");
  }

  const branded = promptLog.filter((r) => r.group === "A_branded");
  const brandedWins = branded.filter((r) => r.citation_url && r.recommended_rank).length;
  lines.push("## Branded win rate", "");
  lines.push(`- Group A win rate: ${pct(brandedWins, branded.length)}`);
  lines.push("");

  const mentioned = promptLog.filter((r) => r.mentioned?.toLowerCase() === "yes");
  const factValues = mentioned.map((r) => Number(r.facts_correct)).filter((v) => Number.isFinite(v));
  lines.push("## Fact accuracy", "");
  if (!factValues.length) {
    lines.push(`- Mean facts_correct on mentioned rows: n/a (n=${mentioned.length})`);
    lines.push(`- Accuracy (facts_correct/5): n/a (n=${mentioned.length})`);
  } else {
    const mean = factValues.reduce((a, b) => a + b, 0) / factValues.length;
    lines.push(`- Mean facts_correct on mentioned rows: ${mean.toFixed(2)}/5 (n=${mentioned.length})`);
    lines.push(`- Accuracy (facts_correct/5): ${pct(mean, 5).replace("(n=5)", `(n=${mentioned.length})`)}`);
  }
  lines.push("");

  const genaiPages = gsc.filter((r) => r.source_report === "genai_pages");
  const perfBranded = gsc.filter((r) => r.source_report === "perf_branded");
  lines.push("## GSC", "");
  if (!gsc.length) {
    lines.push("- Generative AI (genai_pages, page-attributed): n/a (n=0)");
    lines.push("- Performance branded (perf_branded clicks): n/a (n=0)");
  } else {
    lines.push(`- Generative AI clicks (genai_pages, page-attributed): ${sum(genaiPages, "clicks")} (n=${genaiPages.length})`);
    lines.push(`- Generative AI impressions (genai_pages, page-attributed): ${sum(genaiPages, "impressions")} (n=${genaiPages.length})`);
    lines.push(`- Performance branded clicks (perf_branded): ${perfBranded.length ? sum(perfBranded, "clicks") : "n/a"} (n=${perfBranded.length})`);
  }
  lines.push("");

  lines.push("## GA4 AI referrers", "");
  const realGa4 = ga4.filter((r) => !Object.values(r).includes("not_instrumented"));
  if (!ga4.length || !realGa4.length) {
    lines.push("- GA4 AI referrers: not instrumented");
  } else {
    for (const row of realGa4) {
      lines.push(`- ${row.date_from} to ${row.date_to}, ${row.session_source} / ${row.session_medium}: sessions=${row.sessions || "n/a"} (n=1)`);
    }
  }
  lines.push("");
  return lines.join("\n");
}

if (import.meta.url === pathToFileURL(resolve(process.argv[1])).href) {
  try {
    const input = {
      promptLog: readCsv("prompt_log.csv"),
      gsc: readCsv("gsc_export.csv"),
      ga4: readCsv("ga4_ai_referrers.csv"),
    };
    const out = resolve(DIR, "kpi_dashboard.md");
    writeFileSync(out, buildDashboard(input));
    console.log(`Wrote ${out}`);
    console.log(`- prompt_log rows: ${input.promptLog.length}`);
    console.log(`- gsc_export rows: ${input.gsc.length}`);
    console.log(`- ga4_ai_referrers rows: ${input.ga4.length}`);
  } catch (error) {
    console.error(`Measurement report failed: ${error.message}`);
    process.exitCode = 1;
  }
}
