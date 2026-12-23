#!/usr/bin/env python3
"""Check that every Android catalog says everything the English one does."""

from collections import Counter
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

# Whole-number plural forms, besides "other", that each language tells apart.
FORMS = {"ar": {"zero", "one", "two", "few", "many"}, "pl": {"one", "few", "many"}, "ru": {"one", "few", "many"}}


def catalog(directory):
    strings, plurals = {}, {}
    for file in sorted(directory.glob("*.xml")):
        root = ET.parse(file).getroot()
        for entry in root.findall("string"):
            name = entry.attrib["name"]
            if name in strings:
                raise ValueError(f"{directory.name}: duplicate resource {name}")
            if entry.attrib.get("translatable") != "false":
                strings[name] = "".join(entry.itertext())
        for entry in root.findall("plurals"):
            plurals[entry.attrib["name"]] = {
                item.attrib["quantity"]: item.text or "" for item in entry
            }
    return strings, plurals


def arguments(value):
    return Counter(re.findall(r"(?<!%)%(\d+\$[ds])", value.replace("%%", "")))


def problems(language, english, translated):
    for kind in (0, 1):
        for name in sorted(english[kind].keys() ^ translated[kind].keys()):
            yield f"resource missing from a catalog: {name}"
    for name in sorted(english[0].keys() & translated[0].keys()):
        if not translated[0][name].strip():
            yield f"empty text: {name}"
        if arguments(english[0][name]) != arguments(translated[0][name]):
            yield f"format arguments differ: {name}"
    for name in sorted(english[1].keys() & translated[1].keys()):
        expected = arguments(english[1][name]["other"])
        if missing := (FORMS.get(language, set()) | {"other"}) - translated[1][name].keys():
            yield f"plural forms missing from {name}: {', '.join(sorted(missing))}"
        if any(arguments(text) != expected for text in translated[1][name].values()):
            yield f"format arguments differ: {name}"


def main():
    resources = Path(__file__).resolve().parents[1] / "android/app/src/main/res"
    offered = {
        entry.attrib["{http://schemas.android.com/apk/res/android}name"]
        for entry in ET.parse(resources / "xml/locales_config.xml").getroot()
    }
    # Android keeps the old code of Indonesian for resource folders.
    folders = {
        folder.name.removeprefix("values-").replace("in", "id"): folder
        for folder in resources.glob("values-??")
    }
    failures = [f"no matching folder or menu entry: {name}" for name in offered ^ folders.keys() ^ {"en"}]
    english = catalog(resources / "values")
    for language, folder in sorted(folders.items()):
        failures += [f"{language}: {text}" for text in problems(language, english, catalog(folder))]
    print("\n".join(failures), file=sys.stderr, end="\n" if failures else "")
    if not failures:
        print(f"{len(english[0]) + len(english[1])} texts in {len(offered)} languages")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
