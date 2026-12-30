#!/usr/bin/env python3
"""Check that an APK and AAB are completely signed with the intended certificate."""
import argparse
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]


def build_tool(name):
    if os.environ.get(name.upper()):
        return os.environ[name.upper()]
    program = shutil.which(name)
    if program:
        return program
    base = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if base:
        versions = [p for p in (Path(base) / "build-tools").glob(f"*/{name}")
                    if re.fullmatch(r"\d+\.\d+\.\d+", p.parent.name)]
        if versions:
            return max(versions, key=lambda p: tuple(map(int, p.parent.name.split("."))))
    raise FileNotFoundError(f"Set {name.upper()} or provide Android build-tools")


def signed_file(artifact, certificate, negative=False):
    if artifact.suffix == ".apk":
        configured = os.environ.get("APKSIG_JAR")
        if configured:
            sdk = Path(configured)
        else:
            sdk = Path(build_tool("apksigner")).resolve().parent / "lib/apksigner.jar"
        if not sdk.is_file():
            raise FileNotFoundError("Set APKSIG_JAR to the apksig or Android build-tools apksigner JAR")
        command = ["java", "-cp", sdk, ROOT / "scripts/VerifyApk.java"]
    elif artifact.suffix == ".aab":
        command = ["java", ROOT / "scripts/VerifyBundle.java"]
    else:
        raise ValueError("An APK or AAB is required")
    result = subprocess.run([*command, artifact, certificate], capture_output=negative, text=True)
    if negative:
        if result.returncode == 0 or "SecurityException" not in result.stderr:
            raise ValueError("Package negative test did not report a signature failure")
    else:
        result.check_returncode()


def verify(apk, bundle, expected, test):
    if apk.suffix != ".apk" or bundle.suffix != ".aab":
        raise ValueError("Expected APK followed by AAB")
    actual = expected.replace(":", "").lower()
    if not re.fullmatch("[0-9a-f]{64}", actual):
        raise ValueError("Expected SHA-256 certificate fingerprint")
    signed_file(apk, actual)
    signed_file(bundle, actual)
    if test:
        with tempfile.TemporaryDirectory(dir=apk.parent) as work:
            # The bundle verifier must also reject newly added unsigned files.
            extra = Path(work) / "unsigned-entry.aab"
            shutil.copyfile(bundle, extra)
            with ZipFile(extra, "a") as archive:
                archive.writestr("base/assets/extra.txt", b"unsigned")
            signed_file(extra, actual, negative=True)
            signed_file(bundle, "00" * 32, negative=True)
            modified = Path(work) / "damaged.apk"
            shutil.copyfile(apk, modified)
            with ZipFile(modified, "a") as archive:
                archive.writestr("assets/extra.txt", b"unsigned")
            signed_file(modified, actual, negative=True)
            signed_file(apk, "00" * 32, negative=True)
            print("PASS: APK and AAB changes and unrelated signer rejected")
    print("PASS: APK and AAB match the expected SHA-256 certificate", actual)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("apk", type=Path)
    parser.add_argument("bundle", type=Path)
    parser.add_argument("certificate_sha256")
    parser.add_argument("--negative-tests", action="store_true")
    args = parser.parse_args()
    verify(args.apk, args.bundle, args.certificate_sha256, args.negative_tests)


if __name__ == "__main__":
    main()
