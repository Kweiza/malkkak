#!/bin/bash
# 실기기 전사 실측을 정해진 순서로 한다. 연결이 끊겨도 되는 순서다.
#
#   ADB_SERIAL=<기기> scripts/asr/device_session.sh <결과 폴더>
#
# 1. 앞서 띄운 작은 명령이 adbd 재시작을 견뎠는지 본다
# 2. F16 모델: 있는 만큼에서 이어받고 블록 해시로 틀린 곳만 고친다
# 3. 짧은 5발화를 Vulkan 으로. 모델이 올라가는지, 글이 PC 의 F16 과 같은지
# 4. 되면 긴 측정(12분 한 파일, 60발화). 안 되면 Q8_0 을 CPU 로 같은 5발화
#
# 어느 단계든 끝난 것은 건너뛴다. 연결이 끊기면 종료 코드 75 로 끝나므로 다시 붙은 뒤 그대로 다시 돌린다.
# DEVICE_LOCK, PAUSE_WHEN 은 run_on_device.py 와 push_model.py 를 본다.
set -uo pipefail

out=${1:?"결과 폴더를 준다"}
root=$(cd "$(dirname "$0")/../.." && pwd)
home=${MALGYEOL_HOME:-$HOME/Developments/malgyeol}
gguf=$home/models/cohere-transcribe-2.0/gguf/cohere-transcribe-2.0
runs=${PC_RUNS:-$home/datasets/asr-runs/fleurs}
fleurs=$home/datasets/fleurs-ko_kr

mkdir -p "$out"
cut -f2 "$fleurs/test.tsv" | sed "s|^|$fleurs/audio/test/|" >"$out/all.list"
sed -n 1,5p "$out/all.list" >"$out/short.list"
sed -n 1,60p "$out/all.list" >"$out/sixty.list"
echo "$home/datasets/asr-longform/joined-12min.wav" >"$out/long.list"

step() { # 이름, 명령... : 연결이 끊긴 것이면 여기서 멈춘다
    echo "== $1"
    shift
    "$@"
    local code=$?
    [ "$code" -ne 75 ] || exit 75
    return "$code"
}
measure() { step "$1 $3" "$root/scripts/asr/run_on_device.py" --direct "$1" "$gguf-$2.gguf" "$out/$3.list" "$out/$1-$2-$3"; }
compare() { uv run -q --project "$root/bench/asr" python "$root/bench/asr/score.py" "PC $1=$2" "기기 $1=$3" | tail -4; }

step "adbd 재시작 견디기" "$root/scripts/asr/device.py" canary
step "F16 놓기" "$root/scripts/asr/push_model.py" --direct "$gguf-F16.gguf" || exit
if measure vulkan F16 short; then
    compare F16 "$runs/native-f16-metal.jsonl" "$out/vulkan-F16-short/out.jsonl"
    measure vulkan F16 long
    measure vulkan F16 sixty && compare F16 "$runs/native-f16-metal.jsonl" "$out/vulkan-F16-sixty/out.jsonl"
else
    echo "F16 Vulkan 이 안 된다. Q8_0 CPU 로 잰다"
    measure cpu Q8_0 short && compare Q8_0 "$runs/native-q8-metal.jsonl" "$out/cpu-Q8_0-short/out.jsonl"
fi
