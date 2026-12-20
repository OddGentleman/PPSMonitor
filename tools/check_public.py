"""Validate the actual Git index, including force-added files. No network or third-party imports."""
import hashlib
from pathlib import Path
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[1]
FILES = set("""
.gitattributes
.githooks/pre-commit
.gitignore
LICENSE
README.md
README.uk.md
CONTRIBUTING.md
CONTRIBUTING.uk.md
docs/installation.md
docs/installation.uk.md
docs/notifications.md
docs/notifications.uk.md
docs/ota.md
docs/ota.uk.md
docs/samsung-tv.md
docs/samsung-tv.uk.md
docs/images/power-history.png
docs/images/power-outage.png
docs/images/power-restored.png
docs/images/tv-dashboard.png
WiFi.cmd
alerts/CardData.cs
alerts/FossibotAlerts.csproj
alerts/LICENSE-notifier.txt
alerts/LiveCard.cs
alerts/Program.cs
alerts/build.ps1
alerts/grid.h
alerts/notify.h
alerts/tizen-manifest.xml
build.ps1
platformio.ini
requirements.lock
src/demand.h
src/history.h
src/icon.h
src/main.cpp
src/ota.cpp
src/ota.h
src/page.h
src/protocol.h
src/crypto.h
tests/Cards.cs
tests/Cards.csproj
tests/grid.cpp
tests/history.cpp
tests/ota.py
tests/page.cjs
tests/power.cjs
tests/protocol.cpp
tests/reception.cjs
tests/schedule.cjs
tests/test.ps1
tests/tv.py
tools/alert.py
tools/check_public.py
tools/icon.py
tools/lan.ps1
tools/ota.py
tools/usb.py
tools/wifi.py
tv/build.ps1
tv/config.xml.in
tv/dashboard.css.in
tv/icon.png
tv/power.js.in
tv/prepare.py
tv/reception.js.in
tv/schedule.html.in
tv/schedule.js.in
install.ps1
docs/android.md
docs/android.uk.md
docs/images/android-phone.png
android/build.ps1
android/phone.css.in
android/settings.gradle.kts
android/build.gradle.kts
android/gradle.properties
android/gradlew
android/gradlew.bat
android/gradle/wrapper/gradle-wrapper.jar
android/gradle/wrapper/gradle-wrapper.properties
android/app/build.gradle.kts
android/app/src/main/AndroidManifest.xml
android/app/src/main/java/ua/ppsmonitor/AlertOverlay.kt
android/app/src/main/java/ua/ppsmonitor/BleStation.kt
android/app/src/main/java/ua/ppsmonitor/Bluetti.kt
android/app/src/main/java/ua/ppsmonitor/BootReceiver.kt
android/app/src/main/java/ua/ppsmonitor/MainActivity.kt
android/app/src/main/java/ua/ppsmonitor/MonitorService.kt
android/app/src/main/java/ua/ppsmonitor/PowerHistory.kt
android/app/src/main/java/ua/ppsmonitor/Settings.kt
android/app/src/main/java/ua/ppsmonitor/SettingsActivity.kt
android/app/src/main/java/ua/ppsmonitor/Station.kt
android/app/src/main/res/drawable/banner.xml
android/app/src/main/res/drawable/ic_launcher.xml
android/app/src/main/res/drawable/ic_stat.xml
android/app/src/main/res/values/strings.xml
android/app/src/main/res/xml/network_security.xml
android/app/src/test/java/ua/ppsmonitor/BluettiTest.kt
android/app/src/main/java/ua/ppsmonitor/BluettiCrypto.kt
android/app/src/test/java/ua/ppsmonitor/BluettiCryptoTest.kt
android/app/src/main/java/ua/ppsmonitor/Alerts.kt
android/app/src/main/java/ua/ppsmonitor/OutageSchedule.kt
android/app/src/test/java/ua/ppsmonitor/AlertsTest.kt
android/app/src/main/java/ua/ppsmonitor/LanServer.kt
android/app/src/test/java/ua/ppsmonitor/LanServerTest.kt
""".split())
ASSETS = {
    "docs/images/power-history.png": "89f8cc8a5065afd0e6c25b2138147bd263488402eacb4b072c6f2e7095773a7d",
    "docs/images/power-outage.png": "3a47254556e8ddac9aed0e717abbae5506335cd06df414677aa9428322c2a5fc",
    "docs/images/power-restored.png": "42f67fbf2b416cc6ed8a73c0b2c4e953884b17a7c105487812e8e5066810e9fb",
    "docs/images/tv-dashboard.png": "64575bb2786d2315611cc930583d05728d2eca8093347354c0f040420390e15f",
    "tv/icon.png": "ded7f919efdd3e20f5db8ca6405761999d01b8236864e58d07ed0e22cbf641aa",
    "src/icon.h": "40169646447a07aa21c588b016cbade3281068d7f8a7e875913db341d50d26b7",
    "docs/images/android-phone.png": "044498f6a355bc4de4bfb14e09bdd8ce834f13d3db9f33888d87fcf47da4d141",
    "android/gradle/wrapper/gradle-wrapper.jar": "621008afc4f5d59357fcf06ffa644dd5aade5e091bdc363742710445f73cdaf8",
}
RULES = {
    "user path": r"(?i)(?:[a-z]:[\\/]+(?:users|documents and settings)[\\/]|/(?:home|Users)/[^\s/]+/|LAPTOP-[a-z0-9]{5,})",
    "email": r"[\w.+-]+@[\w.-]+\.[a-zA-Z]{2,}",
    "hardware ID": r"(?i)\b(?:[0-9a-f]{2}[:-]){5}[0-9a-f]{2}\b|\b[0-9a-f]{12}\b|\bPOWER-[0-9a-f]{4,}\b",
    "network address": r"(?<![\d.])(?!(?:192\.0\.2\.42|5\.0\.0\.14629)\b)(?:\d{1,3}\.){3}\d{1,3}\b|(?:10|192,\s*168|172,\s*(?:1[6-9]|2\d|3[01])),\s*\d{1,3},\s*\d{1,3}(?:,\s*\d{1,3})?(?=\s*\))",
    "key material": r"-----BEGIN [A-Z0-9 ]*(?:KEY|CERTIFICATE)|(?i:otaPublicKey|noticeKey)\s*\[[^\]]*\]\s*=\s*\{\s*\d",
    "token": r"(?:gh[pousr]_|github_pat_|xox[baprs]-|AKIA|sk-[A-Za-z0-9_-]{3})[A-Za-z0-9_-]{12,}|://[^/\s:@]+:[^/\s@]+@",
    "literal secret": r"""(?i)\b(?:pass(?:word)?|ssid|psk|api[_-]?key|token|secret|duid|serialnumber|wifi[_-]?pass)\b["']?\s*[:=]\s*["'][^"'\r\n]+["']""",
    "opaque value": r"(?<![\w])[A-Za-z0-9+/=_-]{48,}(?![\w])",
}

def git(*args):
    return subprocess.check_output(["git", *args], cwd=ROOT)

def issues(name, raw):
    if name in ASSETS:
        if hashlib.sha256(raw).hexdigest() != ASSETS[name]:
            yield "unexpected asset content"
        return
    try:
        text = raw.decode("utf8")
    except UnicodeError:
        yield "binary data"
        return
    if "\0" in text:
        yield "binary data"
    for n,line in enumerate(text.splitlines(),1):
        for label,pattern in RULES.items():
            if label=="opaque value" and (line.strip() in {
                    '"'+p+'": "'+h+'",' for p,h in ASSETS.items()
            } or line.strip() in FILES or line.strip().removeprefix("!/") in FILES
              or re.fullmatch(r'\s*var row="[uos]{48}";',line)):
                continue
            if re.search(pattern,line):
                yield f"{n}: {label}"

def main():
    errors=[]
    seen=set()
    for entry in git("ls-files","--stage","-z").split(b"\0"):
        if not entry:
            continue
        meta, path=entry.split(b"\t",1)
        mode,oid,stage=meta.split()
        name=path.decode("utf8","replace")
        if name not in FILES or stage!=b"0" or mode not in (b"100644",b"100755"):
            errors.append(f"{name!r}: unapproved file or mode")
            continue
        seen.add(name)
        raw=git("cat-file","blob",oid.decode("ascii"))
        errors.extend(f"{name}: {msg}" for msg in issues(name,raw))
    if FILES-seen:
        errors.append("Missing files: "+", ".join(sorted(FILES-seen)))
    for error in errors:
        print(error,file=sys.stderr)
    if errors:
        raise SystemExit(1)
    print(f"OK: checked {len(seen)} staged files")

if __name__=="__main__":
    main()
