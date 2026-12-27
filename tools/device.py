"""UI driver for disposable Android emulators with synthetic archives only."""
import re
import struct
import time
from pathlib import Path
from xml.etree import ElementTree

from smoke import adb


class Device:
    def __init__(self, output="checks"):
        self.out = Path(output)
        self.out.mkdir(parents=True, exist_ok=True)
        self.index = 0
        adb("shell", "svc", "wifi", "disable")
        adb("shell", "svc", "data", "disable")
        adb("logcat", "-c")
        self.width, self.height = struct.unpack_from("<II", adb("exec-out", "screencap"))

    def shot(self, name):
        (self.out / (name + ".png")).write_bytes(adb("exec-out", "screencap", "-p"))

    def screen(self, name, pause=1.2):
        time.sleep(pause)
        self.index += 1
        name = f"{self.index:02}-{name}"
        root = ElementTree.Element("hierarchy")
        for _ in range(3):
            adb("shell", "rm", "-f", "/sdcard/window.xml")
            adb("shell", "uiautomator", "dump", "/sdcard/window.xml", check=False)
            xml = adb("exec-out", "cat", "/sdcard/window.xml", check=False)
            if b"<hierarchy" in xml:
                (self.out / (name + ".xml")).write_bytes(xml)
                root = ElementTree.fromstring(xml)
                break
        self.shot(name)
        self.nodes = list(root.iter("node"))
        self.words = [n.get(k) for n in self.nodes for k in ("text", "content-desc") if n.get(k)]
        print(name, " | ".join(self.words)[:1100], flush=True)

    def find(self, *values, contains=False, last=False):
        for value in values:
            for n in (reversed(self.nodes) if last else self.nodes):
                for key in ("text", "content-desc", "resource-id"):
                    word = n.get(key, "").casefold()
                    if word == value.casefold() or (contains and value.casefold() in word):
                        return n
        return None

    def tap(self, *values, contains=False, optional=False, last=False):
        node = self.find(*values, contains=contains, last=last)
        if node is None:
            if optional:
                return False
            raise RuntimeError("Could not find: " + str(values))
        x, y, w, h = map(int, re.findall(r"\d+", node.get("bounds")))
        adb("shell", "input", "tap", str((x+w)//2), str((y+h)//2))
        return True

    def point(self, x, y):
        adb("shell", "input", "tap", str(int(x*self.width)), str(int(y*self.height)))

    def swipe(self, x, y, dx, dy):
        adb("shell", "input", "swipe", *[str(int(v*s)) for v, s in zip(
            (x, y, dx, dy), (self.width, self.height, self.width, self.height))], "480")

    def tree(self, name):
        self.screen("folders")
        if self.find(name) is None:
            if self.find("Show roots", "Open navigation drawer") is not None:
                self.tap("Show roots", "Open navigation drawer")
                self.screen("volumes")
            self.tap("sdk_gphone", "Internal storage", "Android SDK", "emulated", contains=True)
            self.screen("root")
        if self.find(name) is None:
            self.swipe(.6, .8, .6, .25)
            self.screen("more-folders")
        self.tap(name)
        self.screen("tree")
        self.tap("Use this folder")
        self.screen("grant")
        self.tap("Allow")

    def finish(self):
        (self.out / "runtime.txt").write_bytes(adb("logcat", "-d", "AndroidRuntime:E", "*:S", check=False))
