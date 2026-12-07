// Compare two production dist directories in headless Chromium. Both servers
// use the same compression and network profile, with a fresh context per visit.
// Usage: node scripts/bench-home-load.mjs /path/to/baseline/dist dist
import { createServer } from "node:http";
import { readFile } from "node:fs/promises";
import { extname, resolve, sep } from "node:path";
import { brotliCompressSync } from "node:zlib";
import { chromium } from "playwright";

const motion = process.env.BENCH_REDUCED_MOTION === "1" ? "reduce" : "no-preference";
const roots = process.argv.slice(2);
if (roots.length !== 2) throw new Error("Pass the baseline and revised dist directories.");
const mime = {
  ".html": "text/html; charset=utf-8", ".css": "text/css", ".js": "text/javascript",
  ".woff2": "font/woff2", ".webp": "image/webp", ".png": "image/png", ".avif": "image/avif",
};

async function serve(directory) {
  const root = resolve(directory);
  await readFile(resolve(root, "index.html"));
  const cache = new Map();
  const server = createServer(async (req, res) => {
    const path = new URL(req.url, "http://localhost").pathname;
    const file = resolve(root, "." + (path === "/" ? "/index.html" : path));
    if (!file.startsWith(root + sep)) return res.writeHead(404).end();
    try {
      if (!cache.has(file)) {
        const raw = await readFile(file);
        const type = mime[extname(file)] ?? "application/octet-stream";
        const compressed = type.startsWith("text/");
        const body = compressed ? brotliCompressSync(raw) : raw;
        const headers = { "content-type": type, "content-length": body.length };
        if (compressed) headers["content-encoding"] = "br";
        cache.set(file, { headers, body });
      }
      const { headers, body } = cache.get(file);
      res.writeHead(200, headers).end(body);
    } catch {
      res.writeHead(404).end();
    }
  });
  await new Promise((done) => server.listen(0, "127.0.0.1", done));
  return { url: `http://127.0.0.1:${server.address().port}/`, server };
}

async function visit(browser, url) {
  const context = await browser.newContext({
    viewport: { width: 390, height: 844 }, deviceScaleFactor: 2, isMobile: true,
    locale: "en-US", reducedMotion: motion,
  });
  try {
    const page = await context.newPage();
    const cdp = await context.newCDPSession(page);
    await cdp.send("Network.enable");
    await cdp.send("Network.emulateNetworkConditions", {
      offline: false, latency: 40, downloadThroughput: 500_000, uploadThroughput: 125_000,
    });
    await cdp.send("Emulation.setCPUThrottlingRate", { rate: 4 });
    await cdp.send("Performance.enable");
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
  } finally {
    await context.close();
  }
}

const sites = [];
const browser = await chromium.launch({ executablePath: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH });
try {
  for (const root of roots) sites.push(await serve(root));
  const samples = [[], []];
  // Warm each server's compression cache before collecting cold browser visits.
  for (const site of sites) await visit(browser, site.url);
  for (let pair = 0; pair < 9; pair++) {
    for (const i of pair % 2 ? [1, 0] : [0, 1]) {
      samples[i].push(await visit(browser, sites[i].url));
    }
  }
  const median = (values) => values.sort((a, b) => a - b)[Math.floor(values.length / 2)];
  const summary = samples.map((runs) => ({
    lcpMs: median(runs.map((r) => r.lcpMs)), layoutMs: median(runs.map((r) => r.layoutMs)),
  }));
  console.log(JSON.stringify({ chromium: browser.version(), motion, roots, samples, medians: summary }, null, 2));
} finally {
  for (const site of sites) site.server.close();
  await browser.close();
}
