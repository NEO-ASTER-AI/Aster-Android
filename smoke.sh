#!/usr/bin/env bash
# Run only on the temporary GitHub Actions runner with an empty emulator.
set -euo pipefail
export PATH="$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
image='system-images;android-35;google_apis;x86_64'
sdkmanager "$image" emulator
if [[ ! -w /dev/kvm ]]; then sudo chown "$(id -un)" /dev/kvm; fi
avdmanager create avd -n aster -k "$image" -d pixel_6 <<<no
emulator -avd aster -no-window -no-audio -no-snapshot -no-boot-anim -gpu swiftshader_indirect > emulator.log 2>&1 &
pid=$!
trap 'kill "$pid" 2>/dev/null || true' EXIT
timeout 200 adb wait-for-device
for _ in $(seq 1 100); do
  if adb shell getprop sys.boot_completed | grep -q 1; then break; fi
  sleep 2
done
adb shell getprop sys.boot_completed | grep -q 1
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb install apps/android/build/outputs/apk/debug/*.apk
adb shell am start -W -n io.github.neoasterai.aster/ai.aster.remote.MainActivity
sleep 4
mkdir -p screens
adb exec-out screencap -p > screens/login.png
adb shell uiautomator dump /sdcard/login.xml
adb pull /sdcard/login.xml login.xml
python3 - <<'PY'
import re, subprocess, xml.etree.ElementTree as ET
tree = ET.parse("login.xml")
tabs = {n.get("text"): n for n in tree.iter("node")}
assert "连接工作区" in tabs
x, y, w, h = map(int, re.findall(r"\d+", tabs["邀请配对"].get("bounds")))
subprocess.run(["adb", "shell", "input", "tap", str((x+w)//2), str((y+h)//2)], check=True)
PY
sleep 1
adb exec-out screencap -p > screens/pairing.png
adb shell uiautomator dump /sdcard/pair.xml
adb pull /sdcard/pair.xml pair.xml
grep -q 申请配对 pair.xml
adb shell pidof io.github.neoasterai.aster
