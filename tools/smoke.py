"""Offline install/share checks. Run only on a disposable Android emulator."""
import argparse
import hashlib
import re
import xml.etree.ElementTree as ET
from pathlib import Path
import subprocess
import time

def adb(*args, check=True):
    return subprocess.run(["adb", *args], stdout=subprocess.PIPE, check=check, timeout=150).stdout

def offline():
    """Some old AVDs report sys.boot_completed before Wi-Fi/telephony are ready."""
    oreo = adb("shell", "getprop", "ro.build.version.sdk").strip() == b"26"
    if oreo:
        # Oreo emulators can report an active cellular default even after svc
        # data disable. Disable the emulated radio and await the OS state too.
        adb("emu", "gsm", "data", "off", check=False)
        adb("shell", "settings", "put", "global", "airplane_mode_on", "1", check=False)
        adb("shell", "am", "broadcast", "-a", "android.intent.action.AIRPLANE_MODE",
            "--ez", "state", "true", check=False)
        if adb("shell","settings","get","global","wifi_on",check=False).strip() == b"1":
            # On an Oreo AVD svc can report 137 without ever changing Wi-Fi.
            # Use Android's own Settings switch and still verify the default route.
            adb("shell","am","start","-W","-a","android.settings.WIFI_SETTINGS")
            try:
                for _ in range(3):
                    time.sleep(1)
                    adb("shell","uiautomator","dump","/sdcard/wifi.xml",check=False)
                    xml = adb("exec-out","cat","/sdcard/wifi.xml",check=False)
                    if not xml.startswith(b"<?xml"):
                        print("Wi-Fi settings not ready", flush=True)
                        continue
                    switches = [n for n in ET.fromstring(xml).iter("node")
                                if n.get("class") == "android.widget.Switch"]
                    if switches:
                        switch = switches[0]
                        print("Wi-Fi toggle initially checked:", switch.get("checked"), flush=True)
                        if switch.get("checked") == "true":
                            x,y,u,v = map(int, re.findall(r"\d+", switch.get("bounds")))
                            adb("shell","input","tap",str((x+u)//2),str((y+v)//2))
                            time.sleep(2)
                        break
            finally:
                adb("shell","input","keyevent","KEYCODE_HOME",check=False)
    needs = {"wifi": "wifi_on", "data": "mobile_data"}
    for attempt in range(8):
        success = True
        for service, setting in needs.items():
            if oreo and adb("shell","settings","get","global",setting,check=False).strip() == b"0":
                continue
            try:
                adb("shell", "svc", service, "disable")
            except subprocess.CalledProcessError:
                # API 26 can terminate svc on exit. Check the actual state.
                if adb("shell", "settings", "get", "global", setting, check=False).strip() != b"0":
                    success = False
        time.sleep(1.5)
        status = adb("shell", "dumpsys", "connectivity", check=False).decode(errors="replace")
        state = re.search(r"Active default network:\s*([^\s]+)", status, re.I)
        if oreo:
            settings = [adb("shell","settings","get","global",key,check=False).decode().strip()
                        for key in ("airplane_mode_on","wifi_on","mobile_data")]
            print("Oreo airplane, Wi-Fi, data:", settings, "active:", state[1] if state else "unreported", flush=True)
        if state and state[1].lower().strip("()") in ("none", "null", "-1"):
            print("No active default network", flush=True)
            return
        if success and not state:
            print("Guest Wi-Fi and mobile data disabled", flush=True)
            return
    raise RuntimeError("Emulator network could not be disabled")

def screen(out, name, needle):
    deadline = time.monotonic() + 55
    while time.monotonic() < deadline:
        adb("shell", "uiautomator", "dump", "/sdcard/window.xml", check=False)
        xml = adb("exec-out","cat","/sdcard/window.xml",check=False)
        (out / (name+".xml")).write_bytes(xml)
        if needle.encode() in xml:
            (out / (name+".png")).write_bytes(adb("exec-out", "screencap", "-p"))
            return ET.fromstring(xml)
        time.sleep(1)
    (out / (name+".png")).write_bytes(adb("exec-out", "screencap", "-p"))
    raise RuntimeError("Screen not found: "+name)

def tap(root, label):
    for n in root.iter():
        if label in (n.get('text'), n.get('content-desc')):
            x, y, w, h = map(int, re.findall(r'\d+', n.attrib['bounds']))
            adb("shell", "input", "tap", str((x+w)//2), str((y+h)//2))
            return
    raise RuntimeError("Button not found: " + label)

def install(apk, package):
    digest = hashlib.sha256(apk.read_bytes()).hexdigest()
    message = adb("install", "-r", "-g", str(apk)).decode()
    assert "Success" in message, message
    installed = adb("shell","pm","path",package).decode().strip().splitlines()[0].removeprefix("package:")
    assert adb("shell","sha256sum",installed).decode().split()[0] == digest
    print("On-device APK SHA-256 verified", apk.name, digest)

def main():
    p=argparse.ArgumentParser()
    p.add_argument("--apk",type=Path,required=True)
    p.add_argument("--package",default="com.hycnyl.ehbinder")
    p.add_argument("--upgrade",type=Path)
    p.add_argument("--out",type=Path,default=Path("checks"))
    args=p.parse_args()
    app=args.package
    output=args.out
    output.mkdir(parents=True,exist_ok=True)
    offline()
    adb("logcat","-c",check=False)
    try:
        install(args.apk,app)
        adb("shell","am","start","-W","-n",app+"/com.hycnyl.ehbinder.MainActivity")
        downloads = screen(output,"downloads","Add gallery")
        tap(downloads,"Batch")
        batch = screen(output,"batch","Choose files")
        tap(batch,"Downloads")
        screen(output,"back","Add gallery")
        if args.upgrade:
            install(args.upgrade,app)
            adb("shell","am","start","-W","-n",app+"/com.hycnyl.ehbinder.MainActivity")
            screen(output,"reinstall","Add gallery")
        adb("shell","am","start","-W","-a","android.intent.action.SEND","-t","text/plain",
            "--es","android.intent.extra.TEXT","https://e-hentai.org/g/1001/1234567890/", "-p",app)
        screen(output,"share","1234567890")
        assert adb("shell","pidof",app).strip()
        print("Offline launch and in-place ACTION_SEND verified")
    finally:
        (output/"runtime.txt").write_bytes(adb("logcat","-d","AndroidRuntime:E","*:S",check=False))

if __name__=="__main__":
    main()
