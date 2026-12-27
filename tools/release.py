#!/usr/bin/env python3
"""Build manifests and verify each EhBinder package before and after signing.

Adapted from Hycnyl/EhViewer-Revived d47ea5ba tools/release.py, GPL-3.0-or-later.
Requires Python 3.11+, Android Build Tools 36 and 37 and JDK 21.
"""
import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import tempfile
import tomllib
import zipfile

ROOT = Path(__file__).resolve().parents[1]
REPO = "Hycnyl/EhBinder"
PACKAGE = "com.hycnyl.ehbinder"
CERTIFICATE = "df04c11cb174afed5d58d949b36c06d7f543b39757c4f66d2d583af12a656827"
ABIS = ("universal", "arm64-v8a", "armeabi-v7a", "x86_64", "x86")


def require(value, message):
    if not value:
        raise RuntimeError(message)


def run(*args, env=None):
    # Never pass signing passwords on the command line or echo tool output.
    proc = subprocess.run(args, env=env, capture_output=True, stdin=subprocess.DEVNULL)
    require(proc.returncode == 0, f"{Path(str(args[0])).name} failed (exit {proc.returncode})")
    return proc.stdout


def tools(revision="37.0.0"):
    return Path(os.environ.get("ANDROID_HOME") or os.environ["ANDROID_SDK_ROOT"]) / "build-tools" / revision


def version():
    script = (ROOT / "app/build.gradle.kts").read_text()
    name = re.search(r'^\s*versionName = "(\d+\.\d+\.\d+)"', script, re.M).group(1)
    code = int(re.search(r"^\s*versionCode = (\d+)", script, re.M).group(1))
    return name, code


def sha256(path):
    with path.open("rb") as fp:
        return hashlib.file_digest(fp, "sha256").hexdigest()


def release_metadata(directory, signed):
    name, code = version()
    spec = (ROOT / "app/build.gradle.kts").read_text()
    files = sorted(f"EhBinder-{name}-{abi}.apk" for abi in ABIS)
    data = {
        "repository": REPO,
        "sourceCommit": run("git", "-C", ROOT, "rev-parse", "HEAD").decode().strip(),
        "versionName": name,
        "versionCode": code,
        "applicationId": PACKAGE,
        "minimumSdk": int(re.search(r"^\s*minSdk = (\d+)", spec, re.M).group(1)),
        "targetSdk": int(re.search(r"^\s*targetSdk = (\d+)", spec, re.M).group(1)),
        "files": {f: sha256(directory/f) for f in files},
    }
    if signed:
        data.update(certificateSha256=CERTIFICATE, signatureSchemes=["v2", "v3"])
    return data


def verify_elf(archive, path):
    abi = path.split("/")[1]
    data = archive.read(path)
    size, machine = {"arm64-v8a": (2, 183), "armeabi-v7a": (1, 40), "x86_64": (2, 62), "x86": (1, 3)}[abi]
    require(data[:6] == b"\x7fELF" + bytes((size, 1)) and struct.unpack_from("<H", data, 18)[0] == machine,
            f"Incorrect native architecture for {path}")
    if size == 2:
        phoff, = struct.unpack_from("<Q", data, 32)
        entry, count = struct.unpack_from("<HH", data, 54)
        offsets = [phoff + entry*i for i in range(count)]
        loads = [p for p in offsets if struct.unpack_from("<I", data, p)[0] == 1]
        require(loads and all(struct.unpack_from("<Q", data, p+48)[0] >= 16384 for p in loads),
                f"Missing 16 KiB ELF load alignment in {path}")
    if path.endswith("/libehbinder.so"):
        require(b"Java_com_hycnyl_ehbinder_site_NativeParser_parse" in data, "JNI entry point missing")


def verify_tooling(archive):
    meta = json.loads(archive.read("kotlin-tooling-metadata.json"))
    versions = tomllib.loads((ROOT / "gradle/libs.versions.toml").read_text())["versions"]
    wrapper = (ROOT / "gradle/wrapper/gradle-wrapper.properties").read_text()
    gradle = re.search(r"/gradle-([0-9.]+)-bin\.zip", wrapper).group(1)
    require((meta["buildSystem"], meta["buildSystemVersion"], meta["buildPluginVersion"])
            == ("Gradle", gradle, versions["kotlin"]), "Tooling metadata mismatch")
    require(any(t["platformType"] == "androidJvm" for t in meta["projectTargets"]), "No Android target")


def verify_apk(apk, abi, info, signed):
    with zipfile.ZipFile(apk) as archive:
        paths = archive.namelist()
        require(archive.testzip() is None and len(paths) == len(set(paths)), f"Invalid ZIP: {apk.name}")
        verify_tooling(archive)
        for path in ("assets/dexopt/baseline.prof", "assets/dexopt/baseline.profm",
                     "assets/NOTICE", "assets/LICENSE", "assets/LICENSE-APACHE"):
            require(archive.getinfo(path).file_size > 0, f"Missing resource: {path}")
        for path in paths:
            require(not path.lower().endswith((".jks", ".p12", "credentials.json", "archives.html", ".keystore")),
                    "Unexpected private or test asset")
        libs = [p for p in paths if p.startswith("lib/") and p.endswith(".so")]
        expected = set(ABIS[1:]) if abi == "universal" else {abi}
        require({p.split("/")[1] for p in libs} == expected and
                all(f"lib/{a}/libehbinder.so" in libs for a in expected), f"Missing or incorrect ABI: {apk.name}")
        for path in libs:
            verify_elf(archive, path)
        require(not any(p.startswith(("assets/pages/", "assets/com.hycnyl.ehbinder.data.BinderDatabase/"))
                        for p in paths), "Unexpected instrumentation asset")
        jni = False
        for path in paths:
            if not re.fullmatch(r"classes\d*\.dex", path):
                continue
            dex = archive.read(path)
            jni |= b"Lcom/hycnyl/ehbinder/site/NativeParser;" in dex
            require(not any(value in dex for value in (b"fixture.invalid", b"Lcom/hycnyl/ehbinder/ScenarioRunner;",
                            b"Lcom/hycnyl/ehbinder/ScenarioApp;")), "Unexpected fixture in release DEX")
        require(jni, "Missing R8 JNI class")
    details = run(tools() / "aapt", "dump", "badging", apk).decode()
    for marker in (f"name='{PACKAGE}'", f"versionCode='{info['versionCode']}'", f"versionName='{info['versionName']}'",
                   f"sdkVersion:'{info['minimumSdk']}'", f"targetSdkVersion:'{info['targetSdk']}'", "application-label:'EhBinder'"):
        require(marker in details, f"Unexpected APK manifest ({marker}): {apk.name}")
    require("application-debuggable" not in details and "testOnly" not in details, "Release package is debuggable or testOnly")
    run(tools() / "zipalign", "-c", "-P", "16", "4", apk)
    if signed:
        for rev in ("36.0.0", "37.0.0"):
            report = run("java", "-jar", tools(rev) / "lib/apksigner.jar", "verify", "--verbose", "--print-certs", apk).decode()
            require(re.findall(r"certificate SHA-256 digest: ([a-f0-9]{64})", report) == [CERTIFICATE],
                    "Release certificate mismatch")
            for scheme in ("v2", "v3"):
                require(re.search(r"^Verified using " + scheme + r" scheme .*: true$", report, re.M),
                        f"Signature {scheme} missing")
    print("Verified", apk.name, info["files"][apk.name], flush=True)


def sums(info):
    return "".join(f"{digest}  {name}\n" for name, digest in info["files"].items())


def write_info(output, signed):
    info = release_metadata(output, signed)
    info["buildRunId"] = os.environ.get("GITHUB_RUN_ID")
    (output / ("release-info.json" if signed else "build-info.json")).write_text(json.dumps(info, indent=2) + "\n")
    if signed:
        (output / "SHA256SUMS.txt").write_text(sums(info))


def verify(directory, signed=True):
    info = release_metadata(directory, signed)
    filename = "release-info.json" if signed else "build-info.json"
    manifest = json.loads((directory / filename).read_text())
    run_id = manifest.pop("buildRunId")
    require(manifest == info, "Unexpected source commit, package, version, hashes or certificate")
    if os.environ.get("GITHUB_ACTIONS") == "true":
        require(run_id == os.environ["GITHUB_RUN_ID"], "Build run mismatch")
    public = set(info["files"]) | {filename}
    if signed:
        public.add("SHA256SUMS.txt")
        require((directory / "SHA256SUMS.txt").read_text() == sums(info), "Invalid checksum list")
    require({p.name for p in directory.iterdir()} == public and
            all(p.is_file() and not p.is_symlink() for p in directory.iterdir()), "Unexpected delivery contents")
    for abi in ABIS:
        verify_apk(directory / f"EhBinder-{info['versionName']}-{abi}.apk", abi, info, signed)


def package(source, output):
    output.mkdir(parents=True, exist_ok=False)
    for abi in ABIS:
        src = source / f"app-{abi}-release-unsigned.apk"
        shutil.copyfile(src, output / f"EhBinder-{version()[0]}-{abi}.apk")
    write_info(output, signed=False)
    verify(output, signed=False)


def sign(source, output):
    os.umask(0o077)
    require(os.environ.get("GITHUB_REPOSITORY") == REPO and os.environ.get("GITHUB_REF") == "refs/heads/main"
            and os.environ.get("GITHUB_ACTIONS") == "true", "Use the trusted main Actions job")
    try:
        raw = base64.b64decode(os.environ.pop("CREDENTIALS_B64").strip(), validate=True)
        keystore = base64.b64decode(os.environ.pop("KEYSTORE_B64").strip(), validate=True)
        c = json.loads(raw)
        require(c["keyAlias"] == "ehbinder" and all(isinstance(c[k], str) and c[k] for k in ("storePassword", "keyPassword")),
                "Incorrect signing credentials")
    except (KeyError, TypeError, ValueError):
        raise RuntimeError("Check the two EHBINDER signing secrets") from None
    require(os.environ["GITHUB_SHA"] == run("git", "-C", ROOT, "rev-parse", "HEAD").decode().strip(), "Checkout mismatch")
    verify(source, signed=False)
    output.mkdir(parents=True, exist_ok=False)
    with tempfile.TemporaryDirectory(dir=os.environ["RUNNER_TEMP"]) as tmp:
        vault = Path(tmp)
        os.chmod(vault, 0o700)
        key = vault / "release.p12"
        key.write_bytes(keystore)
        env = {"PATH": os.environ["PATH"], "LANG": "C.UTF-8", "STORE_PASS": c["storePassword"]}
        cert = run("keytool", "-exportcert", "-keystore", key, "-storetype", "PKCS12", "-alias", "ehbinder",
                   "-storepass:env", "STORE_PASS", env=env)
        require(hashlib.sha256(cert).hexdigest() == CERTIFICATE, "Refusing unexpected signer")
        for apk in sorted(source.glob("*.apk")):
            run("java", "-jar", tools() / "lib/apksigner.jar", "sign", "--ks", key, "--ks-key-alias", "ehbinder",
                "--ks-pass", "env:STORE_PASS", "--key-pass", "env:KEY_PASS", "--v1-signing-enabled", "false",
                "--v2-signing-enabled", "true", "--v3-signing-enabled", "true", "--v4-signing-enabled", "false",
                "--debuggable-apk-permitted", "false", "--lib-page-alignment", "16384",
                "--out", output / apk.name, apk, env=dict(env, KEY_PASS=c["keyPassword"]))
    write_info(output, signed=True)
    verify(output)


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("operation", choices=["package", "sign", "verify", "check-build", "version"])
    p.add_argument("--input", type=Path)
    p.add_argument("--output", type=Path)
    args = p.parse_args()
    if args.operation == "version":
        print(version()[0])
    elif args.operation == "verify":
        verify(args.input)
    elif args.operation == "check-build":
        verify(args.input, signed=False)
    elif args.operation == "package":
        package(args.input, args.output)
    else:
        sign(args.input, args.output)
