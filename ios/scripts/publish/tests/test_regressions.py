"""Offline properties for App Store tooling. Run with python3 -m unittest discover -s scripts/publish/tests."""

import hashlib
import itertools
import json
import pathlib
import plistlib
import re
import shutil
import subprocess
import tempfile
import unittest

HERE = pathlib.Path(__file__).resolve().parent
IOS = HERE.parents[2]
NODE = shutil.which("node")
VERSION = re.search(r'MARKETING_VERSION:\s*"?(\d[\d.]*)', (IOS / "project.yml").read_text())[1]
BUILD_ID = "a1b2c3d4-e5f6-7890-1234-567890abcdef"
EDITABLE = ("PREPARE_FOR_SUBMISSION", "DEVELOPER_REJECTED", "REJECTED", "METADATA_REJECTED")


def run_cli(script, args, **scenario):
    with tempfile.TemporaryDirectory() as tmp:
        env = {
            "ASC_KEY_ID": "TEST", "ASC_ISSUER_ID": "TEST", "ASC_KEY_PATH": str(pathlib.Path(tmp) / "test.p8"),
            "STORE_SCENARIO": json.dumps(dict(version=VERSION, buildId=BUILD_ID, number="17", **scenario)),
        }
        return subprocess.run([NODE, "--import", str(HERE / "fake-store.mjs"), f"scripts/publish/{script}.mjs", *args],
                              cwd=IOS, env=env, capture_output=True, text=True, timeout=10)


class ReleaseRegressions(unittest.TestCase):
    def test_every_documented_publish_command_has_an_npm_entry_point(self):
        scripts = json.loads((IOS / "package.json").read_text())["scripts"]
        for source in ("README.md", "publish.mjs", "plan.mjs"):
            for name in set(re.findall(r"npm run (publish:[a-z-]+)", (HERE.parent / source).read_text())):
                with self.subTest(source=source, command=name):
                    self.assertIn(name, scripts)
        self.assertEqual(scripts["publish:prepare"], "node scripts/publish/publish.mjs prepare")

    def test_export_options_keep_the_project_build_number_and_export_locally(self):
        # 52692ed, e4a3538. Check the actual configuration named by the archive command.
        command = json.loads((IOS / "package.json").read_text())["scripts"]["archive"]
        options = re.findall(r"-exportOptionsPlist\s+([^\s]+)", command)
        self.assertTrue(options)
        for name in options:
            with self.subTest(plist=name):
                config = plistlib.loads((IOS / name.strip('"')).read_bytes())
                self.assertIs(config["manageAppVersionAndBuildNumber"], False)
                self.assertEqual(config["destination"], "export")

    def test_submit_orders_relationships_for_every_draft_state_and_build_reference(self):
        # ee61a5e and 962e635. Assert actual CLI writes in order, including decoded API bodies.
        for state, draft, build in itertools.product(EDITABLE, (False, True), ("17", BUILD_ID, "unknown")):
            with self.subTest(state=state, draft=draft, build=build):
                run = run_cli("publish", ["submit", "--yes", f"--build={build}"], state=state, draft=draft)
                writes = [json.loads(line[6:]) for line in run.stdout.splitlines() if line.startswith("WRITE ")]
                if build == "unknown":
                    self.assertNotEqual(run.returncode, 0)
                    self.assertIn('No build "unknown"', run.stderr)
                    self.assertEqual(writes, [])
                    continue
                self.assertEqual(run.returncode, 0, run.stderr)
                submission_id = "draft" if draft else "new"
                expected = [["PATCH", "/v1/appStoreVersions/version/relationships/build"]]
                if not draft:
                    expected.append(["POST", "/v1/reviewSubmissions"])
                expected.extend([["POST", "/v1/reviewSubmissionItems"], ["PATCH", f"/v1/reviewSubmissions/{submission_id}"]])
                self.assertEqual([write[:2] for write in writes], expected)
                self.assertEqual(writes[0][2], {"type": "builds", "id": BUILD_ID})
                relationships = writes[-2][2]["relationships"]
                self.assertEqual(relationships["reviewSubmission"]["data"]["id"], submission_id)
                self.assertEqual(relationships["appStoreVersion"]["data"]["id"], "version")
                self.assertIs(writes[-1][2]["attributes"]["submitted"], True)

    def test_listing_scaffold_preserves_every_subset_of_translated_fields(self):
        # e4a3538, 8c29d2b. Generate into a temporary listing with independently identifiable values.
        shipped = json.loads((IOS / "docs/appstore/listings.json").read_text())
        locales = [key for key in shipped if key != "en" and not key.startswith("_")]
        fields = ("subtitle", "promotionalText", "description", "keywords", "whatsNew")
        with tempfile.TemporaryDirectory() as tmp:
            path = pathlib.Path(tmp) / "listings.json"
            command = [NODE, "scripts/localization/make-listings.mjs", "--out", str(path)]
            for mask in range(1 << len(fields)):
                generated = {locale: {field: f"{locale}/{field} ✓" for i, field in enumerate(fields)
                                      if mask & (1 << i)} for locale in locales}
                generated["unrecognized"] = {"description": "preserve this record"}
                path.write_text(json.dumps(generated))
                subprocess.run(command, cwd=IOS, capture_output=True, check=True)
                result = json.loads(path.read_text())
                self.assertEqual(result["unrecognized"], generated["unrecognized"])
                for locale in locales:
                    for field in fields:
                        self.assertEqual(result[locale][field], generated[locale].get(field, ""))
                for field in ("subtitle", "name"):
                    self.assertEqual(result["en"][field], shipped["en"][field])
            path.write_text("{truncated")
            run = subprocess.run(command, cwd=IOS, capture_output=True)
            self.assertNotEqual(run.returncode, 0)
            self.assertEqual(path.read_text(), "{truncated")

    def test_store_validator_detects_missing_locales_and_invalid_keywords(self):
        # e4a3538: removing a language used to remove it from the denominator.
        shipped = json.loads((IOS / "docs/appstore/listings.json").read_text())
        locales = [code for code in shipped if not code.startswith("_")]
        with tempfile.TemporaryDirectory() as tmp:
            root = pathlib.Path(tmp)
            scripts = root / "scripts/localization"
            scripts.mkdir(parents=True)
            for name in ("check-listings.mjs", "plural-categories.mjs"):
                shutil.copy(IOS / "scripts/localization" / name, scripts)
            listing = root / "docs/appstore/listings.json"
            listing.parent.mkdir(parents=True)
            def check(data):
                listing.write_text(json.dumps(data))
                return subprocess.run([NODE, str(scripts / "check-listings.mjs"), "--strict"],
                                      cwd=root, capture_output=True, text=True)
            self.assertEqual(check(shipped).returncode, 0)
            for code in locales:
                with self.subTest(missing=code):
                    run = check({k: v for k, v in shipped.items() if k != code})
                    self.assertNotEqual(run.returncode, 0)
                    self.assertIn(f"missing:    {code}", run.stderr)
            self.assertIn("unexpected: unknown", check(dict(shipped, unknown=shipped["en"])).stderr)
            for code, word in [("en", "storage"), ("gu", "ગુજરાતી"), ("ml", "മലയാളം")]:
                for keywords in ("one, two", "same,same", word):
                    with self.subTest(locale=code, keywords=keywords):
                        data = dict(shipped, **{code: dict(shipped[code], subtitle=word, keywords=keywords)})
                        run = check(data)
                        self.assertNotEqual(run.returncode, 0)
                        self.assertIn(f"{code}.keywords", run.stderr)

    def test_duo_group_mapping_accepts_only_complete_splits(self):
        # 4d6665c. Import once per environment because the plan reads group IDs at module load.
        module = """
            import { loadPlan } from './scripts/publish/plan.mjs';
            import { basename, dirname } from 'node:path';
            function groups(duo) {
                return Object.fromEntries(loadPlan({ duo }).flatMap(item => {
                    const name = basename(dirname(item.file));
                    return name.startsWith('duo-') ? [[name, item.groupId]] : [];
                }));
            }
            console.log(JSON.stringify([groups(false), groups(true)]));
        """
        for single, outer, inner in itertools.product(("", "CUSTOM"), ("", "OUTER"), ("", "INNER")):
            with self.subTest(single=single, outer=outer, inner=inner):
                run = subprocess.run([NODE, "--input-type=module", "-e", module], cwd=IOS, capture_output=True,
                                     text=True, timeout=10, env={"TIDYBYTE_DUO_GROUP_ID": single,
                                     "TIDYBYTE_DUO_OUTER_GROUP_ID": outer, "TIDYBYTE_DUO_INNER_GROUP_ID": inner})
                if bool(outer) != bool(inner):
                    self.assertNotEqual(run.returncode, 0)
                    self.assertIn("only one is set", run.stderr)
                else:
                    self.assertEqual(run.returncode, 0, run.stderr)
                    default = single or "IPHONE_DUO_PROFILE"
                    self.assertEqual(json.loads(run.stdout), [{}, {"duo-outer": outer or default,
                                                                   "duo-inner": inner or default}])

    def test_gallery_order_uses_each_pages_included_images_and_separates_groups(self):
        # e4a3538. Both captures have identical names and different content.
        outer, inner = [next((IOS / "docs/screenshots" / d).glob("01-*.png")) for d in ("duo-outer", "duo-inner")]
        self.assertEqual(outer.name, inner.name)
        url = "https://api.appstoreconnect.apple.com/v1/appStoreVersionLocalizations/locale/placements?page=1"
        assets = [("outer", outer, "screenshot", "Duo"), ("inner", inner, "screenshot", "Duo"),
                  ("unknown", None, "screenshot", "Duo"), ("single-type", None, "other", "Duo"),
                  ("single-group", None, "screenshot", "other")]
        for ordered in itertools.permutations(assets[:3]):
            for boundary in (1, 3):
                sequence = ordered + tuple(assets[3:])
                pages = [{"data": [], "included": [], "links": {"next": url}}, {"data": [], "included": []}]
                for index, (name, file, kind, group) in enumerate(sequence):
                    page = pages[int(index >= boundary)]
                    page["data"].append({"id": name, "relationships": {"image": {"data": {"id": name}}},
                                         "attributes": {"placementType": kind, "placementGroup": group}})
                    attrs = ({"fileName": file.name, "referenceName": hashlib.sha256(file.read_bytes()).hexdigest()}
                             if file else {"fileName": "unplanned.png"})
                    page["included"].append({"type": "appAssetLibraryImages", "id": name, "attributes": attrs})
                with self.subTest(order=[row[0] for row in sequence], boundary=boundary):
                    run = run_cli("publish", ["order", "--duo"], state="PREPARE_FOR_SUBMISSION", pages=pages)
                    self.assertEqual(run.returncode, 0, run.stderr)
                    writes = [json.loads(line[6:]) for line in run.stdout.splitlines() if line.startswith("WRITE ")]
                    self.assertEqual(len(writes), 1)
                    method, path, data = writes[0]
                    self.assertEqual((method, path), ("POST", "/v1/appAssetLibraryPlacementOrderingRequests"))
                    self.assertEqual(data["attributes"]["placementGroup"], "Duo")
                    placements = data["relationships"]["orderedPlacements"]["data"]
                    self.assertEqual([p["id"] for p in placements], ["outer", "inner", "unknown"])

    def test_verify_reaches_the_group_catalog_for_empty_and_populated_event_lists(self):
        # 4d6665c. The store stub rejects the invalid field that broke verify.
        for count in range(4):
            with self.subTest(count=count):
                events = [{"id": str(i), "attributes": {"referenceName": f"event-{i}", "eventState": "DRAFT"}}
                          for i in range(count)]
                types = [{"placementTypeId": name, "specMappings": [
                    {"placementGroupId": f"{name}-{i}"} for i in range(count)]}
                    for name in ("APP_SCREENSHOT", "EVENT_DETAILS_PAGE_ASSET", "APP_STORE_SEARCH_RESULTS_ASSET")]
                run = run_cli("verify", [], state="PREPARE_FOR_SUBMISSION", events=events, types=types)
                self.assertEqual(run.returncode, 0, run.stderr)
                self.assertIn("fixture-group", run.stdout)
                self.assertFalse(any(line.startswith("WRITE ") for line in run.stdout.splitlines()))
                for entry in types:
                    groups = ", ".join(m["placementGroupId"] for m in entry["specMappings"]) or "(none listed)"
                    self.assertIn(f'{entry["placementTypeId"]}  accepts=\n      groups: {groups}', run.stdout)
                for event in events:
                    self.assertIn(event["attributes"]["referenceName"], run.stdout)


if __name__ == "__main__":
    unittest.main()
