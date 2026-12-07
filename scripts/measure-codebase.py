"""Count regular UTF-8 text and authored product source in a Git revision."""

import argparse
from pathlib import PurePosixPath
import subprocess
import tarfile


def authored_product(path):
    name = str(path)
    if path.suffix == ".swift":
        return name.startswith(("macos/Sources/", "ios/TidybyteWidget/")) or (
            name.startswith("ios/Tidybyte/") and not name.startswith("ios/Tidybyte/Scripts/")
        )
    if name.startswith("website/public/assets/js/"):
        return path.suffix == ".js"
    if not name.startswith("website/src/"):
        return False
    if path.parent == PurePosixPath("website/src/content/pages"):
        if path.name == "index.html" or path.match("index.*.astro"):
            return False
    return path.suffix in {".astro", ".css", ".html", ".js", ".mjs", ".ts"}


def measure(revision):
    lines = size = product_lines = 0
    # The repository has no export exclusions. Stream one blob at a time,
    # including generated text, tests, docs, and manifests in the total.
    with subprocess.Popen(["git", "archive", "--format=tar", revision], stdout=subprocess.PIPE) as git:
        with tarfile.open(fileobj=git.stdout, mode="r|") as archive:
            for member in archive:
                if not member.isfile():
                    continue
                data = archive.extractfile(member).read()
                if b"\0" in data:
                    continue
                try:
                    data.decode("utf-8")
                except UnicodeDecodeError:
                    continue
                count = data.count(b"\n") + int(bool(data) and not data.endswith(b"\n"))
                size += len(data)
                lines += count
                if authored_product(PurePosixPath(member.name)):
                    product_lines += count
        # tarfile stops at the first end marker. Consume the remaining padding.
        git.stdout.read()
        if git.wait():
            raise SystemExit(f"git archive failed for {revision}")
    return lines, size, product_lines


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("revisions", nargs="+")
    for ref in parser.parse_args().revisions:
        lines, size, product_lines = measure(ref)
        print(f"{ref}: {lines:,} text lines, {size:,} text bytes, {product_lines:,} authored product lines")
