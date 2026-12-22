#!/usr/bin/env python3
"""Collect local license evidence for a candidate; never declare release clearance."""
import argparse
import hashlib
import io
import re
from pathlib import Path, PurePosixPath
from zipfile import ZIP_STORED, ZipFile, ZipInfo

ROOT = Path(__file__).resolve().parents[1]
INVENTORY = ROOT / "docs" / "third-party"
LEGAL = re.compile(r"^(licen[cs]es?|notice|copying|copyright|unlicense)(?:[._-]|$)", re.I)
MAX_TEXT = 1024 * 1024
MAX_JAR = 128 * 1024 * 1024


def legal_name(name):
    path = PurePosixPath(name)
    return (
        not path.is_absolute()
        and ".." not in path.parts
        and not any(mark in name for mark in ("\\", ":"))
        and bool(LEGAL.match(path.name))
    )


def archive_texts(archive, include_classes=False):
    for entry in sorted(archive.infolist(), key=lambda item: item.filename):
        name = entry.filename
        if entry.is_dir():
            continue
        if legal_name(name) and entry.file_size <= MAX_TEXT:
            yield name, archive.read(entry)
        elif include_classes and name == "classes.jar" and entry.file_size <= MAX_JAR:
            with ZipFile(io.BytesIO(archive.read(entry))) as nested:
                for child, data in archive_texts(nested):
                    yield "classes.jar.contents/" + child, data


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", required=True, type=Path)
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--cargo-home", type=Path, default=Path.home() / ".cargo")
    parser.add_argument("--gradle-home", type=Path, default=Path.home() / ".gradle")
    args = parser.parse_args()
    outputs = {}
    report = ["Notice collection is review evidence, not clearance.",
              "APK SHA-256: " + hashlib.sha256(args.apk.read_bytes()).hexdigest(),
              "Rust and Maven inputs are the pinned inventories in this archive.",
              "A collected file is not proof of complete notice or source coverage.", ""]

    def add(name, data):
        if name in outputs and data != outputs[name]:
            raise ValueError(f"Conflicting duplicate notice: {name}")
        outputs[name] = data

    for source in sorted(INVENTORY.glob("*.txt")):
        add("reference/" + source.name, source.read_bytes())
    add("reference/THIRD_PARTY_NOTICES.md", (ROOT / "THIRD_PARTY_NOTICES.md").read_bytes())

    with ZipFile(args.apk) as apk:
        for name, data in archive_texts(apk):
            add("apk/" + name, data)
    expected = (INVENTORY / "unsigned-apk-native-and-notice-entries.txt").read_text().splitlines()[0].split()[-1]
    if expected != report[1].split()[-1]:
        report.append("REVIEW: supplied APK differs from the inventoried unsigned candidate.")

    registry = args.cargo_home / "registry" / "src"
    for line in (INVENTORY / "rust-android-normal-dependencies.txt").read_text().splitlines():
        if line.startswith("#") or "workspace:" in line:
            continue
        match = re.match(r"^([\w-]+) v([\w.+-]+)", line)
        if not match:
            continue
        crate = "-".join(match.groups())
        count = 0
        for directory in sorted(registry.glob("*/" + crate)):
            for child in sorted(directory.iterdir()):
                if child.is_file() and legal_name(child.name) and child.stat().st_size <= MAX_TEXT:
                    add(f"cargo/{crate}/{child.name}", child.read_bytes())
                    count += 1
        report.append(f"Rust {crate}: {count} local license/notice files" if count else
                      f"GAP Rust {crate}: no matching cached license/notice files")

    maven = args.gradle_home / "caches" / "modules-2" / "files-2.1"
    for coordinate in (INVENTORY / "android-release-package-model.txt").read_text().splitlines():
        if coordinate.startswith("#") or not coordinate:
            continue
        group, artifact, suffix = coordinate.split(":")
        version, kind = suffix.rsplit("@", 1)
        directory = maven / group / artifact / version
        matches = sorted(directory.glob(f"*/{artifact}-{version}.{kind}"))
        count = 0
        for archive in matches:
            with ZipFile(archive) as upstream:
                for name, data in archive_texts(upstream, include_classes=True):
                    add(f"maven/{group}/{artifact}/{version}/{name}", data)
                    count += 1
        report.append(f"Maven {coordinate}: {count} local license/notice entries" if count else
                      f"GAP Maven {coordinate}: " +
                      ("cached binary has no matching ZIP entries" if matches else "exact artifact missing in cache"))
    report.extend(["", "OPEN: reconcile declared licenses with the linked release artifacts.",
                   "OPEN: check original assets, generated code, native subcomponents and modified covered source.",
                   "OPEN: resolve gaps with exact upstream notices; confirm recipient delivery and app license."])
    add("REVIEW.txt", ("\n".join(report) + "\n").encode())
    with args.output.open("xb") as target, ZipFile(target, "w", compression=ZIP_STORED) as bundle:
        for name, content in sorted(outputs.items()):
            info = ZipInfo(name)
            info.create_system = 3
            info.external_attr = 0o100644 << 16
            bundle.writestr(info, content)
    print(f"{len(outputs)} files; {sum(line.startswith('GAP ') for line in report)} cache gaps. See REVIEW.txt.")


if __name__ == "__main__":
    main()
