"""Expand one target's String Catalog for SwiftPM or a localization audit."""

import json
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
ENGLISH_REGIONS = {"en-AU", "en-CA", "en-GB"}


def read(path):
    return json.loads(path.read_text(encoding="utf-8"))


def unit(value, state="translated"):
    return {"stringUnit": {"state": state, "value": value}}


def variations(forms):
    return {"variations": {"plural": forms}}


def catalog(target):
    source = read(HERE / "catalog-entries.json")
    entries = source[target]
    literals = {key: key for key in source.get("literalKeys", [])}
    categories = read(HERE / "plural-categories.json")
    grouped = {}
    for name in ["_scan-findings.json", "_media-cleanup.json", "_monitor.json", "_review.json", "_release-safety.json"]:
        group = read(HERE / "translations" / name)
        overlap = grouped.keys() & group.keys()
        if overlap:
            raise ValueError(f"Repeated translation key in {name}: {min(overlap)}")
        grouped.update(group)
    translations = {}
    for language in categories:
        if language != "en":
            path = HERE / "translations" / f"{language}.json"
            data = read(path) if path.exists() else {}
            strings = {key: values[language] for key, values in grouped.items() if language in values}
            if "strings" in data or "infoPlist" in data:
                strings = {**literals, **strings, **data.get("infoPlist", {}), **data.get("strings", {})}
            translations[language] = {**data, "strings": strings}
    # French Canada shares fully translated copy with French except for its
    # reviewed regional overrides; untranslated parent entries stay missing.
    french = translations.get("fr")
    canadian = translations.get("fr-CA")
    if french and canadian:
        canadian["strings"] = {**french["strings"], **canadian["strings"]}
        canadian["plurals"] = {
            key: {**french.get("plurals", {}).get(key, {}), **canadian.get("plurals", {}).get(key, {})}
            for key in french.get("plurals", {}).keys() | canadian.get("plurals", {}).keys()
        }
    if target == "InfoPlist":
        strings = {}
        for key, metadata in entries.items():
            english = metadata["english"]
            localizations = {"en": unit(english)}
            for language, data in translations.items():
                text = english if key == "CFBundleDisplayName" else (
                    data.get("strings", {}).get(english) or data.get("infoPlist", {}).get(english)
                )
                localizations[language] = unit(text or english, "translated" if text or language in ENGLISH_REGIONS else "needs_review")
            strings[key] = {"comment": metadata["comment"], "extractionState": "manual", "localizations": localizations}
        return {"sourceLanguage": "en", "strings": strings, "version": "1.0"}

    plurals = read(HERE / "translations" / "_plural-keys.json")

    strings = {}
    for key, metadata in entries.items():
        if isinstance(metadata, str):
            metadata = source["entryTemplates"][metadata]
        entry = dict(metadata)
        english = entry.pop("english", {"state": "translated", "value": key})
        if key in plurals:
            forms = plurals[key]
            english_value = variations({
                category: unit(forms.get(category) or forms["other"])
                for category in categories["en"]
            })
        else:
            english_value = {"stringUnit": english}
        localizations = {"en": english_value}
        for language, data in translations.items():
            text = data.get("strings", {}).get(key)
            forms = data.get("plurals", {}).get(key, {})
            if key in plurals:
                translated = {
                    category: unit(forms[category])
                    for category in categories[language] if forms.get(category)
                }
                if language in ENGLISH_REGIONS:
                    translated = {**english_value["variations"]["plural"], **translated}
                if translated:
                    localizations[language] = variations(translated)
                    continue
                if text:
                    localizations[language] = variations({"other": unit(text)})
                    continue
            localizations[language] = unit(text or english["value"], "translated" if text or language in ENGLISH_REGIONS else "needs_review")
        entry["localizations"] = localizations
        strings[key] = entry
    return {"sourceLanguage": "en", "strings": strings, "version": "1.0"}


if __name__ == "__main__":
    target, destination = sys.argv[1:]
    output = json.dumps(catalog(target), ensure_ascii=False, indent=2) + "\n"
    if destination == "-":
        sys.stdout.write(output)
    else:
        path = Path(destination)
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(output, encoding="utf-8")
