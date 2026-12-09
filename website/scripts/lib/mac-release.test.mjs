import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import test from "node:test";

import { MAC_SOURCE_URL, verifiedMacRelease } from "../../src/lib/mac-release.mjs";
import { findHtmlFiles } from "./html-files.mjs";

const json = (file) => JSON.parse(readFileSync(new URL(file, import.meta.url), "utf8"));
const built = (file) => readFileSync(new URL(`../../dist/${file}`, import.meta.url), "utf8");
const fixture = {
  version: "1.2.3", sha256: "a".repeat(64), verifiedOn: "2026-12-09",
  gatekeeper: true, cleanInstall: true, sparkle: true,
};
const assetPattern = /github\.com\/YORDINDIA\/tidybyte\/releases\/download\/mac-v[^\s"'<>]+\.dmg/i;

test("only a complete Direct release attestation exposes a download", () => {
  assert.equal(verifiedMacRelease({ release: null }), null);
  const release = verifiedMacRelease({ release: fixture });
  assert.equal(release.downloadUrl,
    "https://github.com/YORDINDIA/tidybyte/releases/download/mac-v1.2.3/Tidybyte-1.2.3.dmg");
  assert.equal(release.sha256, fixture.sha256);
  assert.throws(() => verifiedMacRelease({}), /verified Direct release/);
  for (const delta of [
    { version: "1.2/path" }, { sha256: "" }, { verifiedOn: "2026-02-30" },
    { gatekeeper: false }, { cleanInstall: undefined }, { sparkle: "true" },
  ]) {
    assert.throws(() => verifiedMacRelease({ release: { ...fixture, ...delta } }), /verified Direct release/);
  }
});

test("published site agrees on the current iPhone release and Mac availability", () => {
  const mac = verifiedMacRelease(json("../../src/data/mac-direct-release.json"));
  const ios = json("../../src/data/app-store-releases.json").releases[0];
  const changelog = built("changelog.html");
  const llms = built("llms.txt");
  assert.equal(changelog.match(/Latest iPhone release/g)?.length, 1);
  assert.ok(changelog.indexOf(`iPhone v${ios.version}`) >= 0);
  assert.ok(changelog.indexOf(`iPhone v${ios.version}`) < changelog.indexOf("Latest iPhone release"));
  assert.ok(llms.includes(`- Current version: ${ios.version} (released ${ios.date})`));
  for (const page of ["mac", "activity-monitor-alternative"]) {
    const html = built(`${page}.html`);
    const schema = [...html.matchAll(/<script\b[^>]*type="application\/ld\+json"[^>]*>(.*?)<\/script>/gs)]
      .map(([, body]) => JSON.parse(body))
      .find((item) => item["@type"] === "SoftwareApplication");
    assert.ok(schema, page);
    if (mac) {
      assert.equal(schema.downloadUrl, mac.downloadUrl);
      assert.equal(schema.softwareVersion, mac.version);
      assert.ok(html.includes(`href="${mac.downloadUrl}"`));
    } else {
      assert.equal(schema.downloadUrl, undefined);
      assert.equal(schema.softwareVersion, undefined);
      assert.ok(html.includes(MAC_SOURCE_URL));
      assert.ok(html.includes("The Mac app is not available to download yet."));
    }
  }
  assert.match(changelog, mac ? /Mac Direct v/ : /Mac &middot; Unreleased/);
  for (const path of ["llms.txt", "llms-full.txt", "mac.md", "activity-monitor-alternative.md"]) {
    const body = built(path);
    if (mac) assert.ok(body.includes(mac.downloadUrl), path);
    else {
      assert.doesNotMatch(body, assetPattern, path);
      assert.ok(body.includes("The Mac app is not available to download yet."), path);
    }
  }
  if (!mac) {
    const root = fileURLToPath(new URL("../../dist/", import.meta.url));
    for (const path of findHtmlFiles(root)) {
      const html = readFileSync(path, "utf8");
      assert.doesNotMatch(html, assetPattern, path);
      assert.doesNotMatch(html, />\s*Download for Mac\s*</i, path);
    }
  }
});
