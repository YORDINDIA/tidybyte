// Usage: node scripts/benchmark-interactions.mjs /path/to/base/dist /path/to/current/dist
import assert from "node:assert/strict";
import { join, resolve } from "node:path";
import { chromium } from "playwright";

const paths = process.argv.slice(2);
if (paths.length !== 2) throw new Error("Pass the baseline and candidate production dist directories");
const builds = paths.map(path => resolve(path));
const median = values => [...values].sort((a, b) => a - b)[Math.floor(values.length / 2)];

const browser = await chromium.launch({ executablePath: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH });
try {
  for (const route of ["index", "blog"]) {
    const samples = [[], []];
    for (let pair = 0; pair < 5; pair++) {
      for (const variant of pair % 2 ? [1, 0] : [0, 1]) {
        const page = await browser.newPage({ viewport: { width: 390, height: 844 }, reducedMotion: route === "blog" ? "reduce" : "no-preference" });
        try {
          await page.route("**/*", request => {
            const url = new URL(request.request().url());
            if (url.origin !== "http://site.test") return request.abort();
            return request.fulfill({ path: join(builds[variant], url.pathname) });
          });
          const devtools = await page.context().newCDPSession(page);
          await devtools.send("Emulation.setCPUThrottlingRate", { rate: 4 });
          await devtools.send("Performance.enable");
          await page.goto(`http://site.test/${route}.html`);
          await page.evaluate(() => document.fonts.ready);
          const run = () => page.evaluate(async route => {
            const home = route === "index";
            const buttons = [...document.querySelectorAll(home ? "[data-desk-item]" : "[data-filter]")];
            if (buttons.length === 0) throw new Error(`Missing buttons on ${route}`);
            const handlers = [], frames = [];
            const frame = () => new Promise(resolve => requestAnimationFrame(resolve));
            buttons[0].scrollIntoView({ block: "center", behavior: "instant" });
            await frame();
            await frame();
            for (const active of [true, false]) {
              for (const button of buttons) {
                const start = performance.now();
                button.click();
                handlers.push(performance.now() - start);
                await frame();
                await new Promise(resolve => setTimeout(resolve, 0));
                frames.push(performance.now() - start);
                if (home ? button.dataset.cleaned !== String(active) : button.getAttribute("aria-pressed") !== "true") {
                  throw new Error("A button failed to update its state");
                }
              }
            }
            return { handlers, frames };
          }, route);
          const layouts = async () => (await devtools.send("Performance.getMetrics")).metrics.find(metric => metric.name === "LayoutCount").value;
          await run();
          const before = await layouts();
          const { handlers, frames } = await run();
          assert.ok(frames.length > 0);
          samples[variant].push({ handlerMs: median(handlers), nextFrameTaskMs: median(frames), layouts: await layouts() - before });
        } finally {
          await page.close();
        }
      }
    }
    const summary = samples.map(runs => Object.fromEntries(Object.keys(runs[0]).map(key => [key, median(runs.map(run => run[key]))])));
    console.log(JSON.stringify({ route, baseline: summary[0], candidate: summary[1], samples }, null, 2));
  }
} finally {
  await browser.close();
}
