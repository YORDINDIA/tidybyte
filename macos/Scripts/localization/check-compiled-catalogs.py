"""Compare the packaged tables with Xcode's compilation of each full catalog."""

import json
import plistlib
import subprocess
import sys
import tempfile
from pathlib import Path

scripts = Path(__file__).resolve().parent
resources = Path(sys.argv[1]).resolve() / "Contents" / "Resources"
languages = json.loads((scripts / "plural-categories.json").read_text())
tables = ["Localizable.strings", "Localizable.stringsdict"]


def load(path):
    return plistlib.loads(subprocess.check_output(["plutil", "-convert", "binary1", "-o", "-", path]))


# build-app.sh merges bundle tables in shell glob order, AppKit then Core.
merged = {(lang, table): {} for lang in languages for table in tables}
for target in ["MacOSCleanerAppKit", "MacOSCleanerCore"]:
    bundle = resources / f"Tidybyte_{target}.bundle"
    packaged = bundle / "Contents" / "Resources"
    if not packaged.is_dir():
        packaged = bundle
    with tempfile.TemporaryDirectory() as temp:
        stage = Path(temp)
        source = stage / "Localizable.xcstrings"
        subprocess.run([sys.executable, scripts / "render-catalog.py", target, source], check=True)
        subprocess.run(["xcrun", "xcstringstool", "compile", source,
                        "--output-directory", stage, "--serialization-format", "binary"], check=True)
        for (lang, table), main in merged.items():
            path = Path(f"{lang}.lproj") / table
            expected = load(stage / path) if (stage / path).is_file() else {}
            installed = packaged / path
            if not installed.is_file():
                installed = packaged / (lang.lower() + ".lproj") / table
            if load(installed) != expected:
                sys.exit(f"{target}: packaged {path} differs from Xcode compiler output")
            main.update(expected)
for (lang, table), expected in merged.items():
    path = resources / f"{lang}.lproj" / table
    if load(path) != expected:
        sys.exit(f"{path}: merged app lookup differs from module catalogs")
print(f"Verified both module bundles and the merged app tables for {len(languages)} locales")
