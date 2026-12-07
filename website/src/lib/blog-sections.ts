import { ELEMENT_NODE, parse, walkSync, type ElementNode } from "ultrahtml";
import downloadCard from "../content/blog/download-card.html?raw";
import cardFaq from "../content/faq-card.html?raw";
import numberedFaq from "../content/faq-numbered.html?raw";
import faqTemplate from "../content/blog/faq.html?raw";
import tocTemplate from "../content/blog/toc.html?raw";
import { articleTocItems } from "./blog-article.mjs";

function faqSection(source: string, details: ElementNode): string {
  const summary = details.children.find((child) => child.type === ELEMENT_NODE && child.name === "summary");
  if (!summary) throw new Error("An article FAQ needs a summary.");
  const question = source.slice(summary.loc[0].end, summary.loc[1].start);
  const answer = source.slice(summary.loc[1].end, details.loc[1].start).trim();
  return faqTemplate.trimEnd().replace(/{{(QUESTION|ANSWER)}}/g, (_, slot) => slot === "QUESTION" ? question : answer);
}

function articleDownloadCard(source: string, section: ElementNode): string {
  const children = section.children.filter((child) => child.type === ELEMENT_NODE);
  const [heading, description, link] = children;
  if (children.length !== 3 || heading.name !== "h2" || description.name !== "p" || link.name !== "a") {
    throw new Error("An article download card needs a heading, a paragraph and a related tool link.");
  }
  const slots = {
    OPEN: source.slice(section.loc[0].start, section.loc[0].end).replace(" data-blog-download", ""),
    HEADING: source.slice(heading.loc[0].end, heading.loc[1].start),
    DESCRIPTION: source.slice(description.loc[0].end, description.loc[1].start),
    LINK: source.slice(link.loc[0].start, link.loc[1].end),
  };
  const indent = source.slice(0, section.loc[0].start).match(/(?:^|\n)([ \t]*)$/)?.[1] ?? "";
  const card = downloadCard.trimEnd().replaceAll("\n", "\n" + indent);
  return card.replace(/{{(OPEN|HEADING|DESCRIPTION|LINK)}}/g, (_, key: keyof typeof slots) => slots[key]);
}

function pageFaq(source: string, details: ElementNode, number: number): string {
  const summary = details.children.find((child) => child.type === ELEMENT_NODE && child.name === "summary");
  const paragraph = details.children.find((child) => child.type === ELEMENT_NODE && child.name === "p");
  if (!summary || !paragraph) throw new Error("A page FAQ needs a summary and an answer paragraph.");
  const slots = {
    QUESTION: source.slice(summary.loc[0].end, summary.loc[1].start),
    ANSWER: source.slice(paragraph.loc[0].end, paragraph.loc[1].start),
    NUMBER: String(number).padStart(2, "0"),
  };
  const template = details.attributes["data-page-faq"] === "numbered" ? numberedFaq : cardFaq;
  return template.trimEnd().replace(/{{(QUESTION|ANSWER|NUMBER)}}/g, (_, key: keyof typeof slots) => slots[key]);
}

function tableOfContents(source: string, list: ElementNode): string {
  let start = list.loc[0].end;
  let items = "";
  walkSync(list, (link) => {
    if (link.type !== ELEMENT_NODE || link.name !== "a" || link.attributes.href?.startsWith("#") !== true) return;
    if (Object.hasOwn(link.attributes, "class")) return;
    const insertion = link.loc[0].end - 1;
    items += source.slice(start, insertion) + ' class="link decoration-1"';
    start = insertion;
  });
  items += source.slice(start, list.loc[1].start);
  return tocTemplate.trimEnd().replace("{{ITEMS}}", () => items);
}

function articleTable(source: string, template: ElementNode): string {
  const table = template.children.find((child) => child.type === ELEMENT_NODE && child.name === "table");
  if (table === undefined) throw new Error("An article table template needs a table.");
  let start = template.loc[0].end;
  let rows = "";
  walkSync(table, (row) => {
    if (row.type !== ELEMENT_NODE || row.name !== "tr") return;
    if (row.parent !== table && row.parent?.parent !== table) return;
    const cells = row.children.filter((child) => child.type === ELEMENT_NODE && (child.name === "td" || child.name === "th"));
    for (const [column, cell] of cells.entries()) {
      if (cell.type !== ELEMENT_NODE || cell.name !== "td" || Object.hasOwn(cell.attributes, "class")) continue;
      const padding = column === cells.length - 1 ? "py-3" : "py-3 pr-4";
      const insertion = cell.loc[0].end - 1;
      rows += source.slice(start, insertion) + ` class="${padding} border-t border-hairline px-3 py-2.5 align-top"`;
      start = insertion;
    }
  });
  return rows + source.slice(start, template.loc[1].start);
}

const articleStyles: Record<string, string> = {
  p: "muted mt-4 text-base leading-relaxed sm:text-lg",
  h2: "h-section mt-12 scroll-mt-24 text-2xl sm:text-3xl",
  h3: "mt-8 text-lg font-semibold text-ink",
  ul: "muted mt-4 space-y-2 text-base sm:text-lg",
};

// Replace only the marked sections. Slicing the original source preserves
// authored inline markup, entities and spacing in both HTML and Markdown.
export function renderBlogSections(source: string): string {
  const tocMarker = "<!-- BLOG_TOC -->";
  if (!source.includes("data-blog-") && !source.includes("data-page-faq") && !source.includes(tocMarker)) return source;
  let faqNumber = 0;
  const pieces: string[] = [];
  let end = 0;
  walkSync(parse(source), (node) => {
    if (node.type !== ELEMENT_NODE || node.loc[0].start < end) return;
    // Apply the article's default typography only to direct children. Keep
    // opt-in classes and markup inside tables, callouts and FAQ answers.
    if ((node.name === "article" || node.name === "section") && Object.hasOwn(node.attributes, "data-blog-prose")) {
      const opening = source.slice(node.loc[0].start, node.loc[0].end);
      const layout = node.name === "article" ? ' class="container-prose mx-auto max-w-prose"' : "";
      pieces.push(source.slice(end, node.loc[0].start), opening.replace(" data-blog-prose", layout));
      end = node.loc[0].end;
      return;
    }
    if (node.parent?.type === ELEMENT_NODE && Object.hasOwn(node.parent.attributes, "data-blog-prose") &&
        Object.hasOwn(articleStyles, node.name) && !Object.hasOwn(node.attributes, "class")) {
      const insertion = node.loc[0].end - 1;
      pieces.push(source.slice(end, insertion), ` class="${articleStyles[node.name]}"`);
      end = insertion;
      return;
    }
    let rendered: string;
    if (node.name === "section" && Object.hasOwn(node.attributes, "data-blog-download")) {
      rendered = articleDownloadCard(source, node);
    } else if (node.name === "details" && Object.hasOwn(node.attributes, "data-page-faq")) {
      rendered = pageFaq(source, node, ++faqNumber);
    } else if (node.name === "details" && Object.hasOwn(node.attributes, "data-blog-faq")) {
      rendered = faqSection(source, node);
    } else if (node.name === "ol" && Object.hasOwn(node.attributes, "data-blog-toc")) {
      rendered = tableOfContents(source, node);
    } else if (node.name === "template" && Object.hasOwn(node.attributes, "data-blog-table")) {
      rendered = articleTable(source, node);
    } else {
      return;
    }
    pieces.push(source.slice(end, node.loc[0].start), renderBlogSections(rendered));
    end = node.loc[1].end;
  });
  const output = pieces.join("") + source.slice(end);
  if (!output.includes(tocMarker)) return output;
  return output.replace(tocMarker, () => tocTemplate.trimEnd().replace("{{ITEMS}}", () => articleTocItems(output)));
}
