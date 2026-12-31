#!/usr/bin/env bash
# 임시 에뮬레이터를 만들어 녹음, 강제 종료, 복구, 재생까지(--models 를 주면 모델 설치를) 확인하고 끈다. 내 AVD 목록에는 아무것도 남지 않는다.
#
#   scripts/android/verify_emulator.sh [37.0|34] [verify_device.sh 에 넘길 옵션...]
#
# 에뮬레이터의 마이크는 무음을 준다. 이 컴퓨터의 진짜 마이크는 켜지 않는다.
set -euo pipefail

readonly HERE="$(cd "$(dirname "$0")" && pwd)"
readonly SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
readonly ADB="$SDK/platform-tools/adb"
readonly API="${1:-37.0}"
[ $# -gt 0 ] && shift
[ $# -gt 0 ] || set -- --record
readonly IMAGE="system-images/android-$API/google_apis/arm64-v8a"
readonly BOOT_TIMEOUT_SECONDS=180

[ -d "$SDK/$IMAGE" ] || { echo "먼저 받아 주세요: sdkmanager '${IMAGE//\//;}'"; exit 2; }

port=""
for candidate in $(seq 5580 2 5680); do
  # 에뮬레이터는 port 와 port+1 을 쓴다. 둘 다 비어 있어야 다른 에뮬레이터와 부딪히지 않는다.
  if ! lsof -nP -iTCP:"$candidate" -iTCP:"$((candidate + 1))" -sTCP:LISTEN >/dev/null 2>&1; then
    port="$candidate"
    break
  fi
done
[ -n "$port" ] || { echo "빈 포트가 없습니다."; exit 2; }
readonly SERIAL="emulator-$port"

home="$(mktemp -d)"
emulator_pid=""
finish() {
  if [ -n "$emulator_pid" ]; then
    kill "$emulator_pid" 2>/dev/null || true
    wait "$emulator_pid" 2>/dev/null || true
  fi
  rm -rf "$home"
}
trap finish EXIT

# S24 Ultra 와 같은 세로 비율, 글자 크기.
mkdir "$home/check.avd"
cat >"$home/check.ini" <<INI
avd.ini.encoding=UTF-8
path=$home/check.avd
target=android-$API
INI
cat >"$home/check.avd/config.ini" <<INI
abi.type=arm64-v8a
hw.cpu.arch=arm64
hw.cpu.ncore=4
hw.ramSize=3072
hw.lcd.width=1080
hw.lcd.height=2340
hw.lcd.density=450
hw.keyboard=yes
hw.audioInput=yes
hw.audioOutput=yes
hw.gpu.enabled=yes
disk.dataPartition.size=6G
image.sysdir.1=$IMAGE/
tag.id=google_apis
INI

echo "Android $API 에뮬레이터를 $SERIAL 로 켭니다."
ANDROID_AVD_HOME="$home" QEMU_AUDIO_DRV=none "$SDK/emulator/emulator" -avd check -port "$port" \
  -no-window -no-snapshot -no-boot-anim -gpu swiftshader_indirect >"$home/emulator.log" 2>&1 &
emulator_pid=$!

for _ in $(seq "$BOOT_TIMEOUT_SECONDS"); do
  kill -0 "$emulator_pid" 2>/dev/null || { tail -20 "$home/emulator.log"; echo "에뮬레이터가 꺼졌습니다."; exit 1; }
  booted="$("$ADB" -s "$SERIAL" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r' || true)"
  [ "$booted" = 1 ] && break
  sleep 1
done
[ "$booted" = 1 ] || { echo "${BOOT_TIMEOUT_SECONDS}초 안에 켜지지 않았습니다."; exit 1; }

# 컴퓨터가 바쁘면 갓 켠 System UI 가 「응답 없음」 창을 띄워 앱을 가린다. 이 임시 기기에서만 그 창을 끈다.
"$ADB" -s "$SERIAL" shell settings put global hide_error_dialogs 1

"$HERE/verify_device.sh" -s "$SERIAL" "$@"
