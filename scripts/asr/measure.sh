# 기기 안에서 도는 쪽. run_on_device.py 가 보내고 띄운다. (mksh, toybox)
#
#   sh measure.sh <실행 폴더> <라이브러리 폴더> <backend> <모델> [mg-asr 옵션...]
#
# 연결과 무관하게 끝까지 돌고 결과를 실행 폴더에 파일로 남긴다. 죽었다가 다시 띄우면 list 에서 아직 안 한
# 파일만 이어서 한다. 끝나면 exit_code 를 쓴다.
#   out.jsonl 전사, err.txt, samples.tsv 0.5초 남짓마다 잰 값, conditions.txt 시작과 끝의 배터리와 온도
#
# 안전선: 배터리 30% 아래, Thermal Status 3 이상, 여유 메모리 200 MB 아래가 5초 이어지면 멈춘다.
run=$1 lib=$2 backend=$3 model=$4
shift 4
cd "$run" || exit 1
grep -q measure.sh "/proc/$(cat pid 2>/dev/null || echo 0)/cmdline" 2>/dev/null && exit 0
echo $$ >pid

gpu=/sys/class/kgsl/kgsl-3d0
field() { while read -r key value _; do [ "$key" = "$1:" ] && echo $((value / 1024)) && return; done <"$2" 2>/dev/null; }
battery() { dumpsys battery | grep "^  $1:" | head -n 1 | tr -dc 0-9; }
thermal() { dumpsys thermalservice | grep 'Thermal Status' | head -n 1 | tr -dc 0-9; }
gpu_value() { cat "$gpu/$1" 2>/dev/null | tr -dc 0-9; }
oom_kills() { grep '^oom_kill ' /proc/vmstat | tr -dc 0-9; }
conditions() {
    echo "$1 $(date +%T): 배터리 $(battery level)%, $(battery temperature) (0.1도), Thermal Status $(thermal), GPU $(gpu_value temp) (0.001도), 여유 메모리 $(field MemAvailable /proc/meminfo) MB" >>conditions.txt
}
# 못 읽었으면 안전하다고 보지 않는다
too_hot_or_low() {
    level=$(battery level) heat=$(thermal)
    [ -z "$level" ] || [ -z "$heat" ] || [ "$level" -lt 30 ] || [ "$heat" -ge 3 ]
}
finish() { echo "$1" >exit_code; rm -f pid; exit; }

rm -f exit_code
touch out.jsonl samples.tsv
grep '}}$' out.jsonl >kept; mv kept out.jsonl # 쓰다 끊긴 줄은 버린다
: >todo
while read -r wav; do
    grep -qF "\"file\": \"$wav\"" out.jsonl || echo "$wav" >>todo
done <list
[ -s todo ] || finish 0

conditions 시작
if too_hot_or_low; then
    echo '안전선: 배터리나 온도 때문에 시작하지 않았다' >>err.txt
    finish 3
fi
kills=$(oom_kills)
LD_LIBRARY_PATH="$lib" "$lib/mg-asr" --model "$model" --backend "$backend" --scratch "$run" --list todo "$@" \
    >>out.jsonl 2>>err.txt &
work=$!
# adb 셸은 -1000 을 물려받아 메모리가 모자라면 다른 앱이 먼저 죽는다. 이 프로세스가 먼저 죽게 올린다.
echo 900 >"/proc/$work/oom_score_adj"
stop() { echo "안전선: $1" >>err.txt; kill "$work"; }

turn=0 low_since=
while kill -0 "$work" 2>/dev/null; do
    read -r now _ </proc/uptime
    if [ $((turn % 10)) = 0 ] && too_hot_or_low; then stop "배터리 $level%, Thermal Status $heat"; fi
    available=$(field MemAvailable /proc/meminfo)
    if [ "${available:-0}" -ge 200 ]; then
        low_since=
    else
        low_since=${low_since:-${now%.*}}
        [ $((${now%.*} - low_since)) -lt 5 ] || stop "여유 메모리 $available MB"
    fi
    gpu_bytes=$(dumpsys gpu --gpumem 2>/dev/null | grep "^Proc $work total" | tr -d ' ' | cut -d: -f2)
    rss=$(field VmRSS "/proc/$work/status") swap=$(field VmSwap "/proc/$work/status")
    [ -z "$rss" ] || printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$now" "$rss" "${swap:-0}" \
        "$((${gpu_bytes:-0} / 1048576))" "$available" "$(field SwapFree /proc/meminfo)" \
        "$(gpu_value gpu_busy_percentage)" "$(gpu_value temp)" "$heat" >>samples.tsv
    turn=$((turn + 1))
    sleep 0.5
done
wait "$work"
code=$?
conditions 끝
echo "종료 코드 $code, 커널 OOM 킬 $(($(oom_kills) - kills))건" >>conditions.txt
finish "$code"
