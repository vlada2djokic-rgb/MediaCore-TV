#!/usr/bin/env bash
# Starts the app on an Android TV emulator of the given version and checks that YouTube can be read there.
set -euo pipefail
api=$1
export PATH="$ANDROID_HOME/emulator:$ANDROID_HOME/platform-tools:$ANDROID_HOME/cmdline-tools/latest/bin:$PATH"
image="system-images;android-$api;android-tv;x86"
app=rs.mediacore.tv.test
sudo chown "$USER" /dev/kvm
trap 'echo "::error title=Android TV API $api::Line $LINENO failed. $(tail -n 3 "$log_now" | tr -d "\r" | tr "\n" " ")"' ERR
log_now=sdk-setup.log
# "yes" ends with an error when sdkmanager stops reading, and that is fine.
{ yes 2>/dev/null || true; } | sdkmanager --install emulator platform-tools "$image" > sdk-setup.log 2>&1
export ANDROID_AVD_HOME="$HOME/.android/avd"
mkdir -p "$ANDROID_AVD_HOME"
log_now=avd.log
echo no | avdmanager create avd --name tv --package "$image" --device tv_1080p --force --path "$ANDROID_AVD_HOME/tv.avd" > avd.log 2>&1
printf "avd.ini.encoding=UTF-8\npath=%s\ntarget=android-%s\n" "$ANDROID_AVD_HOME/tv.avd" "$api" > "$ANDROID_AVD_HOME/tv.ini"
log_now=emulator.log
adb start-server
emulator @tv -no-snapshot -no-window -no-audio -gpu swiftshader -no-boot-anim -cores 2 -memory 2560 > emulator.log 2>&1 &
pid=$!
trap 'kill "$pid" || true' EXIT
timeout 180 adb wait-for-device
booted=
for i in $(seq 1 180); do [[ "$(timeout 5 adb shell getprop sys.boot_completed | tr -d '\r')" == 1 ]] && { booted=yes; break; }; sleep 2; done
[[ -n "$booted" ]] || { echo "::error title=Android TV API $api::The emulator did not start in time."; exit 1; }
kill -0 "$pid" || { tail -40 emulator.log; exit 1; }
# Right after the start the emulator can be too busy to install anything, so one more try is allowed.
put() { log_now=install.log; timeout 150 adb install -r "$1" > install.log 2>&1 || { cat install.log; echo "Trying once more"; sleep 20; timeout 150 adb install -r "$1" > install.log 2>&1; }; }
for i in $(seq 1 30); do timeout 5 adb shell pm path android 2>/dev/null | grep -q package && break; sleep 2; done
put build/outputs/apk/release/*.apk
shot() { adb exec-out screencap -p > "tv-$api-$1.png" || true; }
say() { echo "::notice title=Android TV API $api::$1"; }
# Tests of parts that exist only on a television: its home screen row, profiles and the code for the phone.
log_now=device.log
for f in check/debug/*.apk check/androidTest/debug/*.apk; do put "$f"; done
timeout 120 adb shell am instrument -w rs.mediacore.tv.check/androidx.test.runner.AndroidJUnitRunner > device.log 2>&1 || true
cat device.log
grep -q '^OK (' device.log || { echo "::error title=Android TV API $api::$(grep -m3 -E '^[0-9]+\)|Error|Exception|failed' device.log | tr -d '\r' | tr '\n' ' ')"; exit 1; }
say "Device tests: $(grep -m1 '^OK (' device.log | tr -d '\r')$(grep -q 'assumption' device.log && echo ', one skipped')"
adb uninstall rs.mediacore.tv.check; adb uninstall rs.mediacore.tv
log_now=emulator.log
adb logcat -c || true
adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LEANBACK_LAUNCHER -n $app/rs.mediacore.tv.Main
for i in $(seq 1 45); do adb logcat -d -s MediaCoreTV:V | grep -qE 'Row YouTube:.*: [1-9]' && break; sleep 2; done
sleep 4
# The first screen asks who is watching.
shot who
adb shell input keyevent 23
sleep 4
shot home
say "Rows: $(adb logcat -d -s MediaCoreTV:V | grep -c 'Row YouTube:' || true). First: $(adb logcat -d -s MediaCoreTV:V | grep -m1 -o 'Row YouTube:.*' | tr -d '\r' || true)"
adb forward tcp:8765 tcp:8765
# The whole answer is read first: grep in a pipe would stop curl in the middle, and that counts as an error.
opened=
for i in 1 2 3; do
  hello=$(curl -s -m 10 http://127.0.0.1:8765/hello || true)
  web=$(curl -s -m 10 http://127.0.0.1:8765/ || true)
  [[ "$hello" == *session* && "$web" == *'id="search"'* && "$web" == *'</html>'* ]] && { opened=yes; break; }
  sleep 3
done
[[ -n "$opened" ]] || { echo "::error title=Android TV API $api::The page for the phone does not open. Received ${#hello} and ${#web} characters."; exit 1; }
say "The page for the phone opens."
adb shell input keyevent 23
playing=
for i in $(seq 1 20); do
  sleep 2
  adb shell dumpsys media_session | grep -A20 "package=$app" | grep -qE 'state=(PLAYING\()?3' && { playing=yes; break; }
done
sleep 4
shot player
# The emulator's own programs crash too, for example its live channels app. Only lines of this app count.
mine() { awk -v app="$app" '{ line[NR] = $0; if ($0 ~ /AndroidRuntime/ && index($0, "Process: " app ",")) ours[$3] = 1 } END { for (i = 1; i <= NR; i++) { split(line[i], f, " "); if (line[i] !~ /AndroidRuntime/ || f[3] in ours) print line[i] } }'; }
all=$(adb logcat -d -s MediaCoreTV:V AndroidRuntime:E)
log=$(mine <<< "$all")
[[ "$all" == "$log" ]] || { echo "Crashes of other programs:"; grep AndroidRuntime <<< "$all" | grep -E 'FATAL|Process:' || true; }
echo "$log" | tail -60
if [[ -n "$playing" ]]; then say "The video plays."; else echo "::warning title=Android TV API $api::The video did not start. $(echo "$log" | grep -oE '[A-Za-z.]+(Exception|Error)[^)]{0,120}' | tail -1 | tr -d '\r')"; fi
# A missing function is a mistake in the build. No answer from YouTube on a build server is not.
if echo "$log" | grep -qE 'NoSuchMethodError|NoClassDefFoundError|NoSuchFieldError|FATAL EXCEPTION'; then echo "::error title=Android TV API $api::$(echo "$log" | grep -m1 -E 'NoSuchMethodError|NoClassDefFoundError|NoSuchFieldError|FATAL EXCEPTION' | tr -d '\r')"; exit 1; fi
if ! echo "$log" | grep -qE 'Row YouTube:.*: [1-9]'; then echo "::warning title=Android TV API $api::YouTube rows are empty."; fi
