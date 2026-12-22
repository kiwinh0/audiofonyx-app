#!/usr/bin/env python3
"""Local checks. Only the rust and android commands build code."""
import argparse
import hashlib
import os
import re
from pathlib import Path
import shutil
import subprocess
import sys
import xml.etree.ElementTree as ET
from zipfile import ZipFile, BadZipFile

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "android/app/src/main"
ANDROID = "{http://schemas.android.com/apk/res/android}"


def run(*args, capture=False, cwd=ROOT):
    return subprocess.run(args, cwd=cwd, check=True, text=True,
                          stdout=subprocess.PIPE if capture else None).stdout


def require(condition, message):
    if not condition:
        raise ValueError(message)


def check_android_auto():
    app = ET.parse(MAIN / "AndroidManifest.xml").find("application")
    require(app is not None, "Missing Android application")
    metadata = {e.get(ANDROID + "name"): e.get(ANDROID + "resource")
                for e in app.findall("meta-data")}
    require(metadata.get("com.google.android.gms.car.application") == "@xml/automotive_app_desc",
            "Missing Android Auto descriptor reference")
    descriptor = ET.parse(MAIN / "res/xml/automotive_app_desc.xml")
    require(descriptor.find("uses[@name='media']") is not None, "Missing car media capability")
    expected = {"androidx.media3.session.MediaLibraryService",
                "android.media.browse.MediaBrowserService"}
    services = []
    for service in app.findall("service"):
        actions = {a.get(ANDROID + "name") for a in service.findall("intent-filter/action")}
        if actions & expected:
            services.append(service)
            require(expected <= actions and service.get(ANDROID + "exported") == "true"
                    and "mediaPlayback" in service.get(ANDROID + "foregroundServiceType", "").split("|"),
                    "Both browser actions must reach the exported media playback service")
    require(len(services) == 1, "Expected one shared phone and car library service")


def static():
    run("git", "diff", "--check", "HEAD")
    excluded_dirs = ("dist/", "target/", ".aws/", ".codex/", "android/.gradle/",
                     "android/app/build/", "android/app/src/main/generated/",
                     "android/app/src/main/jniLibs/")
    excluded_names = {"local.properties", "key.properties", ".env"}
    excluded_extensions = (".jks", ".keystore", ".p12", ".pfx", ".db", ".sqlite", ".sqlite3",
                           ".apk", ".aab", ".rpm", ".deb")
    for path in run("git", "ls-files", "--cached", "--others", "--exclude-standard", "-z", capture=True).split("\0"):
        if (path.startswith(excluded_dirs) or Path(path).name in excluded_names
                or path.lower().endswith(excluded_extensions)):
            raise ValueError(f"Local file in source inventory: {path}")
    for script in sorted((ROOT / "scripts").glob("*.sh")):
        run("bash", "-n", script)
    run("cargo", "metadata", "--locked", "--offline", "--no-deps", "--format-version", "1",
        capture=True)
    run("cargo", "fmt", "--all", "--", "--check")
    for resource in sorted((MAIN / "res").rglob("*.xml")):
        try:
            ET.parse(resource)
        except ET.ParseError as error:
            raise ValueError(f"{resource}: {error}") from error
    check_android_auto()


def sdk_tool(name):
    if executable := shutil.which(name):
        return executable
    default_sdk = "Library/Android/sdk" if sys.platform == "darwin" else "Android/Sdk"
    sdk = os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT") or Path.home() / default_sdk
    build_tools = Path(sdk) / "build-tools"
    require(build_tools.is_dir(), f"Missing Android SDK build-tools directory: {build_tools}")
    versions = [d for d in build_tools.iterdir()
                if all(n.isdigit() for n in d.name.split(".")) and (d / name).is_file()]
    require(versions, f"Missing Android SDK tool {name}")
    return max(versions, key=lambda d: tuple(map(int, d.name.split(".")))) / name


def package(path):
    path = path.resolve(strict=True)
    require(path.suffix == ".apk", f"Expected an APK: {path.name}")
    certs = run(sdk_tool("apksigner"), "verify", "--print-certs", path, capture=True)
    signers = frozenset(re.findall(r"certificate SHA-256 digest: ([0-9a-fA-F]{64})", certs))
    require(signers, "Missing APK signer digest")
    info = run(sdk_tool("aapt2"), "dump", "badging", path, capture=True)
    require(info.startswith("package: name='org.audiofonyx.app' "), "Unexpected APK ID")
    with ZipFile(path) as apk:
        for abi in ("arm64-v8a", "armeabi-v7a", "x86", "x86_64"):
            library = f"lib/{abi}/libaudiofonyx_ffi.so"
            require(library in apk.namelist() and apk.getinfo(library).file_size > 0,
                    f"Missing native library for {abi}")
    version = re.search(r"versionCode='([0-9]+)'", info.splitlines()[0])
    require(version, "Missing Android version code")
    return int(version.group(1)), signers


def checksums(files):
    """Emit sha256sum-compatible lines only after all requested files were read."""
    rows = {}
    for path in files:
        require(path.suffix in {".apk", ".aab"}, f"Unsupported file: {path.name}")
        require(path.name not in rows, f"Duplicate artifact name: {path.name}")
        require(not any(c in path.name for c in "\\\n\r"), "Invalid artifact name")
        require(path.is_file() and path.stat().st_size > 0, f"Missing or empty file: {path.name}")
        with path.open("rb") as stream:
            rows[path.name] = hashlib.file_digest(stream, "sha256").hexdigest()
    for name in sorted(rows):
        print(f"{rows[name]}  {name}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command")
    for command in ("static", "rust", "android"):
        commands.add_parser(command)
    for command in ("packages", "checksums"):
        commands.add_parser(command).add_argument("files", nargs="+", type=Path)
    upgrade = commands.add_parser("apk-upgrade", help="Compare two signed Audiofonyx APKs without installing them")
    upgrade.add_argument("previous", type=Path)
    upgrade.add_argument("candidate", type=Path)
    args = parser.parse_args()
    if args.command == "checksums":
        checksums(args.files)
        return
    if args.command == "apk-upgrade":
        require(args.previous.suffix == args.candidate.suffix == ".apk", "Expected two APK files")
        old, previous_signers = package(args.previous)
        new, candidate_signers = package(args.candidate)
        require(new > old, "APK version code must increase")
        require(previous_signers == candidate_signers, "APK signing certificates differ")
        print(f"OK Android {old} -> {new}, matching signing certificates")
        return
    if args.command == "packages":
        for path in args.files:
            package(path)
            print(f"OK {path.name}")
        return
    static()
    if args.command == "rust":
        run("cargo", "clippy", "--locked", "--workspace", "--all-targets", "--", "-D", "warnings")
        run("cargo", "test", "--locked", "--workspace")
    elif args.command == "android":
        run("./gradlew", ":app:lintDebug", ":app:assembleDebug", cwd=ROOT / "android")
        package(ROOT / "android/app/build/outputs/apk/debug/app-debug.apk")
    print(f"OK {args.command or 'static'}")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, ET.ParseError, BadZipFile, subprocess.CalledProcessError) as error:
        sys.exit(f"Check failed: {error}")
