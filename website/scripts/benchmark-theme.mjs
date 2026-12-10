// Compare a mobile theme change with selecting the active palette in the same build.
import assert from 'node:assert/strict';
import { resolve, join } from 'node:path';
import { chromium } from 'playwright';

const dist = resolve(process.argv[2] ?? 'dist');
const median = values => [...values].sort((a, b) => a - b)[Math.floor(values.length / 2)];
const trials = [];
const browser = await chromium.launch({ executablePath: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH });
try {
  for (let trial = 0; trial < 5; trial++) {
    const page = await browser.newPage({ viewport: { width: 390, height: 844 }, reducedMotion: 'reduce' });
    await page.route('**/*', request => {
      const url = new URL(request.request().url());
      return url.origin === 'http://site.test' ? request.fulfill({ path: join(dist, url.pathname) }) : request.abort();
    });
    const cdp = await page.context().newCDPSession(page);
    await cdp.send('Emulation.setCPUThrottlingRate', { rate: 4 });
    await page.goto('http://site.test/index.html');
    await page.evaluate(() => document.fonts.ready);
    await page.evaluate(() => {
      window.themeSamples = [];
      document.addEventListener('click', event => {
        const option = event.target.closest('[data-theme-option]');
        if (!event.isTrusted || !option) return;
        const theme = option.dataset.themeOption;
        const start = event.timeStamp;
        requestAnimationFrame(() => setTimeout(() => {
          const elapsed = performance.now() - start;
          const applied = document.documentElement.classList.contains('dark') ? 'dark' : 'light';
          const expanded = document.querySelector('[data-theme-toggle]').getAttribute('aria-expanded');
          window.themeSamples.push({ theme, applied, expanded, elapsed, color: getComputedStyle(document.body).backgroundColor });
        }, 0));
      });
    });
    const sequence = ['dark', 'light', 'dark', 'dark', 'light', 'light', 'dark', 'light'];
    for (const [i, theme] of sequence.entries()) {
      await page.locator('[data-theme-toggle]').click();
      await page.locator(`[data-theme-option="${theme}"]`).click();
      await page.waitForFunction(n => window.themeSamples.length === n, i + 1);
    }
    const samples = await page.evaluate(() => window.themeSamples);
    assert.ok(samples.every(s => s.theme === s.applied && s.expanded === 'false'));
    assert.equal(new Set(samples.map(s => s.color)).size, 2);
    const changed = [], unchanged = [];
    for (let i = 2; i < samples.length; i++) {
      (sequence[i] === sequence[i - 1] ? unchanged : changed).push(samples[i].elapsed);
    }
    trials.push({ changed: median(changed), unchanged: median(unchanged) });
    await page.close();
  }
  console.log(JSON.stringify({ units: 'ms to task after next frame', trials,
    changed: median(trials.map(t => t.changed)), unchanged: median(trials.map(t => t.unchanged)) }, null, 2));
} finally {
  await browser.close();
}
