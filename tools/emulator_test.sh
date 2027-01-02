#!/usr/bin/env bash
# Real patched-app run on a CI emulator. Captures screenshots, view
# hierarchy dumps and logcat at each step into evidence/.
set -u
cd "$(dirname "$0")/.."
mkdir -p evidence
PKG=com.facebook.aura

adb wait-for-device
adb shell getprop ro.build.version.release
adb shell getprop ro.product.cpu.abi

echo "=== install patched apk ==="
adb install -r evidence/muse-patched.apk 2>&1 | tee evidence/install.txt
grep -q "^Success" evidence/install.txt || { echo "LOUD: patched apk install failed"; cat evidence/install.txt; exit 1; }
adb shell dumpsys package "$PKG" | grep -E "versionName|versionCode|primaryCpuAbi" | head -5

shot() {
  local name="$1"
  adb exec-out screencap -p > "evidence/$name.png" || true
  adb shell uiautomator dump /sdcard/window_dump.xml >/dev/null 2>&1 || true
  adb pull /sdcard/window_dump.xml "evidence/$name.xml" >/dev/null 2>&1 || true
  echo "captured $name"
}

adb shell settings put global hide_error_dialogs 1 || true
adb logcat -c || true

echo "=== launch main activity ==="
adb shell am start -n "$PKG/com.facebook.aura.main.AuraMainActivity" || true
sleep 20
shot 01-launch

echo "=== deeplink hatch://settings ==="
adb shell am start -a android.intent.action.VIEW -d "hatch://settings" "$PKG" || true
sleep 15
shot 02-settings-deeplink

echo "=== dismiss any ANR dialog, then tap settings gear ==="
adb shell input tap 540 1359 || true
sleep 3
adb shell input tap 972 210 || true
sleep 8
shot 02b-settings-gear

echo "=== scroll settings ==="
adb shell input swipe 540 1800 540 700 400 || true
sleep 4
shot 03-settings-scrolled
adb shell input swipe 540 1800 540 700 400 || true
sleep 4
shot 04-settings-scrolled2

echo "=== background/foreground cycle (bundle 1.4.21 recovery) ==="
adb shell input keyevent 3 || true
sleep 5
adb shell am start -n "$PKG/com.facebook.aura.main.AuraMainActivity" || true
sleep 10
shot 05-foreground-return

echo "=== process-death restore cycle (bundle 1.4.23) ==="
adb shell input keyevent 3 || true
sleep 5
adb shell am kill "$PKG" || true
sleep 3
adb shell am start -n "$PKG/com.facebook.aura.main.AuraMainActivity" || true
sleep 15
shot 06-process-death-return

echo "=== logcat ==="
adb logcat -d > evidence/logcat.txt || true
grep -i "MuseAutoApprove" evidence/logcat.txt || echo "NO MuseAutoApprove log lines"
grep "MusePhoneBrowser" evidence/logcat.txt || echo "NO MusePhoneBrowser log lines"
grep -q "MusePhoneBrowser.*engine init SUCCESS" evidence/logcat.txt || { echo "LOUD: phone browser engine init did not succeed in logcat"; exit 1; }
grep -q "desktop mode settings initialised" evidence/logcat.txt || { echo "LOUD: desktop mode settings did not initialise in logcat"; exit 1; }
grep -q "desktop mode settings row injected" evidence/logcat.txt || { echo "LOUD: desktop mode settings row not injected (settings screenshot must show the toggle row)"; exit 1; }
grep -q "phone browser session persistence installed" evidence/logcat.txt || { echo "LOUD: session persistence not installed in logcat"; exit 1; }
grep -q "foreground recovery installed" evidence/logcat.txt || { echo "LOUD: foreground recovery not installed in logcat"; exit 1; }
grep -q "FOREGROUND RECOVERY" evidence/logcat.txt || { echo "LOUD: foreground recovery did not run after background/foreground cycle"; exit 1; }
grep -q "browser recovery trigger=" evidence/logcat.txt || { echo "LOUD: no browser recovery trigger logged"; exit 1; }
grep "browser recovery trigger=" evidence/logcat.txt || true
grep "FOREGROUND RECOVERY" evidence/logcat.txt || true
grep -iE "browser_engine|local_browser|Split loaded for built-in|engine_not_installed" evidence/logcat.txt | head -40 || echo "NO browser engine log lines"
if grep -qE "Error loading downloadable module metadata|is not present in downloadable metadata map|VoltronMetadataAccessException" evidence/logcat.txt; then
  echo "LOUD: Voltron metadata load failed in logcat"; exit 1
fi
echo "=== extracted native libs ==="
APKPATH=$(adb shell pm path "$PKG" | head -1 | sed 's/^package://' | tr -d '\r')
LIBDIR="$(dirname "$APKPATH")/lib/arm64"
echo "apk=$APKPATH nativeLibDir=$LIBDIR"
adb shell ls "$LIBDIR" 2>&1 | tee evidence/native-libs.txt || true
grep -q "libhatch_browser_core_uniffi.so" evidence/native-libs.txt || { echo "LOUD: engine .so not extracted to nativeLibraryDir"; exit 1; }
adb shell dumpsys package "$PKG" | grep -iE "split|browser" | head -20 || true
grep -iE "FATAL EXCEPTION|AndroidRuntime" evidence/logcat.txt | head -20 || true
ls -la evidence/
