"""Portable checks for Direct release gating; never build, sign or contact Apple."""

import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


SCRIPTS = Path(__file__).resolve().parent
VARS = (
    "SIGNING_IDENTITY", "INSTALLER_IDENTITY", "NOTARY_PROFILE", "SPARKLE_PUBLIC_KEY",
    "SPARKLE_PRIVATE_KEY_FILE", "SPARKLE_FEED_URL", "NO_SPARKLE", "SKIP_NOTARIZE",
    "BUILD_NUMBER",
)


class ReleasePreflightTests(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root = Path(temp.name)
        scripts = root / "Scripts"
        scripts.mkdir()
        self.script = scripts / "package-release.sh"
        shutil.copyfile(SCRIPTS / self.script.name, self.script)
        self.stub = scripts / "build-app.sh"
        self.stub.write_text("#!/bin/bash\necho UNEXPECTED_BUILD >&2\nexit 99\n")
        self.stub.chmod(0o755)
        self.fake_key = root / "test.key"
        self.fake_key.write_text("synthetic fixture, not an Ed25519 key")
        self.production = {
            "SIGNING_IDENTITY": "Developer ID Application: Test Only (TEAMID)",
            "NOTARY_PROFILE": "test-notary",
            "SPARKLE_PUBLIC_KEY": "test-public-value",
            "SPARKLE_PRIVATE_KEY_FILE": str(self.fake_key),
            "BUILD_NUMBER": "42",
        }

    def run_script(self, args, **values):
        env = {key: value for key, value in os.environ.items() if key not in VARS}
        result = subprocess.run(
            ["/bin/bash", str(self.script), *args], env={**env, **values},
            capture_output=True, text=True, timeout=10, check=False,
        )
        self.assertNotIn("UNEXPECTED_BUILD", result.stderr)
        return result

    def test_release_preflight_accepts_inputs_but_does_not_verify_credentials(self):
        result = self.run_script(["direct", "--preflight-only"], **self.production)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("not yet verified", result.stdout)
        self.assertNotIn(str(self.fake_key), result.stdout + result.stderr)

    def test_faults_stop_before_build(self):
        changes = [
            ({"NOTARY_PROFILE": ""}, "NOTARY_PROFILE"),
            ({"SPARKLE_PUBLIC_KEY": ""}, "SPARKLE_PUBLIC_KEY"),
            ({"SPARKLE_PRIVATE_KEY_FILE": ""}, "SPARKLE_PRIVATE_KEY_FILE"),
            ({"SPARKLE_PRIVATE_KEY_FILE": str(self.fake_key.parent)}, "nonempty file"),
            ({"SPARKLE_PRIVATE_KEY_FILE": str(self.fake_key) + ".missing"}, "nonempty file"),
            ({"BUILD_NUMBER": "01"}, "positive integer"),
            ({"BUILD_NUMBER": "0"}, "positive integer"),
            ({"BUILD_NUMBER": "123.4"}, "positive integer"),
            ({"SKIP_NOTARIZE": "1"}, "requires Developer ID"),
            ({"NO_SPARKLE": "1"}, "requires Developer ID"),
            ({"SIGNING_IDENTITY": "-"}, "requires Developer ID"),
            ({"SIGNING_IDENTITY": "-", "NO_SPARKLE": "1"}, "requires Developer ID"),
            ({"SIGNING_IDENTITY": "-", "SKIP_NOTARIZE": "1"}, "requires Developer ID"),
        ]
        for overlay, expected in changes:
            with self.subTest(overlay=overlay):
                result = self.run_script(["direct"], **(self.production | overlay))
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(expected, result.stderr)

    def test_local_smoke_must_be_explicit_including_the_literal_values(self):
        smoke = {"SIGNING_IDENTITY": "-", "NO_SPARKLE": "1", "SKIP_NOTARIZE": "1"}
        result = self.run_script(["direct", "--preflight-only"], **smoke)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("not for publication", result.stdout)
        result = self.run_script(["direct"], **(smoke | {"NO_SPARKLE": "0"}))
        self.assertNotEqual(result.returncode, 0)

    def test_local_smoke_does_not_embed_an_inherited_public_key(self):
        # Exercise the exact shell stanza that prepares the plist without a Mac build.
        script = (SCRIPTS / "build-app.sh").read_text()
        stanza = script.split("# Update feed and signing key come from the release environment.", 1)[1]
        stanza = stanza.split("# Create Info.plist", 1)[0]
        result = subprocess.run(
            ["/bin/bash", "-eu", "-c", stanza + '\nprintf "%s" "$SPARKLE_KEYS"'],
            env={"PATH": os.environ["PATH"], "CHANNEL": "direct", "NO_SPARKLE": "1",
                 "SPARKLE_PUBLIC_KEY": "test-public-value"},
            capture_output=True, text=True, timeout=10, check=False,
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout, "")

    def test_app_store_keeps_its_separate_inputs(self):
        result = self.run_script(
            ["app-store", "--preflight-only"],
            SIGNING_IDENTITY="Apple Distribution: Test", INSTALLER_IDENTITY="Test Installer",
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        result = self.run_script(["app-store"], SIGNING_IDENTITY="Apple Distribution: Test")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("INSTALLER_IDENTITY", result.stderr)

    def test_unknown_arguments_fail_before_build(self):
        result = self.run_script(["direct", "--unknown"], **self.production)
        self.assertEqual(result.returncode, 2)
        self.assertIn("Usage:", result.stderr)


if __name__ == "__main__":
    unittest.main()
