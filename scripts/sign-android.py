#!/usr/bin/env python3
"""Sign the local release APK interactively without replacing existing artifacts."""
import argparse
import os
from pathlib import Path
import subprocess
import sys
import tempfile

from check import ROOT, require, run, sdk_tool


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("keystore", type=Path)
    parser.add_argument("alias")
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    store = args.keystore.resolve(strict=True)
    require(store.is_file() and not store.is_relative_to(ROOT), "Use a keystore outside this checkout")
    unsigned = ROOT / "android/app/build/outputs/apk/release/app-release-unsigned.apk"
    require(unsigned.is_file(), "Build :app:assembleRelease first")
    output = args.output.absolute()
    require(output.suffix == ".apk" and not output.exists(), "Choose a new APK output path")
    signer = sdk_tool("apksigner")
    output.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output.parent) as stage:
        apk = Path(stage) / "signed.apk"
        # Let apksigner prompt. Passwords never enter command-line arguments or Gradle.
        run(signer, "sign", "--ks", store, "--ks-key-alias", args.alias,
            "--v4-signing-enabled", "false", "--out", apk, unsigned)
        run(signer, "verify", "--print-certs", apk)
        os.link(apk, output)
    print(output)


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, subprocess.CalledProcessError) as error:
        sys.exit(f"Signing failed: {error}")
