import { faqEntities } from "./blog-article.mjs";

function schemaScript(type: string, fields: object, label = type): string {
  const schema = { "@context": "https://schema.org", "@type": type, ...fields };
  const json = JSON.stringify(schema, null, 2).replaceAll("<", "\\u003c");
  const indented = json.split("\n").map((line) => `  ${line}`).join("\n");
  return `  <!-- Structured Data: ${label} -->\n  <script type="application/ld+json">\n${indented}\n  </script>\n`;
}

export function breadcrumbScript(route: string, name: string, parent?: { name: string; route: string }): string {
  const trail = [{ name: "Home", route: "/" }];
  if (parent) trail.push(parent);
  trail.push({ name, route });
  return schemaScript("BreadcrumbList", {
    itemListElement: trail.map((entry, index) => ({
      "@type": "ListItem",
      position: index + 1,
      name: entry.name,
      item: new URL(entry.route, "https://tidybyte.site").href,
    })),
  });
}

export function pageFaqScript(body: string, options: { id?: string; label?: string } = {}): string {
  const mainEntity = faqEntities(body, "details[data-page-faq] > summary");
  // These pages publish straight apostrophes in schema answers, even when
  // the visible text uses a typographic apostrophe or its HTML entity.
  for (const { acceptedAnswer } of mainEntity) {
    acceptedAnswer.text = acceptedAnswer.text.replaceAll("’", "'");
  }
  return schemaScript("FAQPage", {
    ...(options.id ? { "@id": options.id } : {}),
    mainEntity,
  }, options.label);
}
