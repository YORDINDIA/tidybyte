import { test } from "node:test";
import assert from "node:assert/strict";
import { copyFileSync, mkdtempSync, mkdirSync, writeFileSync, rmSync } from "node:fs";
import { spawnSync } from "node:child_process";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { findHtmlFiles } from "./html-files.mjs";

test("finds HTML at every depth and ignores other files", () => {
  const root = mkdtempSync(join(tmpdir(), "tidybyte-html-"));
  try {
    mkdirSync(join(root, "nested", "deeper"), { recursive: true });
    for (const name of ["index.html", "nested/page.html", "nested/deeper/index.html", "nested/readme.txt"]) {
      writeFileSync(join(root, name), "");
    }
    assert.deepEqual(findHtmlFiles(root), ["index.html", "nested/deeper/index.html", "nested/page.html"].map((name) => join(root, name)));
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
});

test("asset validation reports a missing build and recovers with or without a blog directory", (t) => {
  const root = mkdtempSync(join(tmpdir(), "tidybyte-fresh-"));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const scripts = join(root, "scripts");
  mkdirSync(join(scripts, "lib"), { recursive: true });
  const cli = join(scripts, "hash-assets.mjs");
  copyFileSync(new URL("../hash-assets.mjs", import.meta.url), cli);
  copyFileSync(new URL("./html-files.mjs", import.meta.url), join(scripts, "lib", "html-files.mjs"));

  const run = (cwd, ...args) => spawnSync(process.execPath, [cli, ...args], { cwd, encoding: "utf8" });
  for (const cwd of [root, scripts]) {
    for (const args of [["--check"], []]) {
      const { status, stderr } = run(cwd, ...args);
      assert.equal(status, 1);
      assert.match(stderr, /dist.*npm run build/i);
      assert.doesNotMatch(stderr, /ENOENT|^\s+at /m);
    }
  }

  const dist = join(root, "dist");
  mkdirSync(dist);
  writeFileSync(join(dist, "index.html"), "<h1>Home</h1>");
  for (const withBlog of [false, true]) {
    if (withBlog) {
      mkdirSync(join(dist, "blog"));
      writeFileSync(join(dist, "blog", "article.html"), "<h1>Article</h1>");
    }
    for (const cwd of [root, scripts]) {
      const { status, stdout, stderr } = run(cwd, "--check");
      assert.equal(status, 0, stderr);
      assert.ok(stdout.includes(`--check OK (${withBlog ? 2 : 1} pages)`), stdout);
    }
  }
});
