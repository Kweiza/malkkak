#!/bin/bash
# Android 기기에서 mg-asr 를 돌리며 메모리 · GPU 사용률 · 온도를 함께 잰다.
#
#   ADB_SERIAL=<기기> scripts/asr/run_on_device.sh vulkan <모델.gguf> <WAV 목록> <결과 폴더>
#   ADB_SERIAL=<기기> scripts/asr/run_on_device.sh cpu    <모델.gguf> <WAV 목록> <결과 폴더> --threads 4
#
# 먼저 scripts/asr/build_android.sh 로 빌드한다. 모델은 push_model.sh 가 기기에 없을 때만 보낸다.
# ENV_VARS="이름=값 ..." 로 기기 쪽 환경변수를 줄 수 있다.
#
# 결과: out.jsonl(전사, 저장소에 넣지 않는다), err.txt, samples.tsv(0.5초 남짓마다), 요약은 화면.
# 안전선: 배터리 30% 아래, Thermal Status 3 이상, 여유 메모리 200 MB 아래가 5초 이어지면 기기에서 스스로 멈춘다.
#
# 셸에서 띄운 프로세스는 앱과 달리 lmkd 의 관리 밖이다. 여기서 안 죽었다고 앱도 안 죽는다는 뜻이 아니다.
set -euo pipefail

backend=${1:?"cpu 또는 vulkan 을 준다"} model=${2:?} list=${3:?} out=${4:?}
shift 4
root=$(cd "$(dirname "$0")/../.." && pwd)
sdk=${ANDROID_HOME:-$HOME/Library/Android/sdk}
ndk=${ANDROID_NDK_HOME:-$sdk/ndk/27.1.12297006}
device=${DEVICE_DIR:-/data/local/tmp/malgyeol/mg-asr-engine}
adb() { command "$sdk/platform-tools/adb" -s "${ADB_SERIAL:?ADB_SERIAL 에 기기를 준다}" "$@"; }

mkdir -p "$out"
stage=$(mktemp -d)
trap 'rm -rf "$stage"' EXIT
strip=$(echo "$ndk"/toolchains/llvm/prebuilt/*/bin/llvm-strip)
for file in mg-asr libmalgyeol_asr.so; do
    built=$root/native/asr/build/android-$backend/$file
    "$strip" -o "$stage/$file" "$built"
    touch -r "$built" "$stage/$file" # --sync 가 안 바뀐 파일을 건너뛰게 한다
done
adb shell "mkdir -p $device/$backend $device/wav"
adb push --sync "$stage/." "$device/$backend/" >/dev/null

name=$(basename "$model")
"$root/scripts/asr/push_model.sh" "$model" "$device"

: >"$stage/list"
while read -r wav || [ -n "$wav" ]; do
    adb push --sync "$wav" "$device/wav/" >/dev/null </dev/null
    echo "$device/wav/$(basename "$wav")" >>"$stage/list"
done <"$list"
adb push "$stage/list" "$device/list" >/dev/null

# --- 기기 쪽. 무선이 끊겨도 끝까지 돌고 안전선도 살아 있도록 떼어 놓고 돌린다.
cat >"$stage/measure.sh" <<'DEVICE'
# 인자: 폴더 backend 모델 [mg-asr 옵션...]
dir=$1 backend=$2 model=$3
shift 3
cd "$dir" || exit 1
gpu=/sys/class/kgsl/kgsl-3d0
field() { while read -r key value _; do [ "$key" = "$1:" ] && echo $((value / 1024)) && return; done <"$2" 2>/dev/null; }
battery() { dumpsys battery | grep "^  $1:" | head -n 1 | tr -dc 0-9; }
thermal() { dumpsys thermalservice | grep 'Thermal Status' | head -n 1 | tr -dc 0-9; }
conditions() { echo "$1: 배터리 $(battery level)%, $(battery temperature) (0.1도), Thermal Status $(thermal), GPU $(cat $gpu/temp) (0.001도)" >>conditions.txt; }
# 못 읽었으면 안전하다고 보지 않는다
too_hot_or_low() {
    level=$(battery level) heat=$(thermal)
    [ -z "$level" ] || [ -z "$heat" ] || [ "$level" -lt 30 ] || [ "$heat" -ge 3 ]
}
finish() { echo "$1" >exit_code; exit; }

rm -f exit_code conditions.txt out.jsonl
conditions 앞
if too_hot_or_low; then
    echo '안전선: 배터리나 온도 때문에 시작하지 않았다' >err.txt
    finish 3
fi
kills=$(grep '^oom_kill ' /proc/vmstat | tr -dc 0-9)
LD_LIBRARY_PATH="$dir/$backend" "$dir/$backend/mg-asr" --model "$dir/$model" --backend "$backend" --scratch "$dir" \
    --list "$dir/list" "$@" >out.jsonl 2>err.txt &
pid=$!
echo "$pid" >pid
# adb 셸은 -1000 을 물려받아 메모리가 모자라면 다른 앱이 먼저 죽는다. 이 프로세스가 먼저 죽게 올린다.
echo 900 >"/proc/$pid/oom_score_adj"
stop() { echo "안전선: $1" >>err.txt; kill "$pid"; }

printf 'uptime_s\trss_mb\tswap_mb\tgpu_mb\tavailable_mb\tswap_free_mb\tgpu_busy\tgpu_temp\tthermal\n' >samples.tsv
turn=0 low_since=
while kill -0 "$pid" 2>/dev/null; do
    read -r now _ </proc/uptime
    if [ $((turn % 10)) = 0 ] && too_hot_or_low; then stop "배터리 $level%, Thermal Status $heat"; fi
    available=$(field MemAvailable /proc/meminfo)
    if [ "${available:-0}" -ge 200 ]; then
        low_since=
    else
        low_since=${low_since:-${now%.*}}
        [ $((${now%.*} - low_since)) -lt 5 ] || stop "여유 메모리 $available MB"
    fi
    gpu_bytes=$(dumpsys gpu --gpumem | grep "^Proc $pid total" | tr -d ' ' | cut -d: -f2)
    printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$now" "$(field VmRSS "/proc/$pid/status")" \
        "$(field VmSwap "/proc/$pid/status")" "$((${gpu_bytes:-0} / 1048576))" "$available" \
        "$(field SwapFree /proc/meminfo)" "$(tr -dc 0-9 <$gpu/gpu_busy_percentage)" "$(cat $gpu/temp)" "$heat" >>samples.tsv
    turn=$((turn + 1))
    sleep 0.5
done
wait "$pid"
code=$?
rm -f pid
conditions 뒤
echo "종료 코드 $code, 커널 OOM 킬 $(($(grep '^oom_kill ' /proc/vmstat | tr -dc 0-9) - kills))건" >>conditions.txt
finish "$code"
DEVICE
adb push "$stage/measure.sh" "$device/measure.sh" >/dev/null

trap 'adb shell "[ ! -f $device/pid ] || kill \$(cat $device/pid)" </dev/null; exit 130' INT TERM
adb shell "rm -f $device/exit_code; ${ENV_VARS:-} setsid nohup sh $device/measure.sh $device $backend $name $* >/dev/null 2>&1 </dev/null &"
code=''
until [ -n "$code" ]; do
    sleep 2
    code=$(adb shell "cat $device/exit_code 2>/dev/null" </dev/null 2>/dev/null | tr -dc 0-9) || code=''
done
for file in out.jsonl err.txt samples.tsv conditions.txt; do
    rm -f "${out:?}/$file"
    adb pull "$device/$file" "$out/$file" >/dev/null 2>&1 || true
done
adb shell "rm -f $device/out.jsonl $device/err.txt"

cat "$out/conditions.txt"
grep -v '조각' "$out/err.txt" | tail -5 || true
[ ! -s "$out/samples.tsv" ] || awk -F'\t' 'NR == 1 { next }
    NR == 2 { first = $1; free = $5; low = $5 }
    { last = $1; if ($2 > rss) rss = $2; if ($3 > vswap) vswap = $3; if ($4 > gpu) gpu = $4; if ($2 + $3 + $4 > sum) sum = $2 + $3 + $4
      if ($5 < low) low = $5; busy += $7; if ($8 > heat) heat = $8; if ($9 > status) status = $9; n++ }
    END { printf "%.0f초, 표본 %d개. 최고 RSS %d MB, swap %d MB, GPU 메모리 %d MB, 합 %d MB\n", last - first, n, rss, vswap, gpu, sum
          printf "여유 메모리 %d -> 최저 %d MB, GPU 사용률 평균 %.0f%%, GPU 최고 %.1f도, Thermal Status 최고 %d\n", free, low, busy / n, heat / 1000, status }' \
    "$out/samples.tsv"
[ ! -s "$out/out.jsonl" ] || uv run -q --project "$root/bench/asr" python "$root/bench/asr/speed.py" "$backend=$out/out.jsonl"
exit "$code"
