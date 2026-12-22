#!/usr/bin/env python3
"""Check that the Android EN/ES catalogs match names and format arguments."""

from collections import Counter
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET


def catalog(directory):
    strings = {}
    for file in sorted(directory.glob("*.xml")):
        for entry in ET.parse(file).getroot().findall("string"):
            name = entry.attrib["name"]
            if name in strings:
                raise ValueError(f"{directory.name}: duplicate resource {name}")
            strings[name] = "".join(entry.itertext())
    return strings


def arguments(value):
    return Counter(re.findall(r"(?<!%)%(\d+\$[ds])", value.replace("%%", "")))


def main():
    root = Path(__file__).resolve().parents[1] / "android/app/src/main/res"
    english, spanish = catalog(root / "values"), catalog(root / "values-es")
    failures = 0
    for name in sorted(english.keys() ^ spanish.keys()):
        print(f"Resource missing from a locale: {name}", file=sys.stderr)
        failures += 1
    for name in sorted(english.keys() & spanish.keys()):
        if arguments(english[name]) != arguments(spanish[name]):
            print(f"Format arguments differ: {name}", file=sys.stderr)
            failures += 1
    if not failures:
        print(f"{len(english)} matched English and Spanish string resources")
    return 1 if failures else 0


if __name__ == "__main__":
    sys.exit(main())
