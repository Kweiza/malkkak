# 기기 안에서 도는 쪽. run_on_device.py 가 보내고 띄운다. (mksh, toybox)
#
#   sh measure.sh <실행 폴더> <라이브러리 폴더> <backend> <모델> [mg-asr 옵션...]
#
# 연결과 무관하게 끝까지 돌고 결과를 실행 폴더에 파일로 남긴다. 죽었다가 다시 띄우면 list 에서 아직 안 한
# 파일만 이어서 한다. 끝나면 exit_code 를 쓴다.
#   out.jsonl 전사, stopped.jsonl 안전선에 걸려 멈춘 파일의 끝난 조각까지, err.txt, samples.tsv 0.5초 남짓마다 잰 값, conditions.txt 시작과 끝의 배터리와 온도
#
# 안전선: 배터리 30% 아래, Thermal Status 3 이상, 여유 메모리 200 MB 아래가 5초 이어지면 멈춘다. mg-asr 는
# 끝난 조각까지의 결과를 쓰고 멈춘다(status 가 cancelled, 종료 코드 143).
run=$1 lib=$2 backend=$3 model=$4
shift 4
cd "$run" || exit 1
grep -q measure.sh "/proc/$(cat pid 2>/dev/null || echo 0)/cmdline" 2>/dev/null && exit 0
echo $$ >pid

gpu=/sys/class/kgsl/kgsl-3d0
# 셸의 산술은 32비트라 2 GiB 가 넘는 바이트는 넘친다. 끝 세 자리를 먼저 뗀다
mib() { kb=${1%???}; echo $((${kb:-0} / 1024 * 1000 / 1024)); }
field() { while read -r key value _; do [ "$key" = "$1:" ] && echo $((value / 1024)) && return; done <"$2" 2>/dev/null; }
battery() { dumpsys battery | grep "^  $1:" | head -n 1 | tr -dc 0-9; }
# 온도 단계와 표면 온도(도). 단계는 표면 온도가 올린다
thermal() {
    in_hal=
    dumpsys thermalservice | while read -r line; do
        case $line in
        'Thermal Status:'*) echo "${line##*: }" ;;
        'Current temperatures from HAL:'*) in_hal=1 ;;
        *mName=SKIN,*) [ -z "$in_hal" ] || { line=${line#*mValue=} && echo "${line%%,*}" && break; } ;;
        esac
    done
}
read_thermal() { set -- $(thermal); heat=$1 skin=$2; }
gpu_value() { cat "$gpu/$1" 2>/dev/null | tr -dc 0-9; }
oom_kills() { grep '^oom_kill ' /proc/vmstat | tr -dc 0-9; }
# 전원에 꽂혀 있어도 배터리 보호 때문에 충전은 안 할 수 있어 둘을 따로 적는다
power() {
    case $(dumpsys battery) in *'powered: true'*) plug='전원 연결' ;; *) plug='전원 없음' ;; esac
    [ "$(battery status)" = 2 ] && echo "$plug, 충전 중" || echo "$plug, 충전 안 함"
}
# 그때부터 메모리가 모자라 시스템이 끝낸 프로세스의 수와, 그 가운데 가장 중요하던 것의 oom_score_adj(0 이 쓰고 있는 앱,
# 900 부터는 뒤에 남겨 둔 앱). 이름은 읽지 않는다
evictions() {
    logcat -d -b all -T "$1" -s killinfo 2>/dev/null | {
        count=0 lowest=
        while IFS='[,' read -r _ _ _ adj _; do
            [ "${adj:--}" != "${adj#[0-9]}" ] || continue
            count=$((count + 1))
            [ "${lowest:-9999}" -le "$adj" ] || lowest=$adj
        done
        echo "$count건(가장 낮은 adj ${lowest:-없음})"
    }
}
conditions() {
    read_thermal
    echo "$1 $(date +%T): 배터리 $(battery level)% ($(power)), $(battery temperature) (0.1도), Thermal Status $heat, 표면 $skin도, GPU $(gpu_value temp) (0.001도), 여유 메모리 $(field MemAvailable /proc/meminfo) MB" >>conditions.txt
}
# 못 읽었으면 안전하다고 보지 않는다
too_hot_or_low() {
    level=$(battery level)
    read_thermal
    [ -z "$level" ] || [ -z "$heat" ] || [ "$level" -lt 30 ] || [ "$heat" -ge 3 ]
}
finish() { echo "$1" >exit_code; rm -f pid; exit; }

rm -f exit_code
touch out.jsonl stopped.jsonl samples.tsv
# 쓰다 끊긴 줄은 버리고, 안전선에 걸려 도중에 멈춘 결과는 따로 남긴다. 둘 다 다시 한다
grep '}}$' out.jsonl | grep '"status": "cancelled"' >>stopped.jsonl
grep '}}$' out.jsonl | grep -v '"status": "cancelled"' >kept; mv kept out.jsonl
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
kills=$(oom_kills) since=$(date '+%m-%d %H:%M:%S.000')
LD_LIBRARY_PATH="$lib" "$lib/mg-asr" --model "$model" --backend "$backend" --scratch "$run" --list todo "$@" \
    >>out.jsonl 2>>err.txt &
work=$!
# adb 셸은 -1000 을 물려받아 메모리가 모자라면 다른 앱이 먼저 죽는다. 이 프로세스가 먼저 죽게 올린다.
echo 900 >"/proc/$work/oom_score_adj"
# 멈추라는 신호는 조각 사이와 디코더 걸음에서 듣는다. encoder 한 조각보다 오래 버티면 드라이버가 멈춘 것이다.
patience=45
stop() {
    [ -z "$stopping" ] || return
    stopping=${now%.*}
    echo "안전선: $1" >>err.txt
    kill "$work"
}

turn=0 low_since= stopping=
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
    if [ -n "$stopping" ] && [ $((${now%.*} - stopping)) -ge $patience ]; then
        echo "멈추라고 한 지 ${patience}초가 지나 강제로 끝낸다" >>err.txt
        kill -9 "$work"
    fi
    gpu_bytes=$(dumpsys gpu --gpumem 2>/dev/null | grep "^Proc $work total" | tr -d ' ' | cut -d: -f2)
    rss=$(field VmRSS "/proc/$work/status") swap=$(field VmSwap "/proc/$work/status")
    [ -z "$rss" ] || printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$now" "$rss" "${swap:-0}" \
        "$(mib "$gpu_bytes")" "$available" "$(field SwapFree /proc/meminfo)" \
        "$(gpu_value gpu_busy_percentage)" "$(gpu_value temp)" "$heat" "$skin" >>samples.tsv
    turn=$((turn + 1))
    sleep 0.5
done
wait "$work"
code=$?
conditions 끝
echo "종료 코드 $code, 커널 OOM 킬 $(($(oom_kills) - kills))건, 메모리 부족으로 시스템이 끝낸 프로세스 $(evictions "$since")" >>conditions.txt
finish "$code"
