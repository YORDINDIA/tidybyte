import { ELEMENT_NODE, parse, walkSync, type ElementNode } from "ultrahtml";
import faqTemplate from "../content/blog/faq.html?raw";
import tocTemplate from "../content/blog/toc.html?raw";

function faqSection(source: string, details: ElementNode): string {
  const summary = details.children.find((child) => child.type === ELEMENT_NODE && child.name === "summary");
  if (!summary) throw new Error("An article FAQ needs a summary.");
  const question = source.slice(summary.loc[0].end, summary.loc[1].start);
  const answer = source.slice(summary.loc[1].end, details.loc[1].start).trim();
  return faqTemplate.trimEnd().replace(/{{(QUESTION|ANSWER)}}/g, (_, slot) => slot === "QUESTION" ? question : answer);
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

// Replace only the marked sections. Slicing the original source preserves
// authored inline markup, entities and spacing in both HTML and Markdown.
export function renderBlogSections(source: string): string {
  if (!source.includes("data-blog-")) return source;
  const pieces: string[] = [];
  let end = 0;
  walkSync(parse(source), (node) => {
    if (node.type !== ELEMENT_NODE || node.loc[0].start < end) return;
    let rendered: string;
    if (node.name === "details" && Object.hasOwn(node.attributes, "data-blog-faq")) {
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
  return pieces.join("") + source.slice(end);
}
