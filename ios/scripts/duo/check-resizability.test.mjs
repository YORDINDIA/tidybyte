import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import test from "node:test";

const scanner = fileURLToPath(new URL("check-resizability.mjs", import.meta.url));

test("device geometry in Swift expressions and interpolations is reported at its line", t => {
  const dir = mkdtempSync(join(tmpdir(), "tidybyte-layout-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const expected = [];
  const contexts = [
    [expr => `let value = ${expr}`, true],
    [expr => `let label = "width: \\(${expr})"`, true],
    [expr => `let label = "width: \\(String(describing: ${expr}))"`, true],
    [expr => `let label = "${expr}"`, false],
    [expr => `// documentation for ${expr}`, false],
    [expr => `/* outer /* ${expr} */ outer */`, false],
    [expr => `let value = ${expr} // duo-guard:allow fixture`, false],
  ];
  const expressions = [
    ["UIScreen.main.bounds", "screen-main"], ["TestScreen.main.bounds", "screen-main"],
    ["UIDevice.current.orientation", "device-orientation"],
    ["UIDevice.current.userInterfaceIdiom", "device-idiom"],
    ["UIButton(type: .custom)", "uikit-button"],
  ];
  let serial = 0;
  for (const [expr, rule] of expressions) {
    for (const [wrap, banned] of contexts) {
      const file = `Fixture${serial++}.swift`;
      writeFileSync(join(dir, file), "typealias TestScreen = UIScreen\n" + wrap(expr) + "\n");
      if (banned) expected.push(`${file}:2 [${rule}]`);
    }
  }
  const result = spawnSync(process.execPath, [scanner, "--path", dir], { encoding: "utf8" });
  assert.equal(result.status, 1);
  const reported = [...result.stderr.matchAll(/(Fixture\d+\.swift):(\d+): \[([\w-]+)\]/g)]
    .map(([, file, line, rule]) => `${file}:${line} [${rule}]`);
  assert.deepEqual(reported.sort(), expected.sort());
  assert.doesNotMatch(result.stderr, /background layer/, "only the safe-area rule allows a background layer");
});
