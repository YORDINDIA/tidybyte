import { parse, ELEMENT_NODE, TEXT_NODE } from "ultrahtml";
import { plainText } from "./plain-text.js";

const EVIDENCE_MARKERS = [
  /\b(?:study|studies|survey|surveys|analysis by|report found|research from|research suggests|according to)\b/i,
  /\b(?:users report|users reported|user reports|in testing|we tested|we surveyed|average TidyByte user|average iPhone|average library|average user|typical library)\b/i,
];

const METRIC_MARKER = /\b\d+(?:\.\d+)?\s*(?:GB|MB)\b/i;
// A percentage must describe a library outcome. Display zoom, quality slider
// settings and "100% on your device" can all occur alongside the word "photo".
const PERCENT_OF_LIBRARY = /\d\s*%\s+(?:of\s+(?:[\w-]+\s+){0,4}(?:storage|space|librar(?:y|ies)|photos?|duplicates?)|(?:near[- ])?duplicates?|(?:more|fewer)\s+(?:photos?|duplicates?)|(?:storage\s+)?savings?)\b/i;
const PERCENT_CHANGE = /\b(?:save|reclaim|recover|reduce|shrink|cut)\w*\s+(?:(?:by|about|roughly|up to|around)\s+)*\d+(?:\.\d+)?(?:\s*(?:[-–—]|to)\s*\d+(?:\.\d+)?)?\s*%/i;
const METRIC_CONTEXT = /\b(?:users?|library|libraries|photos?|storage|savings?|reclaim|session|duplicates?|similar|compression)\b/i;
const PRICE_MARKER = /(?:[$€£]\s*\d|\b\d+(?:\.\d+)?\s*(?:per week|per year|\/week|\/year))/i;
const PRICE_CONTEXT = /\b(?:subscription|plan|pricing|price|cost|competitor|Smart Cleaner|Slidebox|Gemini Photos|CleanMyPhone)\b/i;
const SUPERLATIVE_MARKER = /\b(?:the best (?:option|choice|(?:[\w-]+ ){0,3}(?:app|cleaner|tool|finder))|most comprehensive|clear winner|tops our list|natural replacement|only (?:major|popular))\b/i;

const NEUTRAL_RESULT = "Results vary by library, device, and settings.";
const RESULT_COPY = NEUTRAL_RESULT + " TidyByte shows the actual items and sizes before you confirm.";
const COMPARISON_COPY = "Pricing, features, and privacy practices can change by region and release. Check the current product page before comparing.";

function replacementFor(sentence) {
  if (/https?:\/\//i.test(sentence) || /\?$/.test(sentence.trim())) return null;
  if (PRICE_MARKER.test(sentence) && PRICE_CONTEXT.test(sentence)) return COMPARISON_COPY;
  if (EVIDENCE_MARKERS.some(marker => marker.test(sentence)) ||
      (METRIC_MARKER.test(sentence) && METRIC_CONTEXT.test(sentence)) ||
      SUPERLATIVE_MARKER.test(sentence)) return RESULT_COPY;
  if (METRIC_CONTEXT.test(sentence) && (PERCENT_OF_LIBRARY.test(sentence) || PERCENT_CHANGE.test(sentence))) {
    // Keep the existing app guidance for cleanup actions. A percentage about
    // storage use alone does not imply the reader is using TidyByte.
    return /\b(?:TidyByte|reclaim)\b/i.test(sentence) ? RESULT_COPY : NEUTRAL_RESULT;
  }
  return null;
}

// Keep decimal points, versions and domain names inside their sentence. A
// newline also separates Markdown headings, table rows and list items.
function* claimEdits(text) {
  let pending;
  for (const match of text.matchAll(/[^.!?\r\n]+(?:\.(?=\w)[^.!?\r\n]+)*(?:[.!?]+|:(?=\s|$))/g)) {
    const copy = replacementFor(plainText(match[0]));
    if (!copy) continue;
    const start = match.index + match[0].match(/^\s*/)[0].length;
    const end = match.index + match[0].length;
    if (pending?.copy === copy && /^[^\S\r\n]*$/.test(text.slice(pending.end, start))) {
      pending.end = end;
    } else {
      if (pending) yield pending;
      pending = { start, end, copy };
    }
  }
  if (pending) yield pending;
}

export function sanitizeEvidenceText(text) {
  let result = "";
  let cursor = 0;
  for (const { start, end, copy } of claimEdits(text)) {
    result += text.slice(cursor, start) + copy;
    cursor = end;
  }
  return result + text.slice(cursor);
}

export function sanitizeMetaDescription(text) {
  let sanitized = sanitizeEvidenceText(text).trim();
  if (sanitized.length > 165) {
    sanitized = `${sanitized.slice(0, 162).replace(/\s+\S*$/, "")}...`;
  }
  if (sanitized.length < 110) {
    sanitized = `${sanitized} See verified features and current limits on the page.`;
  }
  return sanitized;
}

const INLINE = new Set(["a", "b", "em", "i", "mark", "small", "span", "strong", "sub", "sup", "u"]);
const PROTECTED = new Set(["h1", "h2", "h3", "h4", "h5", "h6", "code", "kbd", "pre", "script", "style", "svg", "textarea"]);

// Match a sentence across its inline elements, then edit only the affected
// source text. The tags and their original attributes never need serialization.
export function sanitizeEvidenceHtml(html) {
  const edits = [];
  let runs = [];
  let paragraph = "";
  function flush() {
    for (const { start, end, copy } of claimEdits(paragraph)) {
      const parts = runs.filter(run => run.end > start && run.start < end);
      const links = [...new Set(parts.map(run => run.link).filter(Boolean))];
      // A link around the claim gets its replacement. A separate, descriptive
      // link inside a replaced sentence remains a readable reference.
      const references = new Map();
      for (const link of links) {
        const linked = runs.filter(run => run.link === link);
        const hasOtherWords = parts.some(run => run.link !== link &&
          /[\p{L}\p{N}]/u.test(paragraph.slice(Math.max(start, run.start), Math.min(end, run.end))));
        if (linked[0].start >= start && linked.at(-1).end <= end && hasOtherWords) {
          const label = plainText(link.label);
          references.set(link, replacementFor(label) || /^\d[\d.,\s%]*(?:\s+(?:duplicate\s+)?photos?)?$/i.test(label));
        }
      }
      // Keep the replacement in its original link or deepest inline styling.
      const candidates = links.length ? parts.filter(run => run.link === links[0]) : parts;
      const first = candidates.reduce((best, run) => run.depth > best.depth ? run : best);
      for (const run of parts) {
        let value = "";
        if (references.has(run.link)) {
          if (!references.get(run.link)) continue;
          if (run === parts.find(part => part.link === run.link)) value = "Source";
        } else if (!references.size && run === first) {
          value = copy;
        }
        const from = run.offset + Math.max(0, start - run.start);
        const to = run.offset + Math.min(run.end, end) - run.start;
        edits.push({ from, to, value });
      }
      const embedded = [...references.keys()];
      for (const [i, link] of embedded.entries()) {
        const prefix = i ? ", " : `${copy} See also `;
        edits.push({ from: link.open, to: link.open, value: prefix });
        if (i === embedded.length - 1) edits.push({ from: link.close, to: link.close, value: "." });
      }
    }
    runs = [];
    paragraph = "";
  }

  function addText(from, to, link, depth) {
    if (from >= to) return;
    const text = html.slice(from, to);
    const start = paragraph.length;
    paragraph += text;
    if (link) link.label += text;
    runs.push({ offset: from, start, end: paragraph.length, link, depth });
  }

  function visit(parent, from, to, link, depth) {
    let cursor = from;
    for (const child of parent.children) {
      if (child.type === TEXT_NODE) continue;
      const [open, close] = child.loc;
      if (!close) continue;
      addText(cursor, open.start, link, depth);
      if (child.type === ELEMENT_NODE) {
        const tag = child.name.toLowerCase();
        const blocked = PROTECTED.has(tag) || Object.hasOwn(child.attributes, "hidden") || child.attributes["aria-hidden"] === "true";
        const boundary = blocked || !INLINE.has(tag);
        if (boundary) flush();
        if (!blocked && close !== open) {
          const childLink = tag === "a" ? { open: open.start, close: close.end, label: "" } : link;
          visit(child, open.end, close.start, childLink, boundary ? 0 : depth + 1);
        }
        if (boundary) flush();
      }
      cursor = close.end;
    }
    addText(cursor, to, link, depth);
  }
  // ultrahtml treats '>' inside a quoted attribute as the end of its tag.
  // Mask it for parsing only; all ranges and output refer to the original HTML.
  const markup = html.replace(/<[\w:-]+(?:[^"'<>]|"[^"]*"|'[^']*')*>/g,
    tag => tag.slice(0, -1).replaceAll(">", " ") + ">");
  visit(parse(markup), 0, html.length, null, 0);
  flush();
  edits.sort((a, b) => a.from - b.from || a.to - b.to);
  let result = "";
  let cursor = 0;
  for (const { from, to, value } of edits) {
    result += html.slice(cursor, from) + value;
    cursor = to;
  }
  return result + html.slice(cursor);
}

export function sanitizeJsonLdTail(tail) {
  return tail.replace(/(<script\s+type="application\/ld\+json">)([\s\S]*?)(<\/script>)/gi, (_match, open, body, close) => {
    try {
      const parsed = JSON.parse(body);
      const sanitize = (value) => {
        if (typeof value === "string") return sanitizeEvidenceText(value);
        if (Array.isArray(value)) return value.map(sanitize);
        if (value && typeof value === "object") return Object.fromEntries(Object.entries(value).map(([key, item]) => [key, sanitize(item)]));
        return value;
      };
      return `${open}\n${JSON.stringify(sanitize(parsed), null, 2).replaceAll("<", "\\u003c")}\n  ${close}`;
    } catch {
      return _match;
    }
  });
}
