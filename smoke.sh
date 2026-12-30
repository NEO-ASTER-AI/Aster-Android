#!/usr/bin/env bash
# Run only on the temporary GitHub Actions runner with an empty emulator.
set -euo pipefail
export PATH="$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
export ANDROID_USER_HOME="$RUNNER_TEMP/aster-android"
export ANDROID_AVD_HOME="$ANDROID_USER_HOME/avd"
mkdir -p "$ANDROID_AVD_HOME"
image='system-images;android-35;google_apis;x86_64'
sdkmanager "$image" emulator
if [[ ! -w /dev/kvm ]]; then sudo chown "$(id -un)" /dev/kvm; fi
avdmanager create avd -n aster -p "$ANDROID_AVD_HOME/aster.avd" -k "$image" -d pixel_6 <<<no
# The Pixel 6 profile reserves 6 GiB of userdata by default, even with -partition-size.
config="$ANDROID_AVD_HOME/aster.avd/config.ini"
sed -i -E '/^disk\.dataPartition\.size[[:space:]]*=/d' "$config"
printf '\ndisk.dataPartition.size=2048M\n' >> "$config"
# Ensure both SDK tools resolve the same AVD registry across command-line tools versions.
if [[ ! -f $ANDROID_AVD_HOME/aster.ini ]]; then
  test -s "$ANDROID_AVD_HOME/aster.avd/config.ini"
  printf 'avd.ini.encoding=UTF-8\npath=%s/aster.avd\ntarget=android-35\n' "$ANDROID_AVD_HOME" > "$ANDROID_AVD_HOME/aster.ini"
fi
emulator -list-avds | grep -Fx aster
df -h "$HOME"
adb start-server
emulator -accel-check
emulator -avd aster -no-window -no-audio -no-snapshot -no-boot-anim \
    -gpu swiftshader -no-metrics -camera-back none -camera-front none \
    -cores 2 -memory 2048 -partition-size 2048 > emulator.log 2>&1 &
pid=$!
cleanup() {
  result=$?
  if (( result != 0 )); then
    tail -100 emulator.log
    adb devices
    timeout 5 adb logcat -d -b crash -t 40 || true
  fi
  kill "$pid" 2>/dev/null || true
}
trap cleanup EXIT
for _ in $(seq 1 120); do
  kill -0 "$pid" || exit 1
  if timeout 5 adb shell getprop sys.boot_completed 2>/dev/null | grep -q 1; then break; fi
  sleep 2
done
adb shell getprop sys.boot_completed | grep -q 1
adb shell input keyevent KEYCODE_WAKEUP
adb shell wm dismiss-keyguard
adb install apps/android/build/outputs/apk/debug/*.apk
adb shell am start -W -n io.github.neoasterai.aster/ai.aster.remote.MainActivity
sleep 6
mkdir -p screens
adb exec-out screencap -p > screens/login.png
adb shell uiautomator dump /sdcard/login.xml
adb pull /sdcard/login.xml login.xml
link='aster://pair?id=00000000-0000-4000-8000-000000000000&code=009811&host=https%3A%2F%2Fexample.org'
adb shell am start -W -a android.intent.action.VIEW -d "'$link'" -p io.github.neoasterai.aster
sleep 1
adb exec-out screencap -p > screens/pairing.png
adb shell uiautomator dump /sdcard/pair.xml
adb pull /sdcard/pair.xml pair.xml
grep -q 申请配对 pair.xml
! grep -q 确认配对主机 pair.xml
python3 - <<'PY'
import re, subprocess, time, xml.etree.ElementTree as ET
package = "io.github.neoasterai.aster"
def tap(node):
    x, y, w, h = map(int, re.findall(r"\d+", node.get("bounds")))
    subprocess.run(["adb", "shell", "input", "tap", str((x+w)//2), str((y+h)//2)], check=True)
def dump(name):
    subprocess.run(["adb", "shell", "uiautomator", "dump", "/sdcard/"+name], check=True)
    subprocess.run(["adb", "pull", "/sdcard/"+name, name], check=True, stdout=subprocess.DEVNULL)
    return ET.parse(name)
tree = ET.parse("pair.xml")
fields = [n for n in tree.iter("node") if n.get("package") == package and n.get("class") == "android.widget.EditText"]
assert len(fields) == 3, len(fields)
tap(fields[-1])
subprocess.run(["adb", "shell", "input", "text", "Scanner"], check=True)
subprocess.run(["adb", "shell", "input", "keyevent", "KEYCODE_BACK"], check=True)
time.sleep(.5)
tree = dump("pair-filled.xml")
tap(next(n for n in tree.iter("node") if n.get("text") == "申请配对"))
time.sleep(.5)
tree = dump("pair-confirm.xml")
assert any(n.get("text") == "https://example.org" for n in tree.iter("node"))
subprocess.run(["adb", "shell", "input", "keyevent", "KEYCODE_BACK"], check=True)
PY
adb shell pidof io.github.neoasterai.aster
adb shell cmd uimode night yes
sleep 5
adb exec-out screencap -p > screens/dark.png
adb shell cmd uimode night no
sleep 2
python3 tests/mobile_fixture.py android
