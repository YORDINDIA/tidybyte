// Usage: node scripts/bench-home-load.mjs /path/to/baseline/dist dist
import { compareMobilePages } from "./lib/benchmark-pages.mjs";

await compareMobilePages(async (page, url, cdp) => {
  await page.addInitScript(() => {
    new PerformanceObserver((list) => {
      window.homeLcp = list.getEntries().at(-1).startTime;
    }).observe({ type: "largest-contentful-paint", buffered: true });
  });
  await page.goto(url, { waitUntil: "networkidle" });
  await page.evaluate(() => document.fonts.ready);
  await page.waitForFunction(() => window.homeLcp > 0);
  const lcp = await page.evaluate(() => window.homeLcp);
  const { metrics } = await cdp.send("Performance.getMetrics");
  return { lcpMs: lcp, layoutMs: metrics.find((m) => m.name === "LayoutDuration").value * 1000 };
});
