const EVIDENCE_MARKERS = [
  /\b(?:study|studies|survey|surveys|analysis by|report found|research from|research suggests|according to)\b/i,
  /\b(?:users report|users reported|user reports|in testing|we tested|we surveyed|average TidyByte user|average iPhone|average library|average user|typical library)\b/i,
];

const METRIC_MARKER = /\b(?:\d+(?:\.\d+)?\s*%|\d+(?:\.\d+)?\s*(?:GB|MB))\b/i;
const METRIC_CONTEXT = /\b(?:users?|library|libraries|photos?|storage|savings?|reclaim|session|duplicates?|similar|compression)\b/i;
const PRICE_MARKER = /(?:[$€£]\s*\d|\b\d+(?:\.\d+)?\s*(?:per week|per year|\/week|\/year))/i;
const PRICE_CONTEXT = /\b(?:subscription|plan|pricing|price|cost|competitor|Smart Cleaner|Slidebox|Gemini Photos|CleanMyPhone)\b/i;
const SUPERLATIVE_MARKER = /\b(?:the best|most comprehensive|clear winner|tops our list|natural replacement|only (?:major|popular))\b/i;

const RESULT_COPY = "Results vary by library, device, and settings. TidyByte shows the actual items and sizes before you confirm.";
const COMPARISON_COPY = "Pricing, features, and privacy practices can change by region and release. Check the current product page before comparing.";
const escapeRegex = (value) => value.replace(/[.*+?^${}()|[\]\\]/g, "\\$&");

function isUnsupportedClaim(sentence) {
  if (/https?:\/\//i.test(sentence) || /\?$/.test(sentence.trim())) return false;
  if (EVIDENCE_MARKERS.some((marker) => marker.test(sentence))) return true;
  if (METRIC_MARKER.test(sentence) && METRIC_CONTEXT.test(sentence)) return true;
  if (PRICE_MARKER.test(sentence) && PRICE_CONTEXT.test(sentence)) return true;
  return SUPERLATIVE_MARKER.test(sentence);
}

export function sanitizeEvidenceText(text) {
  const sanitized = text.replace(/[^.!?]+(?:[.!?]+|:(?=\s|$))/g, (sentence) => {
    if (!isUnsupportedClaim(sentence)) return sentence;
    const leadingWhitespace = sentence.match(/^\s*/)?.[0] ?? "";
    const replacement = PRICE_MARKER.test(sentence) && PRICE_CONTEXT.test(sentence)
      ? COMPARISON_COPY
      : RESULT_COPY;
    return `${leadingWhitespace}${replacement}`;
  });
  return sanitized
    .replace(new RegExp(`(?:${escapeRegex(RESULT_COPY)}\\s*){2,}`, "g"), RESULT_COPY)
    .replace(new RegExp(`(?:${escapeRegex(COMPARISON_COPY)}\\s*){2,}`, "g"), COMPARISON_COPY);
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

export function sanitizeEvidenceHtml(html) {
  const headings = [];
  const inline = [];
  const withHeadingsMasked = html.replace(/<h[1-6]\b[^>]*>[\s\S]*?<\/h[1-6]>/gi, (heading) => {
    const marker = `__TIDYBYTE_HEADING_${headings.length}__`;
    headings.push(heading);
    return marker;
  });
  const masked = withHeadingsMasked.replace(/<(?:a|strong|em|b|i|code|kbd)\b[\s\S]*?<\/(?:a|strong|em|b|i|code|kbd)>/gi, (element) => {
    const marker = `__TIDYBYTE_INLINE_${inline.length}__`;
    inline.push(element);
    return marker;
  });
  const sanitized = masked.replace(/>([^<]*)</g, (_match, text) => {
    const next = sanitizeEvidenceText(text);
    if (next === text) return `>${next}<`;
    const markers = [...text.matchAll(/__TIDYBYTE_INLINE_\d+__/g)].map(([marker]) => marker);
    return `>${next}${markers.length ? ` ${markers.join(" ")}` : ""}<`;
  });
  const restoredInline = sanitized.replace(/__TIDYBYTE_INLINE_(\d+)__/g, (_match, index) => inline[Number(index)]);
  return restoredInline.replace(/__TIDYBYTE_HEADING_(\d+)__/g, (_match, index) => headings[Number(index)]);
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
