import { createServer } from "node:http";
import { readFile } from "node:fs/promises";
import { extname, resolve, sep } from "node:path";
import { brotliCompressSync } from "node:zlib";
import { chromium } from "playwright";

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
    const route = path === "/" ? "/index.html" : path;
    const file = resolve(root, "." + (extname(route) ? route : route + ".html"));
    if (!file.startsWith(root + sep)) return res.writeHead(404).end();
    try {
      if (!cache.has(file)) {
        const raw = await readFile(file);
        const type = mime[extname(file)] ?? "application/octet-stream";
        const compressed = type.startsWith("text/");
        const body = compressed ? brotliCompressSync(raw) : raw;
        const headers = { "content-type": type, "content-length": body.length };
        headers["cache-control"] = path.startsWith("/assets/") ? "public, max-age=31536000, immutable" : "max-age=0, must-revalidate";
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

async function visit(browser, url, profile, measure) {
  const context = await browser.newContext({
    viewport: { width: 390, height: 844 }, deviceScaleFactor: 2, isMobile: true, hasTouch: profile.hasTouch,
    locale: "en-US", reducedMotion: profile.motion,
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
    return await measure(page, url, cdp);
  } finally {
    await context.close();
  }
}

export async function compareMobilePages(measure, { verify, hasTouch = false } = {}) {
  const roots = process.argv.slice(2);
  if (roots.length !== 2) throw new Error("Pass the baseline and revised dist directories.");
  const pairs = Number(process.env.BENCH_PAIRS ?? 9);
  if (!Number.isSafeInteger(pairs) || pairs < 1) throw new Error("BENCH_PAIRS must be a positive integer.");
  const motion = process.env.BENCH_REDUCED_MOTION === "1" ? "reduce" : "no-preference";
  const profile = { motion, hasTouch };
  const sites = [];
  const browser = await chromium.launch({ executablePath: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH });
  try {
    for (const root of roots) sites.push(await serve(root));
    const parity = await verify?.(browser, roots);
    const samples = [[], []];
    for (const site of sites) await visit(browser, site.url, profile, measure);
    for (let pair = 0; pair < pairs; pair++) {
      for (const i of pair % 2 ? [1, 0] : [0, 1]) {
        samples[i].push(await visit(browser, sites[i].url, profile, measure));
      }
    }
    const medians = samples.map((runs) => Object.fromEntries(Object.keys(runs[0]).map((key) => {
      const values = runs.map((run) => run[key]).sort((a, b) => a - b);
      const mid = Math.floor(values.length / 2);
      return [key, values.length % 2 ? values[mid] : (values[mid - 1] + values[mid]) / 2];
    })));
    console.log(JSON.stringify({ chromium: browser.version(), motion, roots, parity, samples, medians }, null, 2));
  } finally {
    for (const site of sites) site.server.close();
    await browser.close();
  }
}
