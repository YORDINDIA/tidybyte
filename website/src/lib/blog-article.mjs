import { ELEMENT_NODE, TEXT_NODE, parse } from "ultrahtml";
import { querySelectorAll } from "ultrahtml/selector";
import { plainText } from "./plain-text.js";
import { escapeHtml } from "./escape-html.mjs";

// Escape '<' in JSON so metadata cannot close the script element.
export function blogArticleScript(meta) {
  const blog = meta.blog;
  if (!blog || !meta.datePublished || !meta.dateModified) {
    throw new Error(`missing article metadata for ${meta.route}`);
  }
  const article = {
    '@context': 'https://schema.org',
    '@type': 'Article',
    headline: blog.schemaHeadline ?? blog.heading,
    description: blog.schemaDescription ?? meta.description,
    datePublished: meta.datePublished,
    dateModified: meta.dateModified,
    author: { '@type': 'Person', '@id': 'https://yord.si/#person', name: 'YORD.si', url: 'https://yord.si/' },
    publisher: {
      '@type': 'Organization', '@id': 'https://tidybyte.site/#org', name: 'TidyByte', url: 'https://tidybyte.site',
      logo: { '@type': 'ImageObject', url: 'https://tidybyte.site/assets/img/icon-1024.png', width: 1024, height: 1024 },
    },
    mainEntityOfPage: { '@type': 'WebPage', url: meta.canonical },
    image: meta.ogImage,
  };
  const json = JSON.stringify(article, null, 2).replaceAll('<', '\\u003c');
  return `\n\n  <!-- Structured Data: Article -->\n  <script type="application/ld+json">\n${json}\n  </script>`;
}

// Use the page's authored text before the shared evidence-claim rules run on
// both outputs. Inline emphasis and links contribute their text; icons do not.
function textContent(node) {
  if (node.type === TEXT_NODE) return node.value;
  if (node.type !== ELEMENT_NODE || node.name === "svg" || Object.hasOwn(node.attributes, "hidden")) return "";
  if (node.attributes["aria-hidden"] === "true" || node.name === "style" || node.name === "script") return "";
  const content = node.children.map(textContent).join("");
  return ["br", "p", "div", "li", "blockquote"].includes(node.name) ? ` ${content} ` : content;
}

function elementsWithoutComments(body, selector) {
  // ultrahtml discards a text node immediately preceding a comment. Comments
  // have no visible text and can be removed before parsing.
  const visibleMarkup = body.replace(/<!--[\s\S]*?-->/g, "");
  return querySelectorAll(parse(visibleMarkup), selector);
}

export function articleTocItems(body) {
  const headings = elementsWithoutComments(body, "h2[id]");
  const items = [];
  for (const heading of headings) {
    const id = escapeHtml(plainText(heading.attributes.id));
    const label = escapeHtml(plainText(textContent(heading)));
    if (id && label) items.push(`      <li><a href="#${id}" class="link decoration-1">${label}</a></li>`);
  }
  return `\n${items.join("\n")}\n    `;
}

export function faqEntities(body, selector) {
  return elementsWithoutComments(body, selector).map((summary) => {
    const answer = summary.parent.children.filter((node) => node !== summary).map(textContent).join("");
    const name = plainText(textContent(summary));
    const text = plainText(answer);
    if (!name || !text) throw new Error("A FAQ entry needs a question and an answer.");
    return {
      "@type": "Question", name,
      acceptedAnswer: { "@type": "Answer", text },
    };
  });
}

export function blogFaqScript(body) {
  const mainEntity = faqEntities(body, "details > summary.faq-summary");
  if (!mainEntity.length) return "\n";
  const faq = { "@context": "https://schema.org", "@type": "FAQPage", mainEntity };
  const json = JSON.stringify(faq, null, 2).replaceAll("<", "\\u003c");
  return `\n\n  <!-- Structured Data: FAQPage -->\n  <script type="application/ld+json">\n${json}\n  </script>\n`;
}
