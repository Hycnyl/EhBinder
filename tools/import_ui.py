"""Import a local ZIP through DocumentsUI and check its public CBZ, without a login."""
import hashlib
import json
from pathlib import Path
import time
from xml.etree import ElementTree
import zipfile

from device import Device
from smoke import adb


def archive_offline(d, package):
    original = d.out / "Book.zip"
    pages = sorted(Path("app/src/test/resources/pages").glob("*"))
    names = ["001_cover.jpg", "002_10.webp", "003_02.png"]
    metadata = {
        "schemaVersion": 1,
        "source": {"gid": 43210, "site": "e-hentai.org", "token": "9876541230", "archiveVersion": "org"},
        "gallery": {"gid": 43210, "title": "Offline", "filecount": 3, "tags": ["artist:Sky"]},
    }
    with zipfile.ZipFile(original, "w", zipfile.ZIP_DEFLATED) as z:
        for name, path in reversed(list(zip(names, pages))):
            z.writestr(name, path.read_bytes())
        z.writestr("gallery.json", json.dumps(metadata))
    remote = "/sdcard/AaFixture/Book.zip"
    adb("shell", "mkdir", "-p", "/sdcard/AaFixture", "/sdcard/AaBinderTest")
    adb("push", str(original), remote)
    adb("shell", "am", "force-stop", package)
    adb("shell", "am", "start", "-W", "-n", package+"/com.hycnyl.ehbinder.MainActivity")
    d.screen("downloads", 2)
    d.tap("Batch")
    d.screen("library")
    if d.tap("Choose library folder", optional=True):
        d.tree("AaBinderTest")
        d.screen("grant-complete", 2)
    assert d.find("AaBinderTest") is not None
    d.tap("Choose files", "Import")
    d.screen("picker")
    if d.find("Book.zip") is None and d.find("AaFixture") is None:
        if d.tap("Show roots", "Open navigation drawer", optional=True):
            d.screen("volume-list")
        # Both a breadcrumb and the drawer may have the volume name.
        d.tap("sdk_gphone", "Internal storage", "Android SDK", contains=True, last=True)
        d.screen("storage")
    if d.tap("AaFixture", optional=True):
        d.screen("file")
    d.tap("Book.zip", "Book")
    d.screen("imported", 2)
    if d.find("Start") is None and d.tap("Open", "Select", optional=True):
        d.screen("selected", 2)
    d.tap("Start")
    dest = "/sdcard/AaBinderTest/43210-Offline/43210.cbz"
    for _ in range(24):
        time.sleep(1)
        if dest.encode() in adb("shell", "ls", dest, check=False):
            break
    d.screen("archive-result", 2)
    adb("pull", dest, str(d.out/"Offline.cbz"))
    with zipfile.ZipFile(d.out/"Offline.cbz") as z:
        assert z.testzip() is None
        assert z.namelist() == ["00000001.jpg", "00000002.webp", "00000003.png", "ComicInfo.xml", "gallery.json"]
        for entry in z.infolist():
            assert not entry.flag_bits & 8 and entry.compress_type == zipfile.ZIP_STORED
        for entry, page in zip(z.infolist(), pages):
            assert z.read(entry) == page.read_bytes()
        assert json.loads(z.read("gallery.json"))["gallery"] == metadata["gallery"]
        info = ElementTree.fromstring(z.read("ComicInfo.xml"))
        assert info.findtext("Title") == "Offline" and info.findtext("Penciller") == "Sky"
    assert adb("shell", "sha256sum", remote).decode().split()[0] == hashlib.sha256(original.read_bytes()).hexdigest()
    print("Verified on-device offline import, foreground processing, page bytes, both metadata files and surviving original")


if __name__ == "__main__":
    device = Device("checks/local")
    try:
        archive_offline(device, "com.hycnyl.ehbinder.debug")
    finally:
        device.finish()
