import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { copyFileSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, symlinkSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import test from "node:test";
import { fileURLToPath } from "node:url";
import { PNG } from "pngjs";

const runtime = "com.apple.CoreSimulator.SimRuntime.iOS-27-1";
const duoName = "Tidybyte Duo (App Store)";
const duoType = "com.apple.CoreSimulator.SimDeviceType.iPhone-Duo";
const outer = "00000000-0000-0000-0000-000000000001";
const inner = "00000000-0000-0000-0000-000000000003";
const decoy = "00000000-0000-0000-0000-000000000004";

function port(uuid, width, height) {
  return `Port:\n  Class: Display\n  UUID: ${uuid}\n  Default width: ${width}\n  Default height: ${height}\n`;
}

function captureCLI(t) {
  const dir = mkdtempSync(join(tmpdir(), "tidybyte-capture-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const trace = join(dir, "commands.json");
  const script = join(dir, "scripts/growth/shoot-screenshots.mjs");
  mkdirSync(dirname(script), { recursive: true });
  copyFileSync(new URL("./shoot-screenshots.mjs", import.meta.url), script);
  mkdirSync(join(dir, "node_modules"));
  const pngjs = dirname(fileURLToPath(import.meta.resolve("pngjs/package.json")));
  symlinkSync(pngjs, join(dir, "node_modules/pngjs"), "dir");
  return {
    dir,
    run(fixture, ...args) {
      const result = spawnSync(process.execPath, [
        "--import", new URL("./fixtures/screenshot-commands.mjs", import.meta.url).href,
        script, ...args,
      ], {
        env: { ...process.env, SCREENSHOT_FIXTURE: JSON.stringify({ runtime, trace, ...fixture }) },
        encoding: "utf8",
      });
      assert.ifError(result.error);
      return { ...result, commands: JSON.parse(readFileSync(trace, "utf8")) };
    },
  };
}

test("both Duo display families reuse a single simulator across device inventories", t => {
  const { run } = captureCLI(t);
  const candidates = [
    { udid: "unrelated", name: "iPad", deviceTypeIdentifier: "iPad" },
    { udid: "typed", name: "Existing Duo", deviceTypeIdentifier: duoType },
    { udid: "named", name: duoName, deviceTypeIdentifier: duoType },
  ];
  for (let mask = 0; mask < 8; mask++) {
    const devices = candidates.filter((_, i) => mask & (1 << i));
    const existing = devices.find(d => d.udid === "named") ?? devices.find(d => d.udid === "typed");
    const expectedID = existing?.udid ?? `created-${devices.length}`;
    // A size mismatch skips capture after resolution. Both families still
    // enumerate the UDID chosen by the normal, non-dry-run driver.
    const result = run({ devices, ports: port(decoy, 720, 480) }, "--duo");
    assert.equal(result.status, 1, result.stderr);
    assert.match(result.stderr, /2 family\/families could not resolve a display/);
    const creates = result.commands.filter(c => c[2] === "create");
    assert.deepEqual(creates, existing ? [] : [["xcrun", "simctl", "create", duoName, duoType, runtime]]);
    const enumerated = result.commands.filter(c => c[2] === "io" && c[4] === "enumerate").map(c => c[3]);
    assert.deepEqual(enumerated, [expectedID, expectedID], `device inventory ${mask}`);
  }
});

test("Duo probe identifies both panel selectors and the pose from captured pixels", t => {
  const { run, dir } = captureCLI(t);
  const devices = [{ udid: "duo", name: duoName, deviceTypeIdentifier: duoType, state: "Booted" }];
  const images = [0, 1].map(drawn => {
    const png = new PNG({ width: 2, height: 1 });
    png.data.set([0, 0, 0, 255, 255 * drawn, 255 * drawn, 255 * drawn, 255]);
    const path = join(dir, `panel-${drawn}.png`);
    writeFileSync(path, PNG.sync.write(png));
    return path;
  });
  for (const rotated of [false, true]) {
    const ports = rotated
      ? port(inner, 2853, 2007) + port(decoy, 720, 480) + port(outer, 2034, 1398)
      : port(outer, 1398, 2034) + port(decoy, 720, 480) + port(inner, 2007, 2853);
    for (const outerDrawn of [0, 1]) {
      for (const innerDrawn of [0, 1]) {
        const screenshots = { [`--display=${outer}`]: images[outerDrawn], [`--display=${inner}`]: images[innerDrawn] };
        const result = run({ devices, ports, screenshots }, "--probe", "duo");
        assert.equal(result.status, 0, result.stderr);
        const pose = [["UNKNOWN", "Open"], ["Closed", "UNKNOWN"]][outerDrawn][innerDrawn];
        assert.match(result.stdout, new RegExp(`current pose[^\\n]*\\n\\s*${pose}\\b`));
        assert.match(result.stdout, new RegExp(`duoOuter\\s+--display=${outer}`));
        assert.match(result.stdout, new RegExp(`duoInner\\s+--display=${inner}`));
        assert.deepEqual(result.commands.filter(c => c[4] === "screenshot").map(c => c[5]),
          [`--display=${outer}`, `--display=${inner}`]);
      }
    }
  }
});

test("a capture must succeed and write a fresh PNG for each requested screen", t => {
  const { dir, run } = captureCLI(t);
  const devices = [{ udid: "phone", name: "Tidybyte iPhone (App Store)", state: "Booted" }];
  const destination = join(dir, "docs/screenshots/iphone");
  mkdirSync(destination, { recursive: true });
  const image = join(dir, "image.png");
  const png = new PNG({ width: 1179, height: 2556 });
  png.data.fill(255, png.data.length / 2);
  writeFileSync(image, PNG.sync.write(png));

  // Simulate a process killed after simctl wrote the raw PNG, before the
  // driver verified it. A later request may fail or return zero with no file.
  for (const stale of [true, false]) {
    for (const outcome of ["success", "missing", "failed", "failed-with-file"]) {
      const raw = ".raw-cleanup-tools.png";
      const final = join(destination, "02-cleanup-tools.png");
      rmSync(final, { force: true });
      rmSync(join(destination, raw), { force: true });
      if (stale) copyFileSync(image, join(destination, raw));
      const writes = outcome === "success" || outcome === "failed-with-file";
      const screenshots = { ".raw-swipe-home.png": image, [raw]: writes ? image : null };
      const failed = outcome.startsWith("failed") ? [raw] : [];
      const result = run({ devices, screenshots, failed }, "--only", "iphone", "--screens", "swipe-home,cleanup-tools");
      const context = `${outcome}, stale=${stale}: ${result.stdout} ${result.stderr}`;
      assert.equal(result.status, outcome === "success" ? 0 : 1, context);
      assert.ok(existsSync(join(destination, "01-swipe-home.png")), context);
      assert.equal(existsSync(final), outcome === "success", context);
      assert.equal(existsSync(join(destination, raw)), false, context);
    }
  }
});
