"""Build only the archive/account JNI library. No CMake or cargo-ndk plugin required."""
from pathlib import Path
import os, shutil, subprocess, sys

out, revision, *abis = sys.argv[1:]
output = Path(out)
sdk = os.getenv("ANDROID_HOME") or os.environ["ANDROID_SDK_ROOT"]
llvm = Path(sdk) / "ndk" / revision / "toolchains/llvm/prebuilt"
bin_dir = next(llvm.glob("*/bin"))
targets = {
    "arm64-v8a": "aarch64-linux-android", "armeabi-v7a": "armv7-linux-androideabi",
    "x86_64": "x86_64-linux-android", "x86": "i686-linux-android",
}
for abi in targets:
    if abi not in abis and (output / abi).exists():
        shutil.rmtree(output / abi)
for abi in abis:
    target = targets[abi]
    clang = target.replace("armv7-", "armv7a-") + "26-clang"
    prefix = "CARGO_TARGET_" + target.upper().replace("-", "_")
    env = dict(os.environ, CARGO_TARGET_DIR=str(Path("native/target").resolve()))
    env[prefix + "_LINKER"] = str(bin_dir / clang)
    env[prefix + "_RUSTFLAGS"] = "-C link-arg=-Wl,-z,max-page-size=16384"
    subprocess.run(["cargo", "build", "--manifest-path", "native/Cargo.toml", "--release",
                    "--locked", "--target", target, "-j", "2"], env=env, check=True)
    dest = output / abi
    dest.mkdir(exist_ok=True, parents=True)
    shutil.copy2(Path("native/target") / target / "release/libehbinder.so", dest)
