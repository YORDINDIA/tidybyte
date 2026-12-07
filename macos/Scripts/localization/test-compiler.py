"""Exercise optional and stale SwiftPM outputs using the installed Xcode compiler."""

import json
import plistlib
import shutil
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPTS = Path(__file__).resolve().parent


class CompilerTests(unittest.TestCase):
    def test_literal_overrides_missing_languages_and_imports(self):
        with tempfile.TemporaryDirectory() as temp:
            scripts = Path(temp) / "macos/Scripts/localization"
            translations = scripts / "translations"
            translations.mkdir(parents=True)
            for name in ["render-catalog.py", "build-catalog.mjs", "plural-categories.mjs", "format-placeholders.mjs"]:
                shutil.copy(SCRIPTS / name, scripts / name)
            keys = ["GPU 1", "Kqueue", "Ordinary English"]
            target = "MacOSCleanerCore"
            entries = {target: dict.fromkeys(keys, {}), "MacOSCleanerAppKit": {}, "literalKeys": keys[:2]}
            entries["entryTemplates"] = {"hardware": {"extractionState": "manual", "generatesSymbol": False}}
            entries[target]["GPU 1"] = "hardware"
            (scripts / "catalog-entries.json").write_text(json.dumps(entries))
            (scripts / "plural-categories.json").write_text(json.dumps(dict.fromkeys(["en", "de", "fr"], ["other"])))
            (scripts / "strings.found.json").write_text(json.dumps({"coreKeys": keys, "appKitKeys": []}))
            (translations / "_plural-keys.json").write_text("{}")
            german = translations / "de.json"
            german.write_text(json.dumps({"strings": {"Kqueue": "Mac override"}}))
            ios = Path(temp) / "ios/scripts/localization/translations"
            ios.mkdir(parents=True)
            (ios / "de.json").write_text(json.dumps({"strings": dict(zip(keys, ["iOS GPU", "iOS Kqueue", "Deutsch"]))}))

            catalog = json.loads(subprocess.check_output([sys.executable, scripts / "render-catalog.py", target, "-"]))
            gpu = catalog["strings"]["GPU 1"]
            self.assertEqual({k: v for k, v in gpu.items() if k != "localizations"}, entries["entryTemplates"]["hardware"])
            for key, value, state in zip(keys, ["GPU 1", "Mac override", keys[2]], ["translated", "translated", "needs_review"]):
                units = catalog["strings"][key]["localizations"]
                self.assertEqual(units["de"]["stringUnit"], {"state": state, "value": value})
                self.assertEqual(units["fr"]["stringUnit"], {"state": "needs_review", "value": key})

            def refresh():
                subprocess.run(["node", scripts / "build-catalog.mjs"], check=True, stdout=subprocess.DEVNULL)

            refresh()
            first = german.read_bytes()
            self.assertEqual(json.loads(first)["strings"], {"Kqueue": "Mac override", "Ordinary English": "Deutsch"})
            refresh()
            self.assertEqual(german.read_bytes(), first)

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
