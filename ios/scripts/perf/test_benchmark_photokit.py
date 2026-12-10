"""Run with python3 -m unittest discover -s scripts/perf from ios/."""
import importlib.util
import itertools
from pathlib import Path
import plistlib
import tempfile
import unittest


spec = importlib.util.spec_from_file_location("photokit_benchmark", Path(__file__).with_name("benchmark-photokit.py"))
benchmark = importlib.util.module_from_spec(spec)
spec.loader.exec_module(benchmark)


class CheckpointTests(unittest.TestCase):
    def test_only_observed_invalidations_explain_missing_resources(self):
        ids = {"a", "b", "c"}
        subsets = [set(s) for n in range(len(ids) + 1) for s in itertools.combinations(ids, n)]
        with tempfile.TemporaryDirectory() as directory:
            cache = Path(directory) / "ResourceCache.plist"
            for absent, memory, invalidated in itertools.product(subsets, repeat=3):
                saved = sorted(ids - absent)
                # Extra and duplicate IDs can make a broken checkpoint look full.
                items = [{"id": key} for key in saved + ["extra", "extra"]]
                cache.write_bytes(plistlib.dumps({"items": items}, fmt=plistlib.FMT_BINARY))
                fetch = {"assets": sorted(ids), "missingInMemory": sorted(memory),
                         "invalidatedDuringFetch": sorted(invalidated)}
                result = benchmark.checkpoint_coverage(fetch, cache)
                self.assertEqual(result["saved"], len(saved) + 1)
                self.assertEqual(set(result["missingOnDisk"]), absent)
                self.assertEqual(set(result["missingWithoutObservedInvalidation"]), (absent | memory) - invalidated)
                self.assertEqual(result["unexpectedOnDisk"], ["extra"])
                self.assertEqual(result["duplicateDiskIDs"], 1)


class ImportReadBreakdownTests(unittest.TestCase):
    def test_separates_one_new_miss_from_existing_asset_rereads(self):
        result = benchmark.import_read_breakdown(
            {"cacheMiss": ["new", "known"], "versionChanged": ["edited"], "staleRefresh": ["known"]},
            {"known", "edited"},
            4,
        )
        self.assertEqual(result, {
            "cacheMiss": {"new": 1, "existing": 1},
            "versionChanged": {"new": 0, "existing": 1},
            "staleRefresh": {"new": 0, "existing": 1},
        })

    def test_rejects_incomplete_attribution(self):
        with self.assertRaises(ValueError):
            benchmark.import_read_breakdown(
                {"cacheMiss": ["new"], "versionChanged": [], "staleRefresh": []}, set(), 2
            )
