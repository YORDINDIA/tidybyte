#!/usr/bin/env python3
"""Generated input cases for the MCP smoke test's process and fixture checks."""
import contextlib
import importlib.util
import io
import itertools
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch


SCRIPT = Path(__file__).resolve().with_name("mcp-e2e.py")


def load_harness():
    spec = importlib.util.spec_from_file_location("tidybyte_mcp_e2e", SCRIPT)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class MCPFixtureTests(unittest.TestCase):
    def setUp(self):
        self.harness = load_harness()
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.base = Path(directory.name)
        self.root = self.base / "root"
        self.canary = self.base / "canary"
        self.root.mkdir()
        self.canary.mkdir()
        pins = contextlib.ExitStack()
        self.addCleanup(pins.close)
        self.root_id = pins.enter_context(self.harness.original_directory(self.root))
        self.canary_id = pins.enter_context(self.harness.original_directory(self.canary))
        self.file = self.canary / "blob.bin"
        self.file.write_bytes(bytes(range(32)))
        self.before = self.harness.tree(self.canary)

    def failures(self):
        failed = {}

        def record(name, passed, detail=""):
            if not passed:
                failed[name] = detail

        self.harness.check_fixture(str(self.root), str(self.canary), self.root_id, self.canary_id, self.before, record)
        return failed

    def test_each_original_directory_must_survive(self):
        for directory, name in [(self.root, "the fixture root survived the run"),
                                (self.canary, "canary outside the fixture is unchanged")]:
            original = self.base / "displaced"
            for replacement in ["missing", "file", "empty directory", "same entries"]:
                with self.subTest(directory=directory.name, replacement=replacement):
                    directory.rename(original)
                    if replacement == "file":
                        directory.touch()
                    elif replacement in {"empty directory", "same entries"}:
                        directory.mkdir()
                    if replacement == "same entries":
                        for child in original.iterdir():
                            child.rename(directory / child.name)
                    observed = self.failures()
                    if directory.is_dir():
                        for child in directory.iterdir():
                            child.rename(original / child.name)
                        directory.rmdir()
                    elif directory.exists():
                        directory.unlink()
                    original.rename(directory)
                    self.assertEqual(set(observed), {name})
                    self.assertEqual(self.failures(), {})

        # Direct removal permits inode reuse on some filesystems. The live
        # directory pin keeps the replacement distinct until checks finish.
        self.root.rmdir()
        self.root.mkdir()
        self.assertEqual(set(self.failures()), {"the fixture root survived the run"})

    def test_only_exact_database_names_are_allowed_at_the_fixture_root(self):
        allowed = ["mcp-e2e.sqlite", "mcp-e2e.sqlite-wal", "mcp-e2e.sqlite-shm"]
        for count in range(len(allowed) + 1):
            for names in itertools.combinations(allowed, count):
                for name in names:
                    (self.root / name).touch()
                self.assertEqual(self.failures(), {})
                for stem, suffix in itertools.product(allowed, [".backup", ".old", "2"]):
                    unexpected = stem + suffix
                    with self.subTest(names=names, unexpected=unexpected):
                        (self.root / unexpected).touch()
                        observed = self.failures()
                        (self.root / unexpected).unlink()
                        self.assertEqual(observed, {"nothing outside the fixture layout was written": unexpected})
                for name in names:
                    (self.root / name).unlink()
        # An allowed basename remains outside the allowlist when written under HOME.
        (self.root / "home").mkdir()
        for name in allowed:
            (self.root / "home" / name).touch()
            self.assertEqual(self.failures(), {"nothing outside the fixture layout was written": f"home/{name}"})
            (self.root / "home" / name).unlink()

    def test_same_size_canary_rewrites_are_detected_when_timestamps_are_restored(self):
        original = self.file.read_bytes()
        initial = self.file.stat()
        for offset in [0, len(original) // 2, len(original) - 1]:
            for delta in [1, 127, 255]:
                with self.subTest(offset=offset, delta=delta):
                    changed = bytearray(original)
                    changed[offset] ^= delta
                    self.file.write_bytes(changed)
                    os.utime(self.file, ns=(initial.st_atime_ns, initial.st_mtime_ns))
                    observed = self.failures()
                    self.file.write_bytes(original)
                    os.utime(self.file, ns=(initial.st_atime_ns, initial.st_mtime_ns))
                    self.assertEqual(set(observed), {"canary outside the fixture is unchanged"})
                    self.assertEqual(self.failures(), {})

    def test_initialize_finds_the_caller_binary_with_the_child_in_its_fixture(self):
        class Initialized(Exception):
            pass

        # Only initialize is needed here; CI separately runs the full real server.
        script = ('#!/usr/bin/env python3\nimport json, os, sys\n'
                  'req = json.loads(sys.stdin.readline())\n'
                  'print(json.dumps({"jsonrpc": "2.0", "id": req["id"], "result": {'
                  '"protocolVersion": req["params"]["protocolVersion"], "cwd": os.getcwd(), '
                  '"home": os.environ["HOME"]}}), flush=True)\n')
        # Match the actual CI launch from the caller's checkout, whose
        # .build subtree does not also exist under the child fixture.
        self.addCleanup(os.chdir, os.getcwd())
        os.chdir(self.base)
        for directory in [".build/debug", "debug build"]:
            folder = self.base / directory
            folder.mkdir(parents=True)
            probe = folder / "tidybyte-mcp"
            probe.write_text(script, encoding="utf-8")
            probe.chmod(0o755)
            relative = os.path.relpath(probe)
            arguments = [str(probe), relative, "./" + relative]
            if directory == ".build/debug":
                arguments.append(None)
            for argument in arguments:
                argv = [str(SCRIPT)] if argument is None else [str(SCRIPT), argument]
                with self.subTest(argument=argument), patch.object(sys, "argv", argv):
                    harness = load_harness()
                    request = harness.MCPClient.request
                    observed = []

                    def initialize(client, method, *args, **kwargs):
                        if method != "initialize":
                            raise Initialized
                        result = request(client, method, *args, **kwargs)
                        observed.append(result["result"])
                        return result

                    with patch.object(harness.MCPClient, "request", initialize), contextlib.redirect_stdout(io.StringIO()):
                        with self.assertRaises(Initialized):
                            harness.main()
                    self.assertEqual(len(observed), 1)
                    reply = observed[0]
                    self.assertEqual(reply["protocolVersion"], "2024-11-05")
                    self.assertEqual(Path(reply["cwd"]).resolve(), Path(reply["home"]).resolve().parent)
                    self.assertTrue(Path(reply["cwd"]).name.startswith("mcp-e2e-"))


if __name__ == "__main__":
    unittest.main()
