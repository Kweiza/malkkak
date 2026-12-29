#!/bin/bash
# 모델을 Android 기기에 보내고 SHA-256 을 확인한다. 이미 확인한 모델이면 아무것도 하지 않는다.
#
#   ADB_SERIAL=<기기> scripts/asr/push_model.sh <모델.gguf> [기기 폴더]
#
# 무선 adb 는 몇 GB 를 보내다 자주 끊긴다. 끊긴 자리부터 이어 보내며, 도중에 멈춰도 다시 돌리면 이어진다.
# VPN 너머의 무선 adb 라면 이동통신으로 나갈 수도 있다.
# PAUSE_WHEN="<명령>" 을 주면 그 명령이 성공하는 동안 쉰다(같은 기기에서 다른 측정이 돌 때).
set -euo pipefail

model=${1:?"모델을 준다"} device=${2:-/data/local/tmp/malgyeol/mg-asr-engine}
sdk=${ANDROID_HOME:-$HOME/Library/Android/sdk}
adb() { command "$sdk/platform-tools/adb" -s "${ADB_SERIAL:?ADB_SERIAL 에 기기를 준다}" "$@"; }

name=$(basename "$model")
size=$(wc -c <"$model" | tr -d ' ')
digest=$(shasum -a 256 "$model" | cut -d' ' -f1)
chunk=16777216

# 확인을 통과한 모델 옆에만 해시를 남긴다. 크기만 같은 파일을 믿지 않는다.
marker=$(adb shell "cat $device/$name.sha256 2>/dev/null || echo 없음" </dev/null | tr -d '\r\n')
[ "$marker" != "$digest" ] || exit 0

# 파일이 없으면 0, 연결이 끊겼으면 빈 값
remote_size() { adb shell "stat -c %s $device/$name 2>/dev/null || echo 0" </dev/null 2>/dev/null | tr -dc 0-9; }

adb shell "mkdir -p $device" </dev/null
before='' idle=0
while true; do
    have=$(remote_size) || have=''
    if [ -n "$have" ] && [ "$have" -ge "$size" ]; then break; fi
    if [ -z "$have" ] || [ "$have" = "$before" ]; then
        idle=$((idle + 1))
        [ "$idle" -lt 24 ] || { echo "모델을 보내다 멈췄다: ${before:-0} / $size. 다시 돌리면 이어 보낸다" >&2; exit 1; }
        sleep 5
    else
        idle=0
    fi
    [ -n "$have" ] || continue
    while [ -n "${PAUSE_WHEN:-}" ] && bash -c "$PAUSE_WHEN"; do sleep 10; done
    before=$have
    tail -c "+$((have + 1))" "$model" | head -c "$chunk" | adb exec-in "cat >>$device/$name" || true
done

actual=$(adb shell "sha256sum $device/$name" </dev/null | cut -d' ' -f1)
[ -n "$actual" ] || { echo '기기에서 해시를 못 읽었다. 다시 돌린다' >&2; exit 1; }
if [ "$actual" != "$digest" ]; then
    adb shell "rm -f $device/$name" </dev/null
    echo '기기의 모델이 이 컴퓨터의 것과 달라 지웠다. 다시 돌리면 새로 보낸다' >&2
    exit 1
fi
adb shell "echo $digest >$device/$name.sha256" </dev/null
echo "보냈다: $name $digest"
