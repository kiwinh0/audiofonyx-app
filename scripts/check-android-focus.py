#!/usr/bin/env python3
"""Check repository scope and Android Auto wiring without an Android SDK."""

import os
from pathlib import Path
import re
import subprocess
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "android/app"
A = "{http://schemas.android.com/apk/res/android}"
PROVIDER = re.compile(r"downtify|jellyfin", re.IGNORECASE)
SOURCE = {".rs", ".kt", ".java", ".toml", ".kts", ".xml", ".sql", ".sh", ".py", ".yml", ".yaml", ".lock"}


def git_files(*args):
    raw = subprocess.check_output(["git", "ls-files", "-z", *args], cwd=ROOT)
    return {os.fsdecode(name) for name in raw.split(b"\0") if name}


def verify():
    issues = []

    def require(condition, message):
        if not condition:
            issues.append(message)

    tracked = git_files("--cached")
    working = tracked | git_files("--others", "--exclude-standard")
    members = re.search(r"(?m)^members\s*=\s*\[([^\]]*)\]", (ROOT / "Cargo.toml").read_text())
    require(members is not None, "Could not recognize workspace member list.")
    if members:
        require(not re.search(r'["\x27]linux(?:/|["\x27])', members[1]), "Linux workspace members remain.")
    linux = sorted(path for path in tracked if path.startswith("linux/"))
    require(not linux, f"Tracked Linux paths remain ({len(linux)}): {', '.join(linux[:5])}")

    sensitive_names = {"local.properties", "key.properties", "keystore.properties", "signing.properties", "id_ed25519", "id_rsa"}
    private_suffixes = {".jks", ".keystore", ".p12", ".pfx", ".key"}
    generated = ("android/app/src/main/generated/", "android/app/src/main/jniLibs/", "android/app/build/", "android/.gradle/")
    for path in sorted(tracked):
        file = Path(path)
        basename = file.name.lower()
        require(
            basename not in sensitive_names
            and not (basename == ".env" or basename.startswith(".env.") and basename not in {".env.example", ".env.sample"})
            and file.suffix.lower() not in private_suffixes
            and not path.startswith(generated),
            f"Review tracked local signing/configuration or generated file: {path}",
        )

    gradle = (APP / "build.gradle.kts").read_text()
    require(bool(re.search(r'(?m)^\s*applicationId\s*=\s*"org\.audiofonyx\.app"', gradle)), "Existing application ID changed.")
    main = APP / "src/main"
    strings = ET.parse(main / "res/values/strings.xml")
    require(strings.findtext("string[@name='app_name']") == "AudioFonyx", "Default app label is not AudioFonyx.")
    app = ET.parse(main / "AndroidManifest.xml").find("application")
    if app is None:
        issues.append("Android application declaration missing.")
    else:
        # The label is a placeholder so that -PphoneTest can rename its debug app.
        require(app.get(A + "label") == "${appLabel}"
                and 'manifestPlaceholders["appLabel"] = "@string/app_name"' in gradle,
                "Android manifest does not use the app label resource.")
        require(any(node.get(A + "name") == "com.google.android.gms.car.application"
                    and node.get(A + "resource") == "@xml/automotive_app_desc"
                    for node in app.findall("meta-data")), "Android Auto descriptor reference missing.")
        car = ET.parse(main / "res/xml/automotive_app_desc.xml")
        require(car.find("uses[@name='media']") is not None, "Android Auto media category missing.")
        expected = {"androidx.media3.session.MediaLibraryService", "android.media.browse.MediaBrowserService"}
        services = []
        for service in app.findall("service"):
            actions = {node.get(A + "name") for node in service.findall("intent-filter/action")}
            if actions & expected:
                services.append(service)
                require(expected <= actions and service.get(A + "exported") == "true"
                        and "mediaPlayback" in service.get(A + "foregroundServiceType", "").split("|"),
                        "Both Android Auto browser actions must reach the exported media playback service.")
        require(len(services) == 1, "Expected one shared Android and Android Auto media service.")

    references = []
    for path in sorted(working):
        file = ROOT / path
        if file == Path(__file__).resolve() or not file.is_file() or file.is_symlink() or file.suffix not in SOURCE:
            continue
        if PROVIDER.search(path):
            references.append(path)
            continue
        for line_no, line in enumerate(file.read_text(encoding="utf-8").splitlines(), 1):
            if PROVIDER.search(line):
                references.append(f"{path}:{line_no}")
                break
    if references:
        issues.append(f"Provider cleanup pending: {len(references)} source/config files still reference former providers.")
        issues.extend(f"  {entry}" for entry in references[:16])

    if issues:
        for issue in issues:
            print(issue, file=sys.stderr)
        return 1
    print("Repository scope, app identity, and Android Auto manifest checks passed.")
    print("This is a static check, not an APK build, security audit, or playback test.")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(verify())
    except (OSError, ValueError, ET.ParseError, subprocess.CalledProcessError) as error:
        print(f"Static check could not finish: {error}", file=sys.stderr)
        sys.exit(2)
