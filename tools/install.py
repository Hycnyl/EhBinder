#!/usr/bin/env python3
"""Check the signed files on a disposable Android emulator.

Adapted from EhViewer-Revived d47ea5ba tools/install_check.py, GPL-3.0-or-later.
"""
import json
from pathlib import Path
import re
import sys

from device import Device
from import_ui import archive_offline
from smoke import adb, install, screen, tap

PACKAGE = "com.hycnyl.ehbinder"
ACTIVITY = PACKAGE + "/.MainActivity"


def launch(destination, name):
    adb("shell", "am", "force-stop", PACKAGE)
    adb("shell", "am", "start", "-W", "-n", ACTIVITY)
    screen(destination, name, "Add gallery")


def explore(device):
    d = device
    d.screen("home")
    d.tap("Batch")
    d.screen("batch")
    assert d.find("Choose files") is not None
    d.tap("Settings")
    d.screen("settings")
    d.tap("Appearance")
    d.screen("appearance")
    d.tap("Dark")
    d.screen("dark")
    d.tap("Language")
    d.screen("language")
    d.tap("简体中文")
    d.screen("zh", 3)
    assert d.find("设置") is not None
    d.tap("批量处理")
    d.screen("batch-zh")
    assert d.find("选择文件") is not None
    d.tap("设置")
    d.screen("settings-zh")
    d.tap("语言")
    d.screen("language-zh")
    d.tap("English")
    d.screen("english", 3)
    assert d.find("Dark") is not None
    d.tap("Downloads")
    d.screen("downloads-dark")
    assert d.find("Add gallery") is not None


def main():
    api = int(adb("shell", "getprop", "ro.build.version.sdk").strip())
    if api >= 36:
        assert int(adb("shell", "getconf", "PAGE_SIZE")) == 16384
        print("16 KiB pages verified")
    assert api == int(sys.argv[1])
    device = Device()
    output = device.out
    info = json.loads(Path("delivery/release-info.json").read_text())
    prefix = f"EhBinder-{info['versionName']}-"
    universal = Path("delivery", prefix + "universal.apk")
    native = Path("delivery", prefix + "x86_64.apk")
    try:
        baseline = list(Path("baseline").glob("*universal.apk"))
        if baseline:
            assert len(baseline) == 1
            install(baseline[0], PACKAGE)
            launch(output, "previous")
        else:
            assert info["versionCode"] == 1, "Upgrades require a baseline APK"
            install(universal, PACKAGE)
            launch(output, "first")
        sentinel = f"/sdcard/Android/data/{PACKAGE}/files/upgrade-integrity.txt"
        adb("shell", "mkdir", "-p", sentinel.rsplit("/", 1)[0])
        marker = output / "upgrade-integrity.txt"
        marker.write_text("keep-this-file\n")
        adb("push", str(marker), sentinel)
        install(universal, PACKAGE)
        launch(output, "universal")
        if api == 33:
            explore(device)
        install(native, PACKAGE)
        launch(output, "x86_64")
        assert adb("shell", "cat", sentinel).strip() == b"keep-this-file"
        if api == 33:
            device.screen("restored")
            device.tap("Settings")
            device.screen("preferences")
            assert device.find("Dark") is not None
            device.tap("Downloads")
            archive_offline(device, PACKAGE)
        adb("shell", "am", "start", "-W", "-a", "android.intent.action.SEND", "-t", "text/plain",
            "--es", "android.intent.extra.TEXT", "https://e-hentai.org/g/1001/1234567890/", "-p", PACKAGE)
        screen(output, "share", "1234567890")
        details = adb("shell", "dumpsys", "package", PACKAGE)
        for pattern in (f"targetSdk={info['targetSdk']}", f"versionCode={info['versionCode']}"):
            assert pattern.encode() in details
        profile = adb("shell", "am", "broadcast", "-a", "androidx.profileinstaller.action.INSTALL_PROFILE",
                      "-n", PACKAGE + "/androidx.profileinstaller.ProfileInstallReceiver").decode()
        assert re.search(r"Broadcast completed: result=1\b", profile), profile
        assert adb("shell", "pidof", PACKAGE).strip()
        assert PACKAGE.encode() not in adb("logcat", "-d", "-b", "crash")
        print("Verified clean launch, reinstall/upgrade, app data, profile and share on API", api)
    finally:
        device.finish()


if __name__ == "__main__":
    main()
