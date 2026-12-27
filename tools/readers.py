"""Open an EhBinder-produced archive in pinned public readers on a fresh offline AVD."""
from pathlib import Path
import struct
import sys
import time
import zipfile

from device import Device
from smoke import adb, install

sample = Path("books/local/1234567-Binder Sample/1234567.cbz")
colors = [(255, 221, 209), (186, 240, 219), (227, 223, 255)]


def match_page(device, page, attempts=6):
    expected = colors[page-1]
    for _ in range(attempts):
        time.sleep(1)
        data = adb("exec-out", "screencap")
        width, height, fmt = struct.unpack_from("<III", data)
        pixels = data[-width * height * (3 if fmt == 3 else 4):]
        count = max(pixels.count(bytes(expected)), pixels.count(bytes(expected[::-1])))
        if count > width * height // 10:
            device.shot(f"rendered-{page}")
            print("Verified page", page, "from", count, "matching pixels", flush=True)
            return True
    return False


def check_pages(d):
    if not match_page(d, 1):
        d.screen("first-page")
        raise AssertionError("First page did not render")
    direction = 1
    for page in (2, 3):
        def turn():
            d.swipe(.5 - .33 * direction, .53, .5 + .33 * direction, .53)
        turn()
        if not match_page(d, page, 3):
            d.screen("page-turn")
            direction *= -1
            turn()
            if not match_page(d, page):
                d.screen("page-error")
                raise AssertionError("Page out of sequence: " + str(page))
    d.screen("last-page")
    print("JPEG, WebP and PNG displayed in order")


def revived(d):
    package = "moe.hycnyl.ehviewer"
    activity = package + "/com.hippo.ehviewer.ui.MainActivity"
    install(Path("reader.apk"), package)
    adb("shell", "am", "start", "-W", "-n", activity)
    d.screen("launch", 3)
    for i in range(3):
        if not d.tap("Open settings", optional=True):
            break
        time.sleep(1.5)
        adb("shell", "input", "keyevent", "KEYCODE_BACK")
        d.screen("setup")
    if d.tap("Guest mode", optional=True):
        d.screen("guest", 2)
    # Same FileProvider as the upstream smoke test. Only copy the self-contained CBZ.
    cache = f"/sdcard/Android/data/{package}/cache"
    adb("shell", "mkdir", "-p", cache)
    adb("push", str(sample), cache + "/1234567.cbz")
    uri = f"content://{package}.fileprovider/copy/1234567.cbz"
    adb("shell", "am", "start", "-W", "-n", activity, "-a", "android.intent.action.VIEW",
        "-d", uri, "-t", "application/vnd.comicbook+zip")
    d.screen("reader", 3)
    check_pages(d)


def mihon(d):
    package = "app.mihon"
    install(Path("reader.apk"), package)
    adb("shell", "mkdir", "-p", "/sdcard/Mihon")
    adb("push", str(sample.parents[1]), "/sdcard/Mihon/")
    adb("shell", "am", "start", "-W", "-n", package + "/eu.kanade.tachiyomi.ui.main.MainActivity")
    d.screen("theme", 3)
    d.tap("Next")
    d.screen("storage")
    d.tap("Select a folder")
    d.tree("Mihon")
    d.screen("granted")
    d.tap("Next")
    d.screen("permissions")
    d.tap("Next")
    d.screen("guides")
    d.tap("Get started")
    d.screen("library", 3)
    if d.tap("Not now", optional=True):
        d.screen("library")
    d.tap("Browse")
    d.screen("sources")
    d.tap("Local source")
    d.screen("local", 3)
    d.tap("Binder Sample", contains=True)
    d.screen("series", 3)
    if d.tap("More", optional=True):
        d.screen("metadata")
    assert d.find("River", contains=True) is not None
    assert d.find("group:Studio", contains=True) is not None
    assert d.find("1 chapter", contains=True) is not None
    assert "artist:River" in d.words and "other:sample" in d.words
    assert d.words.count("Binder Sample") == 2  # series heading and the only chapter
    d.tap("Binder Sample", last=True)
    d.screen("reader", 4)
    check_pages(d)


if __name__ == "__main__":
    with zipfile.ZipFile(sample) as z:
        assert z.namelist() == ["00000001.jpg", "00000002.webp", "00000003.png", "ComicInfo.xml", "gallery.json"]
        for entry, original in zip(z.infolist(), sorted(Path("app/src/test/resources/pages").glob("*"))):
            assert z.read(entry) == original.read_bytes()
    dev = Device()
    try:
        {"revived": revived, "mihon": mihon}[sys.argv[1]](dev)
    finally:
        dev.finish()
