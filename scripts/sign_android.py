#!/usr/bin/env python3
"""Build a locally signed Aster APK/AAB pair or exercise signing without distributing it."""
import argparse
import hashlib
import os
from pathlib import Path
import re
import secrets
import subprocess
import tempfile

from verify_android import ROOT, verify

APP = ROOT / "apps/android"
INPUTS = ("ASTER_KEYSTORE", "ASTER_KEY_ALIAS", "ASTER_STORE_PASSWORD", "ASTER_KEY_PASSWORD")


def create_test_key(work, env):
    store = work / "test.p12"
    password = secrets.token_hex(24)
    env.update(ASTER_KEYSTORE=str(store), ASTER_KEY_ALIAS="aster-test",
               ASTER_STORE_PASSWORD=password, ASTER_KEY_PASSWORD=password)
    options = ["-alias", "aster-test", "-keystore", store, "-storepass:env", "ASTER_STORE_PASSWORD"]
    subprocess.run(["keytool", "-genkeypair", "-noprompt", "-dname", "CN=Ephemeral Aster CI",
                    "-validity", "2", "-keyalg", "RSA", "-keysize", "3072", "-storetype", "PKCS12",
                    *options], env=env, check=True)
    cert = subprocess.check_output(["keytool", "-exportcert", *options], env=env)
    return hashlib.sha256(cert).hexdigest()


def assemble(work, expected, transient):
    env = os.environ.copy()
    args = ["gradle", "-p", APP, "--no-daemon", "--no-configuration-cache", "--no-build-cache",
            "-Paster.signRelease=true", "assembleRelease", "bundleRelease"]
    if transient:
        expected = create_test_key(work, env)
        args.append("-Paster.signingTestDirectory=" + str(work / "build"))
        outputs = work / "build/outputs"
    else:
        if not all(env.get(k, "").strip() for k in INPUTS):
            raise ValueError("Missing signing inputs: see docs/SIGNING.md")
        env["ASTER_KEYSTORE"] = str(Path(env["ASTER_KEYSTORE"]).resolve(strict=True))
        if not re.fullmatch("[a-fA-F0-9]{64}", expected.replace(":", "")):
            raise ValueError("Expected an independently confirmed SHA-256 upload certificate")
        outputs = APP / "build/outputs"
    subprocess.run(args, env=env, check=True)
    apk, = (outputs / "apk/release").glob("*.apk")
    bundle, = (outputs / "bundle/release").glob("*.aab")
    verify(apk, bundle, expected, transient)
    if not transient:
        print("Verified local release files:", apk, bundle)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    options = parser.add_mutually_exclusive_group(required=True)
    options.add_argument("--self-test", action="store_true", help="Discard the key and packages after checking")
    options.add_argument("--certificate-sha256", help="Expected production upload certificate SHA-256")
    args = parser.parse_args()
    if args.self_test and any(os.environ.get(k) for k in INPUTS):
        parser.error("Unset signing inputs before a self-test")
    target = ROOT / "target"
    target.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=target) as directory:
        assemble(Path(directory), args.certificate_sha256, args.self_test)


if __name__ == "__main__":
    main()
