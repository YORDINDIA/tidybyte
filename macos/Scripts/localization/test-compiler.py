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
    def test_requested_region_tables_keep_local_copy_and_full_coverage(self):
        locales = {"en-AU", "en-CA", "en-GB", "fr-CA"}
        catalogues = [
            json.loads(subprocess.check_output([sys.executable, SCRIPTS / "render-catalog.py", target, "-"]))
            for target in ("MacOSCleanerCore", "MacOSCleanerAppKit", "InfoPlist")
        ]
        for catalogue in catalogues:
            for key, entry in catalogue["strings"].items():
                for locale in locales:
                    translated = entry["localizations"][locale]
                    units = (
                        translated["variations"]["plural"].values()
                        if "variations" in translated else [translated]
                    )
                    for item in units:
                        message = f"{locale}: {key}"
                        self.assertEqual(item["stringUnit"]["state"], "translated", message)
                        self.assertTrue(item["stringUnit"]["value"], message)
        app = catalogues[1]["strings"]
        def label(key, locale):
            return app[key]["localizations"][locale]["stringUnit"]["value"]

        self.assertEqual(label("Empty Trash", "en-AU"), "Empty Bin")
        self.assertEqual(label("Empty Trash", "en-GB"), "Empty Bin")
        self.assertEqual(label("Empty Trash", "en-CA"), "Empty Trash")
        self.assertEqual(label("Colorblind-friendly chart colors", "en-CA"), "Colour-blind-friendly chart colours")
        self.assertEqual(label("Upload", "fr-CA"), "Téléversement")
        self.assertEqual(label("Cancel", "fr-CA"), label("Cancel", "fr"))
        self.assertEqual(label("Permanently Remove", "fr-CA"), "Supprimer définitivement")
        self.assertEqual(label("Sent to Recently Deleted", "fr-CA"), "Placé dans « Suppressions récentes »")
        self.assertIn("Suppressions récentes", catalogues[2]["strings"]["NSPhotoLibraryUsageDescription"]
                      ["localizations"]["fr-CA"]["stringUnit"]["value"])

    def test_literal_overrides_missing_languages_and_imports(self):
        with tempfile.TemporaryDirectory() as temp:
            scripts = Path(temp) / "macos/Scripts/localization"
            translations = scripts / "translations"
            translations.mkdir(parents=True)
            for name in ["render-catalog.py", "build-catalog.mjs", "plural-categories.mjs", "format-placeholders.mjs"]:
                shutil.copy(SCRIPTS / name, scripts / name)
            finding = "Review this folder."
            formatted = "%@ contains %lld records."
            monitor_key = "Process history"
            review_key = "Restore item"
            keys = ["GPU 1", "Kqueue", "Ordinary English", finding, formatted, monitor_key, review_key]
            findings = translations / "_scan-findings.json"
            findings.write_text(json.dumps({finding: {"de": "Original", "fr": "Avis"}}))
            cleanup = translations / "_media-cleanup.json"
            cleanup.write_text(json.dumps({formatted: {"de": "%lld aus %@"}}))
            (translations / "_monitor.json").write_text(json.dumps({monitor_key: {"de": "Prozessverlauf"}}))
            (translations / "_review.json").write_text(json.dumps({review_key: {"de": "Element wiederherstellen"}}))
            (translations / "_release-safety.json").write_text("{}")
            target = "MacOSCleanerCore"
            entries = {target: dict.fromkeys(keys, {}), "MacOSCleanerAppKit": {}, "literalKeys": keys[:2]}
            entries["entryTemplates"] = {"hardware": {"extractionState": "manual", "generatesSymbol": False}}
            entries[target]["GPU 1"] = "hardware"
            (scripts / "catalog-entries.json").write_text(json.dumps(entries))
            (scripts / "plural-categories.json").write_text(json.dumps(dict.fromkeys(["en", "de", "fr"], ["other"])))
            (scripts / "strings.found.json").write_text(json.dumps({"coreKeys": keys, "appKitKeys": []}))
            (translations / "_plural-keys.json").write_text("{}")
            german = translations / "de.json"
            german.write_text(json.dumps({"strings": {"Kqueue": "Mac override", finding: "Local override"}}))
            ios = Path(temp) / "ios/scripts/localization/translations"
            ios.mkdir(parents=True)
            (ios / "de.json").write_text(json.dumps({"strings": dict(zip(keys, ["iOS GPU", "iOS Kqueue", "Deutsch", "Ignored", "Ignored", "iOS process history", "iOS restore"]))}))

            catalog = json.loads(subprocess.check_output([sys.executable, scripts / "render-catalog.py", target, "-"]))
            gpu = catalog["strings"]["GPU 1"]
            self.assertEqual({k: v for k, v in gpu.items() if k != "localizations"}, entries["entryTemplates"]["hardware"])
            for key, value, state in zip(keys, ["GPU 1", "Mac override", keys[2]], ["translated", "translated", "needs_review"]):
                units = catalog["strings"][key]["localizations"]
                self.assertEqual(units["de"]["stringUnit"], {"state": state, "value": value})
                self.assertEqual(units["fr"]["stringUnit"], {"state": "needs_review", "value": key})

            self.assertEqual(catalog["strings"][finding]["localizations"]["de"]["stringUnit"]["value"], "Local override")
            self.assertEqual(catalog["strings"][finding]["localizations"]["fr"]["stringUnit"]["value"], "Avis")
            self.assertEqual(catalog["strings"][formatted]["localizations"]["fr"]["stringUnit"]["state"], "needs_review")
            self.assertEqual(catalog["strings"][monitor_key]["localizations"]["de"]["stringUnit"]["value"], "Prozessverlauf")

            self.assertEqual(catalog["strings"][review_key]["localizations"]["de"]["stringUnit"]["value"], "Element wiederherstellen")

            def refresh():
                subprocess.run(["node", scripts / "build-catalog.mjs"], check=True, stdout=subprocess.DEVNULL)

            refresh()
            first = german.read_bytes()
            self.assertEqual(json.loads(first)["strings"], {
                "Kqueue": "Mac override", "Ordinary English": "Deutsch", finding: "Local override",
            })
            normalized = cleanup.read_bytes()
            self.assertEqual(json.loads(normalized)[formatted]["de"], "%2$lld aus %1$@")
            refresh()
            self.assertEqual(german.read_bytes(), first)
            self.assertEqual(cleanup.read_bytes(), normalized)

            cleanup.write_text(json.dumps({finding: {"fr": "Conflicting definition"}}))
            for command in [[sys.executable, scripts / "render-catalog.py", target, "-"],
                            ["node", scripts / "build-catalog.mjs"]]:
                result = subprocess.run(command, capture_output=True, text=True)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn(f"Repeated translation key in {cleanup.name}: {finding}", result.stderr)

    def test_permission_approvals_follow_the_english_and_remain_available_to_both_targets(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "macos"
            scripts = root / "Scripts/localization"
            translations = scripts / "translations"
            translations.mkdir(parents=True)
            for name in ["render-catalog.py", "build-catalog.mjs", "plural-categories.mjs", "format-placeholders.mjs"]:
                shutil.copy(SCRIPTS / name, scripts / name)
            (translations / "_scan-findings.json").write_text("{}")
            (translations / "_media-cleanup.json").write_text("{}")
            (translations / "_monitor.json").write_text("{}")
            (translations / "_review.json").write_text("{}")
            (translations / "_release-safety.json").write_text("{}")
            locales = ["en", "de", "fr", "hi", "es"]
            english = "Review local photos."
            key = "NSPhotoLibraryUsageDescription"
            targets = ["MacOSCleanerCore", "MacOSCleanerAppKit"]
            (scripts / "catalog-entries.json").write_text(json.dumps({target: {english: {}} for target in targets}))
            (scripts / "plural-categories.json").write_text(json.dumps(dict.fromkeys(locales, ["other"])))
            (translations / "_plural-keys.json").write_text("{}")
            (translations / "de.json").write_text(json.dumps({"strings": {english: "Override"}}))
            ios = Path(temp) / "ios/scripts/localization/translations"
            ios.mkdir(parents=True)
            (ios / "es.json").write_text(json.dumps({"strings": {english: "Seeded"}}))
            export = root / "Configuration/InfoPlist.xcstrings"
            export.parent.mkdir()
            units = {lang: {"stringUnit": {"state": "translated", "value": lang}} for lang in locales}
            units["en"]["stringUnit"]["value"] = english
            units["hi"]["stringUnit"]["state"] = "needs_review"
            export.write_text(json.dumps({"strings": {key: {"comment": "Translator note", "localizations": units}}}))

            def refresh(prompt):
                found = {"coreKeys": [english], "appKitKeys": [english], "infoPlist": [{"key": key, "english": prompt}]}
                (scripts / "strings.found.json").write_text(json.dumps(found))
                subprocess.run(["node", scripts / "build-catalog.mjs"], check=True, stdout=subprocess.DEVNULL)
                return export.read_bytes()

            def render(target):
                return json.loads(subprocess.check_output([sys.executable, scripts / "render-catalog.py", target, "-"]))["strings"]

            first = refresh(english)
            info = json.loads(first)["strings"]
            self.assertEqual(info[key]["comment"], "Translator note")
            for lang, state, value in [("de", "translated", "Override"), ("es", "translated", "Seeded"),
                                       ("fr", "translated", "fr"), ("hi", "needs_review", english)]:
                self.assertEqual(info[key]["localizations"][lang]["stringUnit"], {"state": state, "value": value})
            export.unlink()
            self.assertEqual(render("InfoPlist"), info)
            self.assertEqual(refresh(english), first)

            german = translations / "de.json"
            source = json.loads(german.read_text())
            source["strings"][english] = "New override"
            german.write_text(json.dumps(source))
            for target, lookup in [("InfoPlist", key)] + [(target, english) for target in targets]:
                self.assertEqual(render(target)[lookup]["localizations"]["de"]["stringUnit"]["value"], "New override")
            refresh(english)
            for target in targets:
                self.assertEqual(render(target)[english]["localizations"]["de"]["stringUnit"]["value"], "New override")

            changed = "Review selected files."
            updated = json.loads(refresh(changed))["strings"][key]["localizations"]
            for lang in locales[1:]:
                self.assertEqual(updated[lang]["stringUnit"], {"state": "needs_review", "value": changed})
            self.assertEqual(json.loads(german.read_text())["strings"][english], "New override")

    def test_adding_and_removing_the_last_plural_replaces_every_locales_table(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            translations = root / "translations"
            translations.mkdir()
            (translations / "_scan-findings.json").write_text("{}")
            (translations / "_media-cleanup.json").write_text("{}")
            (translations / "_monitor.json").write_text("{}")
            (translations / "_review.json").write_text("{}")
            (translations / "_release-safety.json").write_text("{}")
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
