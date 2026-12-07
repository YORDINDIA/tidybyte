import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { chmodSync, copyFileSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, relative } from "node:path";
import { fileURLToPath } from "node:url";
import test from "node:test";
import { parse } from "yaml";
import { RENDER_SOURCE_PATHS, SURFACES } from "../../ios/scripts/growth/manifest.mjs";

const workflows = new URL("../../.github/workflows/", import.meta.url);
const ci = parse(readFileSync(new URL("ci.yml", workflows), "utf8"));
const growth = parse(readFileSync(new URL("growth.yml", workflows), "utf8"));

function sandbox(t, name, program) {
  const dir = mkdtempSync(join(tmpdir(), "tidybyte-ci-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const executable = join(dir, name);
  writeFileSync(executable, program);
  chmodSync(executable, 0o755);
  return (script, fixture, env = {}) => {
    const output = join(dir, "output");
    writeFileSync(output, "");
    const result = spawnSync("bash", ["-e", "-o", "pipefail", "-c", script + "\nwait"], {
      encoding: "utf8",
      timeout: 10000,
      env: { PATH: dir + ":" + process.env.PATH, CASE: JSON.stringify(fixture),
        GITHUB_ENV: output, GITHUB_OUTPUT: output, GITHUB_REPOSITORY: "test/repo", PR: "1", ...env },
    });
    return { status: result.status, stderr: result.stderr, output: readFileSync(output, "utf8") };
  };
}

// Only the API and simulator boundaries are replaced. The workflow's Bash, jq and Python run unchanged.
const fakeGh = `#!/usr/bin/env node
const { spawnSync } = require("node:child_process");
const args = process.argv.slice(2);
const c = JSON.parse(process.env.CASE);
const url = args.find(x => x.startsWith("repos/"));
if (args[0] !== "api" || !url || c.fail === "count") process.exit(1);
const listing = url.endsWith("/files");
const pages = listing ? (args.includes("--paginate") ? c.pages : c.pages.slice(0, 1)) : [{changed_files:c.count}];
for (const page of pages) {
  const query = args.indexOf("--jq");
  if (query >= 0) {
    const run = spawnSync("jq", ["-r", args[query + 1]], { input: JSON.stringify(page), encoding: "utf8" });
    if (run.status !== 0) process.exit(1);
    process.stdout.write(run.stdout);
  } else console.log(JSON.stringify(page));
  if (listing && c.fail === "page") process.exit(1);
}
`;

const fakeXcrun = `#!/usr/bin/env node
const { appendFileSync } = require("node:fs");
const args = process.argv.slice(2);
if (args.join(" ") === "simctl list devices available -j") console.log(process.env.CASE);
else if (args.length === 3 && args[0] === "simctl" && args[1] === "boot")
  appendFileSync(process.env.GITHUB_ENV, "BOOT=" + args[2] + "\\n");
else process.exit(1);
`;

test("iOS CI skips only a complete pull-request diff containing exclusively unrelated paths", t => {
  const run = sandbox(t, "gh", fakeGh);
  const script = ci.jobs.changes.steps.find(s => s.id === "diff").run;
  const job = ci.jobs["build-and-test"];
  assert.equal(ci.jobs.changes.permissions["pull-requests"], "read");
  assert.equal(ci.jobs.changes.permissions.contents, "read");
  assert.equal(job.needs, "changes");
  assert.equal(job.if, "${{ !cancelled() && needs.changes.outputs.ios != 'false' }}");
  assert.equal(run(script, { fail: "count" }, { EVENT: "push" }).output, "ios=true\n");
  const classify = c => run(script, c, { EVENT: "pull_request" });
  for (const from of ["docs/old", "ios/old", ".github/workflows/ci.yml"]) {
    for (const to of ["docs/new", "ios/new", ".github/workflows/ci.yml"]) {
      const record = { filename: to, previous_filename: from };
      const other = { filename: "website/path with\na newline" };
      for (const pages of [[[other, record]], [[other], [record]], [[record], [other]]]) {
        const result = classify({ count: 2, pages });
        assert.equal(result.status, 0, result.stderr);
        assert.equal(result.output, `ios=${[from, to].some(p => p.startsWith("ios/") || p === ".github/workflows/ci.yml")}\n`);
      }
    }
  }
  for (const fixture of [{ count: 0, pages: [[]] }, { count: 1, pages: [[]] },
    { count: 2, pages: [[{ filename: "README.md" }]] }, { count: 3000, pages: [] }]) {
    assert.equal(classify(fixture).output, "ios=true\n", JSON.stringify(fixture));
  }
  for (const fail of ["count", "page"]) {
    const result = classify({ count: 1, pages: [[{ filename: "docs/a" }]], fail });
    assert.notEqual(result.status, 0);
    assert.equal(result.output, "");
  }
});

test("the newest compatible iOS runtime supplies exactly one non-Duo simulator", t => {
  const run = sandbox(t, "xcrun", fakeXcrun);
  const script = ci.jobs["build-and-test"].steps.find(s => s.name?.startsWith("Pick and boot")).run;
  const key = version => `com.apple.CoreSimulator.SimRuntime.iOS-${version}`;
  const phone = { name: "iPhone Pro", udid: "first" };
  const duo = { name: "iPhone Duo", udid: "duo" };
  const pad = { name: "iPad Pro", udid: "pad" };
  for (const oldPhones of [[], [phone]]) {
    for (const newPhones of [[], [phone], [duo, pad], [pad, { ...phone, udid: "new" }, phone]]) {
      const runtimes = [[key("26-9"), oldPhones], [key("26-10"), newPhones],
        ["com.apple.CoreSimulator.SimRuntime.tvOS-99-0", [phone]]];
      for (const entries of [runtimes, [...runtimes].reverse()]) {
        const chosen = [...newPhones, ...oldPhones].find(d => d.name === phone.name);
        const result = run(script, { devices: Object.fromEntries(entries) });
        if (chosen) {
          assert.equal(result.status, 0, result.stderr);
          assert.equal(result.output, `DESTINATION=platform=iOS Simulator,id=${chosen.udid}\nSIMULATOR_ID=${chosen.udid}\nBOOT=${chosen.udid}\n`);
        } else {
          assert.notEqual(result.status, 0);
          assert.equal(result.output, "");
        }
      }
    }
  }
  assert.notEqual(run(script, { devices: {} }).status, 0);
});

test("build and test reuse the same derived data and growth inputs trigger rendering before verification", () => {
  const ios = ci.jobs["build-and-test"];
  const commands = ios.steps.map(s => s.run ?? "");
  const build = commands.find(s => s.includes("xcodebuild build-for-testing"));
  const check = commands.find(s => s.includes("xcodebuild test-without-building"));
  for (const script of [build, check]) {
    assert.match(script, /-derivedDataPath "\$DERIVED_DATA_PATH"/);
    assert.match(script, /-destination "\$DESTINATION"/);
  }
  const boot = commands.findIndex(s => s.includes("simctl boot "));
  assert.ok(boot >= 0 && boot < commands.indexOf(build) && commands.indexOf(build) < commands.indexOf(check));
  assert.match(check, /simctl bootstatus "\$SIMULATOR_ID" -b/);
  assert.equal(ci.concurrency["cancel-in-progress"], "${{ github.event_name == 'pull_request' }}");
  assert.equal(ci.concurrency.group, "ci-${{ github.event_name == 'pull_request' && github.ref || github.sha }}");
  const inputs = ["ios/docs/growth/art/x.png", "ios/scripts/growth/build-assets.mjs",
    "ios/docs/appstore/listings.json", "website/public/assets/fonts/Fredoka.ttf", "ios/package-lock.json"];
  for (const event of ["push", "pull_request"]) {
    for (const path of inputs) assert.ok(growth.on[event].paths.some(pattern => pattern.endsWith("/**")
      ? path.startsWith(pattern.slice(0, -2)) : path === pattern), `${event} misses ${path}`);
  }
  const steps = growth.jobs.render.steps.map(s => s.run ?? "").join("\n").split("\n").map(s => s.trim());
  assert.match(growth.jobs.render["runs-on"], /^macos-/);
  const render = steps.indexOf("npm run growth");
  assert.ok(render >= 0 && render < steps.indexOf("npm run check:growth"));
});

test("a growth render that changes any tracked surface manifest fails the publishing gate", t => {
  const dir = mkdtempSync(join(tmpdir(), "tidybyte-growth-gate-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const script = growth.jobs.render.steps.find(s => s.name === "Render and validate App Store growth creatives").run;
  const paths = SURFACES.map(({ id }) => `docs/growth/${id}/manifest.json`);
  const git = (...args) => {
    const result = spawnSync("git", args, { cwd: dir, encoding: "utf8" });
    assert.equal(result.status, 0, result.stderr);
  };
  git("init", "--quiet");
  for (const { id } of SURFACES) mkdirSync(join(dir, "docs/growth", id), { recursive: true });
  for (const path of paths) writeFileSync(join(dir, path), "original\n");
  git("add", "--", ...paths);
  const npm = join(dir, "npm");
  writeFileSync(npm, `#!/usr/bin/env node
    const fs = require("node:fs");
    if (process.argv[2] !== "run") process.exit(2);
    if (process.argv[3] === "growth") {
      for (const path of JSON.parse(process.env.RENDERED_CHANGES)) fs.writeFileSync(path, "updated\\n");
      fs.writeFileSync("docs/growth/rendered.png", "untracked");
    } else if (process.argv[3] !== "check:growth") process.exit(2);
  `);
  chmodSync(npm, 0o755);
  for (let mask = 0; mask < 2 ** paths.length; mask++) {
    git("restore", "--worktree", "--", ...paths);
    const changed = paths.filter((_, i) => mask & (1 << i));
    const run = spawnSync("bash", ["-e", "-o", "pipefail", "-c", script], { cwd: dir, encoding: "utf8",
      env: { ...process.env, PATH: dir + ":" + process.env.PATH, RENDERED_CHANGES: JSON.stringify(changed) } });
    assert.equal(run.status, changed.length ? 1 : 0, JSON.stringify({ changed, stderr: run.stderr }));
  }
});


test("changing any growth copy, renderer or font invalidates cached artwork", () => {
  const root = fileURLToPath(new URL("../..", import.meta.url));
  const inputs = new Set(RENDER_SOURCE_PATHS.map(path => relative(root, path)));
  for (const file of ["ios/Tidybyte/Resources/Localizable.xcstrings", "ios/Tidybyte/Resources/AppShortcuts.xcstrings",
    "ios/docs/appstore/listings.json", "ios/scripts/growth/build-assets.mjs", "ios/scripts/growth/manifest.mjs",
    "website/public/assets/fonts/fredoka-var-latin.woff2", "website/public/assets/fonts/fredoka-var-latin-ext.woff2"]) {
    assert.ok(inputs.has(file), file);
  }
});

test("screenshot --check requires every requested screen in every requested family", t => {
  const root = mkdtempSync(join(tmpdir(), "tidybyte-shots-"));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const script = join(root, "scripts/growth/shoot-screenshots.mjs");
  mkdirSync(join(root, "scripts/growth"), { recursive: true });
  copyFileSync(new URL("../../ios/scripts/growth/shoot-screenshots.mjs", import.meta.url), script);
  // The CLI reads real IHDR fields. Supply the decoder boundary with opaque, nonblank pixels
  // so failures here isolate directory/file completeness from the separate image-quality gate.
  const pngjs = join(root, "node_modules/pngjs");
  mkdirSync(pngjs, { recursive: true });
  writeFileSync(join(pngjs, "package.json"), JSON.stringify({ type: "module", exports: "./index.mjs" }));
  writeFileSync(join(pngjs, "index.mjs"), `
    export const PNG = { sync: { read(header) {
      const width = header.readUInt32BE(16), height = header.readUInt32BE(20);
      const data = Buffer.alloc(width * height * 4);
      data.fill(255, data.length / 2);
      return { width, height, data };
    } } };
  `);
  const names = ["01-swipe-home.png", "02-cleanup-tools.png"];
  const base = join(root, "docs/screenshots");
  for (const [flags, families] of [
    [[], [["iphone", 1206, 2622], ["ipad", 2064, 2752]]],
    [["--duo"], [["duo-outer", 1398, 2034], ["duo-inner", 2007, 2853]]],
  ]) {
    for (let mask = 0; mask < 16; ++mask) {
      rmSync(base, { recursive: true, force: true });
      for (const [i, [family, width, height]] of families.entries()) {
        for (const [j, file] of names.entries()) {
          if (!(mask & (1 << (i * 2 + j)))) continue;
          const header = Buffer.alloc(26);
          header.writeUInt32BE(width, 16);
          header.writeUInt32BE(height, 20);
          header[25] = 2;
          mkdirSync(join(base, family), { recursive: true });
          writeFileSync(join(base, family, file), header);
        }
      }
      const result = spawnSync(process.execPath, [script, "--check", "--screens", "swipe-home,cleanup-tools", ...flags],
        { encoding: "utf8", timeout: 10000 });
      assert.equal(result.status, mask === 15 ? 0 : 1, JSON.stringify({ flags, mask, stdout: result.stdout, stderr: result.stderr }));
    }
  }
});
