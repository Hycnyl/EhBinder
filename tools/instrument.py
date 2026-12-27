"""Grant a real SAF tree on a fresh, offline CI emulator, then run the queue suite."""
from pathlib import Path
import re
from device import Device
from smoke import adb


def grant(d, app):
    adb("shell", "mkdir", "/sdcard/AaBinderTest")
    adb("shell", "am", "force-stop", app)
    adb("shell", "am", "start", "-W", "-n", app+"/com.hycnyl.ehbinder.MainActivity")
    d.screen("home")
    d.tap("Batch")
    d.screen("batch")
    d.tap("Choose library folder")
    d.tree("AaBinderTest")
    d.screen("granted", 3)
    assert d.find("AaBinderTest") is not None, "Persisted folder missing"


def instrument(d):
    package = "com.hycnyl.ehbinder.debug"
    grant(d, package)
    apk, = Path("app/build/outputs/apk/androidTest/debug").glob("*.apk")
    assert b"Success" in adb("install", "-r", "-g", str(apk))
    output = adb("shell", "am", "instrument", "-w", package + ".test/com.hycnyl.ehbinder.ScenarioRunner")
    (d.out / "instrument.txt").write_bytes(output)
    print(output.decode(errors="replace"), flush=True)
    for name in ("account", "archive-options", "icons", "account-zh", "archive-options-zh", "large-text"):
        png = adb("exec-out", "run-as", package, "cat", f"cache/{name}.png", check=False)
        if png.startswith(b"\x89PNG"):
            (d.out / f"{name}.png").write_bytes(png)
    assert re.search(rb"OK \([1-9]\d* tests?\)", output), "Instrumented integration tests failed"


if __name__ == "__main__":
    device = Device("checks/queue")
    try:
        instrument(device)
    finally:
        device.finish()
