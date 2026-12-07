"""Exercise optional and stale SwiftPM outputs using the installed Xcode compiler."""

import json
import plistlib
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

SCRIPTS = Path(__file__).resolve().parent


class CompilerTests(unittest.TestCase):
    def test_adding_and_removing_the_last_plural_replaces_every_locales_table(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            translations = root / "translations"
            translations.mkdir()
            for name in ["compile-catalog.sh", "render-catalog.py"]:
                shutil.copy(SCRIPTS / name, root / name)
            locales = {"en": ["one", "other"], "de": ["one", "other"]}
            (root / "plural-categories.json").write_text(json.dumps(locales))
            key = "%lld items"
            (root / "catalog-entries.json").write_text(json.dumps({"Core": {"Hello": {}, key: {}}}))
            german = {"strings": {"Hello": "Hallo"}, "plurals": {key: {"one": "%lld Element", "other": "%lld Elemente"}}}
            output = root / "output"
            for has_plural, translate_plural in [(False, False), (True, True), (True, False), (False, False)]:
                forms = {key: {"one": "%lld item", "other": key}} if has_plural else {}
                (translations / "_plural-keys.json").write_text(json.dumps(forms))
                source = german if translate_plural else {"strings": german["strings"]}
                (translations / "de.json").write_text(json.dumps(source))
                subprocess.run(["sh", root / "compile-catalog.sh", "Core", output], check=True)
                for language in locales:
                    tables = output / f"{language}.lproj"
                    self.assertTrue((tables / "Localizable.strings").is_file())
                    plural = plistlib.loads((tables / "Localizable.stringsdict").read_bytes())
                    self.assertEqual(key in plural, has_plural and (language == "en" or translate_plural))


if __name__ == "__main__":
    unittest.main()
