#!/usr/bin/env bash
set -uo pipefail
adb="${ANDROID_HOME:-$ANDROID_SDK_ROOT}/platform-tools/adb"
app="${APP_ID:?}"
activity="${APP_ACTIVITY:?}"
perf="${app}.perf"
out="${PERF_OUT:?}"
apks="${PERF_APKS:?}"
device="${PERF_DEVICE:?}"
seed="${INTERVIEW_SEED:?}"
variants="${PERF_VARIANTS:?}"
cold_n="${PERF_COLD:-8}"
warm_n="${PERF_WARM:-5}"
mkdir -p "$out"
csv="$out/startup-$device.csv"
echo "device,variant,compile,kind,iter,launch_state,total_ms,wait_ms" > "$csv"

"$adb" root > /dev/null 2>&1 || true
sleep 3
"$adb" wait-for-device
"$adb" logcat -G 16M || true
"$adb" shell settings put global hide_error_dialogs 1 || true
if [ "$device" = "tablet" ]; then
  "$adb" shell wm size 2560x1600
  "$adb" shell wm density 320
fi
sleep 3
"$adb" reverse tcp:8000 tcp:8000
"$adb" reverse tcp:9000 tcp:9000
if [ "${PERF_ASR:-0}" = "1" ] && [ -d "${ASR_STAGE:-/nonexistent}" ]; then
  "$adb" push "$ASR_STAGE" /data/local/tmp/ > /dev/null
  "$adb" shell chmod -R 755 /data/local/tmp/dwasr
fi
"$adb" shell getprop ro.build.version.sdk > "$out/device-$device.txt"
"$adb" shell wm size >> "$out/device-$device.txt"
"$adb" shell wm density >> "$out/device-$device.txt"
"$adb" shell cat /proc/cpuinfo | grep -m1 "model name" >> "$out/device-$device.txt" || true
"$adb" shell nproc >> "$out/device-$device.txt" || true
"$adb" shell cat /proc/meminfo | head -3 >> "$out/device-$device.txt" || true

token=$(python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); print(d["tokens"]["admin"])' "$seed")
user=$(curl -fsS -H "Authorization: Bearer $token" http://127.0.0.1:8000/api/me)
user_b64=$(printf '%s' "$user" | base64 -w0)

sign_in() {
  "$adb" shell "am broadcast -n $app/.perf.PerfSignInReceiver --es token '$token' --es user \"\$(echo $user_b64 | base64 -d)\"" > "$out/signin-$device.txt" 2>&1
  cat "$out/signin-$device.txt"
  sleep 3
  "$adb" shell am force-stop "$app"
}

launch() {
  "$adb" shell am start -W -n "$app/$activity" 2>&1 | tr -d '\r'
}

record() {
  local variant="$1" compile="$2" kind="$3" iter="$4" text="$5"
  local state total wait
  state=$(printf '%s\n' "$text" | awk -F': ' '/LaunchState/{print $2}')
  total=$(printf '%s\n' "$text" | awk -F': ' '/TotalTime/{print $2}')
  wait=$(printf '%s\n' "$text" | awk -F': ' '/WaitTime/{print $2}')
  echo "$device,$variant,$compile,$kind,$iter,${state:-?},${total:-},${wait:-}" >> "$csv"
}

startup_round() {
  local variant="$1" compile="$2"
  local i text
  for i in $(seq 1 "$cold_n"); do
    "$adb" shell am force-stop "$app"
    "$adb" shell "sync; echo 3 > /proc/sys/vm/drop_caches" > /dev/null 2>&1 || true
    sleep 2
    text=$(launch)
    record "$variant" "$compile" cold "$i" "$text"
    sleep 4
  done
  for i in $(seq 1 "$warm_n"); do
    "$adb" shell input keyevent KEYCODE_BACK
    sleep 1
    "$adb" shell input keyevent KEYCODE_BACK
    sleep 2
    text=$(launch)
    record "$variant" "$compile" warm "$i" "$text"
    sleep 3
  done
  for i in $(seq 1 "$warm_n"); do
    "$adb" shell input keyevent KEYCODE_HOME
    sleep 2
    text=$(launch)
    record "$variant" "$compile" hot "$i" "$text"
    sleep 2
  done
  "$adb" shell dumpsys meminfo "$app" > "$out/meminfo-$device-$variant-$compile.txt" 2>&1 || true
}

instrument() {
  local variant="$1" class="$2" tag="$3"
  "$adb" shell "am instrument -w -r -e class $class -e perfTarget $app -e perfDevice $device -e perfVariant $variant -e perfToken '$token' -e additionalTestOutputDir /sdcard/Android/media/$perf/additional_test_output -e androidx.benchmark.suppressErrors EMULATOR,LOW-BATTERY,UNLOCKED,DEBUGGABLE,NOT-PROFILEABLE,ACTIVITY-MISSING $perf/androidx.test.runner.AndroidJUnitRunner" > "$out/instrument-$device-$variant-$tag.txt" 2>&1
  tail -n 15 "$out/instrument-$device-$variant-$tag.txt"
}

compile_state() {
  "$adb" shell dumpsys package dexopt 2>/dev/null | grep -A6 "\[$app\]" | head -8 >> "$out/dexopt-$device.txt" || true
}

first=1
for variant in $variants; do
  echo "::group::$variant on the $device"
  "$adb" uninstall "$app" > /dev/null 2>&1 || true
  "$adb" uninstall "$perf" > /dev/null 2>&1 || true
  "$adb" install -r -t "$apks/app-$variant.apk" || { echo "::error::install $variant failed"; echo "::endgroup::"; continue; }
  "$adb" install -r -t "$apks/perf-$variant.apk" || true
  for permission in RECORD_AUDIO POST_NOTIFICATIONS ACCESS_LOCAL_NETWORK ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION CAMERA; do
    "$adb" shell pm grant "$app" "android.permission.$permission" > /dev/null 2>&1 || true
  done
  "$adb" shell pm grant "$perf" android.permission.ACCESS_LOCAL_NETWORK > /dev/null 2>&1 || true
  echo "after install" >> "$out/dexopt-$device.txt"; compile_state

  "$adb" shell am force-stop "$app"
  "$adb" shell pm clear "$app" > /dev/null 2>&1 || true
  for i in 1 2 3; do
    "$adb" shell am force-stop "$app"
    "$adb" shell "sync; echo 3 > /proc/sys/vm/drop_caches" > /dev/null 2>&1 || true
    sleep 2
    text=$(launch)
    record "$variant" "install-signed-out" cold "$i" "$text"
    sleep 4
  done
  "$adb" exec-out screencap -p > "$out/screen-$device-$variant-signed-out.png" || true
  sign_in

  "$adb" shell cmd package compile -m verify -f "$app" > /dev/null 2>&1 || true
  echo "verify" >> "$out/dexopt-$device.txt"; compile_state
  startup_round "$variant" verify
  "$adb" exec-out screencap -p > "$out/screen-$device-$variant-home.png" || true

  instrument "$variant" "$perf.FlowTimings" flows-verify

  for i in 1 2 3; do launch > /dev/null; sleep 4; "$adb" shell input keyevent KEYCODE_BACK; sleep 1; done
  pid=$("$adb" shell pidof "$app" | tr -d '\r')
  [ -n "$pid" ] && "$adb" shell kill -s SIGUSR1 "$pid" || true
  sleep 5
  "$adb" shell ls -l "/data/misc/profiles/cur/0/$app/" >> "$out/dexopt-$device.txt" 2>&1 || true
  "$adb" shell cmd package compile -m speed-profile -f "$app" > /dev/null 2>&1 || true
  echo "speed-profile" >> "$out/dexopt-$device.txt"; compile_state
  startup_round "$variant" speed-profile
  instrument "$variant" "$perf.FlowTimings" flows-profile

  "$adb" shell cmd package compile -m speed -f "$app" > /dev/null 2>&1 || true
  echo "speed" >> "$out/dexopt-$device.txt"; compile_state
  startup_round "$variant" speed

  if [ "$first" = "1" ]; then
    instrument "$variant" "$perf.NetworkTimings" network
    instrument "$variant" "$perf.EngineTimings" engine
    if [ "${PERF_ASR:-0}" = "1" ]; then instrument "$variant" "$perf.AsrTimings" asr; fi
    instrument "$variant" "$perf.StartupMacro" macro
    first=0
  fi
  "$adb" shell cmd package compile -m verify -f "$app" > /dev/null 2>&1 || true
  "$adb" pull "/sdcard/Android/data/$perf/files/perf" "$out/" > /dev/null 2>&1 || true
  "$adb" pull "/sdcard/Android/media/$perf/additional_test_output" "$out/macro-$device-$variant" > /dev/null 2>&1 || true
  echo "::endgroup::"
done
"$adb" logcat -d -v time -s PERFBENCH ActivityTaskManager:I AndroidRuntime:E > "$out/logcat-$device.txt" 2>&1 || true
"$adb" shell wm size reset || true
"$adb" shell wm density reset || true
column -s, -t < "$csv" | head -200
exit 0
