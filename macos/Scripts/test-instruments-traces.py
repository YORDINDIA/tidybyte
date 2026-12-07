"""Exercise the Instruments analysis tools with synthetic xctrace table exports."""
import io
import json
from contextlib import redirect_stdout
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / ".agents/skills/swiftui-expert-skill/scripts"))
import analyze_trace
import record_trace
from instruments_parser import hitches, summary, time_profiler, xctrace, xml_utils


def table(columns, rows):
    schema = "".join(f"<col><mnemonic>{column}</mnemonic></col>" for column in columns)
    cells = "".join(f"<row>{row}</row>" for row in rows)
    return f"<trace><table><schema>{schema}</schema>{cells}</table></trace>".encode()


def profile(count, weight, main_every=1):
    rows = []
    for index in range(count):
        thread = "Main Thread" if index % main_every == 0 else "Worker"
        # Samples at midpoints give exactly one sample per millisecond of a window.
        rows.append(f'<time>{index * 1_000_000 + 500_000}</time><thread fmt="{thread}"/>'
                    f'<backtrace><frame name="draw"/></backtrace>{weight}')
    return table(["time", "thread", "stack", "weight"], rows)


class InstrumentsTraceTests(unittest.TestCase):
    def test_running_coverage_reports_the_documented_band(self):
        for percent in range(101):
            with self.subTest(percent=percent):
                main = dict(main_running_coverage_pct=percent, samples_on_main=percent, hot_symbols=[])
                trigger = dict(lane="hang", start_ms=0, duration_ms=100)
                markdown = summary.render({"correlations": [{"trigger": trigger, "time_profiler_main_thread": main}]})
                expected = "blocked" if percent < 25 else "CPU-bound" if percent >= 75 else "mix of running and blocked"
                self.assertIn(f"{percent}% coverage — {expected})", markdown)

    def test_windowed_hang_coverage_uses_only_time_inside_the_window(self):
        hang = table(["start", "duration"], ["<start>0</start><duration>10000000</duration>"])
        schemas = frozenset(["potential-hangs", "time-profile"])
        run = xctrace.RunInfo(1, "Fixture", 0.01, None, None, schemas)
        with tempfile.TemporaryDirectory() as trace, patch.object(xctrace, "toc", return_value=xctrace.TraceInfo("fixture", (run,))):
            for main_every in [1, 2]:
                exports = {"potential-hangs": hang, "time-profile": profile(10, "<weight>1000000</weight>", main_every)}
                with patch.object(xctrace, "export_schema", side_effect=lambda _, schema, run: exports[schema]):
                    for start in range(5):
                        for width in range(1, 6):
                            end = start + width
                            with self.subTest(main_every=main_every, start=start, end=end):
                                output = io.StringIO()
                                with redirect_stdout(output):
                                    result = analyze_trace.main(["--trace", trace, "--window", f"{start}:{end}", "--json-only"])
                                self.assertEqual(result, 0)
                                readings = json.loads(output.getvalue())["correlations"]
                                self.assertEqual(len(readings), 1)
                                actual = readings[0]["time_profiler_main_thread"]["main_running_coverage_pct"]
                                count = sum(i % main_every == 0 for i in range(start, end))
                                self.assertAlmostEqual(actual, round(100 * count / width, 1))

    def test_optional_weights_and_compact_samples_preserve_each_reading(self):
        for count in range(1, 10):
            for weight in [None, 5]:
                with self.subTest(count=count, weight=weight):
                    cell = "<sentinel/>" if weight is None else f"<weight>{weight}</weight>"
                    with patch.object(xctrace, "export_schema", return_value=profile(count, cell)):
                        result = time_profiler.analyze(Path("fixture"), {"time-profile"})
                    samples = result["_samples"]
                    self.assertEqual(len(samples), count)
                    for index, sample in enumerate(samples):
                        self.assertEqual(sample, {"time_ns": index * 1_000_000 + 500_000, "weight_ns": weight or 0,
                                                  "is_main": True, "leaf_symbol": "draw"})

    def test_hitch_attribution_survives_text_and_fmt_encodings(self):
        for narrative in ["layout", "render", "IPC"]:
            for system in ["true", "false"]:
                for formatted in [True, False]:
                    with self.subTest(narrative=narrative, system=system, formatted=formatted):
                        cells = [f'<value fmt="{v}"/>' if formatted else f"<value>{v}</value>" for v in [narrative, system]]
                        data = table(["start", "duration", "narrative-description", "is-system"],
                                     ["<start>0</start><duration>1000000</duration>" + "".join(cells)])
                        with patch.object(xctrace, "export_schema", return_value=data):
                            metrics = hitches.analyze(Path("fixture"), {"hitches"})["metrics"]
                        self.assertEqual(metrics["narrative_breakdown"], {narrative: 1})
                        self.assertEqual(metrics["system_hitches"], int(system == "true"))

    def test_row_stream_resolves_references_without_retaining_unused_ids(self):
        for used in [[], [31], [6, 3, 6], list(range(32))]:
            with self.subTest(used=used):
                definitions = [f'<int id="{i}">{i}</int>' for i in range(32)]
                refs = [f'<int ref="{i}"/>' for i in used]
                stream = xml_utils.RowStream(table(["value"], definitions + refs))
                values = [int(stream.resolve(row["value"]).text) for row in stream]
                self.assertEqual(values, list(range(32)) + used)
                self.assertEqual(set(stream._id_cache), set(map(str, used)))

    def test_recording_hides_environment_values_and_passes_them_to_the_process(self):
        for value in ["alpha-fixture", "space in fixture", "tick=beta", "é-β-42"]:
            with self.subTest(value=value), tempfile.TemporaryDirectory() as tmp:
                output = Path(tmp) / "out.trace"
                process = Mock()
                process.wait.return_value = 0
                stdout = io.StringIO()
                with patch.object(record_trace.subprocess, "Popen", return_value=process) as launch, \
                     patch.object(record_trace, "_wait_with_stop", side_effect=lambda *_: output.touch()), \
                     redirect_stdout(stdout):
                    result = record_trace.main(["--launch", "Fixture", "--env", "TRACE_VAL=" + value,
                                                "--template", "Time Profiler", "--output", str(output)])
                self.assertEqual(result, 0)
                self.assertNotIn(value, stdout.getvalue())
                self.assertIn("TRACE_VAL=" + value, launch.call_args.args[0])


if __name__ == "__main__":
    unittest.main()
