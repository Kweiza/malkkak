# 기기 안에서 도는 쪽. on_device.py 가 보내고 띄운다. (mksh, toybox)
#
#   sh measure.sh <실행 폴더> <라이브러리 폴더> <mg-npu | mg-asr | app> [도구의 옵션...]
#
# mg-npu 는 encoder 만, mg-asr 는 전사 전체다. app 이면 mg-npu 의 일을 adb 셸이 아니라 미리 설치한 시험 앱(native/npu/probe-app)이 전면 서비스에서 자기 권한과 자기 라이브러리로 돌린다.
# 연결과 무관하게 끝까지 돌고 결과를 실행 폴더에 남긴다. 끝나면 exit_code 를 쓴다.
#   out.jsonl 올리고 돌린 사건마다 한 줄, err.txt, conditions.txt 시작과 끝의 배터리와 온도,
#   samples.tsv 0.3초 남짓마다 잰 값(때, RSS, 여유 메모리, 남은 스왑, 온도 단계, 표면 온도, 빈 메모리, 그때까지 끝난 프로세스,
#   RSS 가운데 익명, 페이지 캐시, 가속기 메모리로 쓰고 돌려받아 되쓰려고 쥐고 있는 것)
#
# 화면이 꺼진 폰은 도는 것이 있어도 잠든다. 시험 앱이 설치돼 있으면 재는 동안 폰을 깨워 두게 한다(실제 앱의 전사와 같다).
#
# 표면이 REST_AT(기본 43)도에 이르면 실행 폴더에 rest 파일을 두고, RESUME_AT(기본 42)도 아래로 식으면 지운다. mg-asr 에
# --rest-file 로 그것을 주면 실제 앱처럼 조각 사이에서 쉰다. Thermal Status 3(45도)은 안전선이다.
# 앱은 이보다 1도쯤 뒤에 쉰다. 앱은 Status 3 에 닿아도 쉬었다 잇지만 여기서는 실행이 끝나 버리고, 쉬기로 한 뒤에도 1도쯤 더 오를 수 있어 앞에서 쉰다.
#
# 안전선: 시작할 때 여유 메모리가 NEED_MB 아래, 배터리 30% 아래, Thermal Status 3 이상이면 돌리지 않는다. 도는 동안에는
# 배터리와 온도, 여유 메모리 FLOOR_MB(기본 1200) 아래, 시스템이 끝낸 프로세스가 KILL_LIMIT(기본 25)개를 넘거나 그 가운데
# 하나라도 oom_score_adj 900 미만(뒤에 남겨 둔 앱보다 중요한 것), 커널 OOM 이면 멈춘다.
run=$1 lib=$2 tool=$3
shift 3
cd "$run" || exit 1
grep -q measure.sh "/proc/$(cat pid 2>/dev/null || echo 0)/cmdline" 2>/dev/null && exit 0
echo $$ >pid

. "${0%/*}/device_state.sh" # scripts/asr 의 것
charge() { dumpsys battery | grep '^  Charge counter:' | tr -dc 0-9; }
# 메모리를 달라고 한 쪽이 기다리며 스스로 되찾은 횟수와, 그때 뒤진 페이지. 폰 전체의 값이다
reclaims() {
    stalls=0 scanned=0
    while read -r key value; do
        case $key in
        allocstall_*) stalls=$((stalls + value)) ;;
        pgscan_direct) scanned=$value ;;
        esac
    done </proc/vmstat
    echo "$stalls $scanned"
}
# 폰 전체의 메모리(MB). 하나씩 따로 읽으면 조각을 갈아 끼우는 동안 서로 다른 순간의 값이 섞인다
read_memory() {
    while read -r key value _; do
        case $key in
        MemFree:) free=$((value / 1024)) ;;
        MemAvailable:) available=$((value / 1024)) ;;
        Cached:) cached=$((value / 1024)) ;;
        SwapFree:) swap=$((value / 1024)) ;;
        DmaHeapPool:) pool=$((value / 1024)) ;;
        esac
    done </proc/meminfo
}
# 지금부터 앞으로 두 시간 사이에 시스템이 프로세스를 끝낸 때(초). 도는 동안 로그가 밀려나므로 시작할 때 적어 둔다
earlier_evictions() { logcat -d -b all -v epoch -T "$(stamp $((began - 7200)))" -s killinfo 2>/dev/null | sed -n 's/^ *\([0-9]*\)\..*killinfo.*/\1/p'; }
# 시작한 뒤로 끝난 프로세스의 수와 가장 낮은 adj. 로그가 밀려나면 다시 센 수가 줄어드니 가장 컸던 것을 지닌다
evicted=0 lowest=
watch_evictions() {
    set -- $(evictions "$since")
    [ "$1" -le "$evicted" ] || evicted=$1
    [ "$2" = 없음 ] || [ "${lowest:-9999}" -le "$2" ] || lowest=$2
}
app=app.malgyeol.npuprobe
finish() {
    am force-stop "$app"
    echo "$1" >exit_code
    rm -f pid
    exit
}

rm -f exit_code out.jsonl err.txt samples.tsv conditions.txt earlier.txt rest
conditions 시작
charged=$(charge)
available=$(field MemAvailable /proc/meminfo)
if [ "$(battery level)" -lt 30 ] || [ "${heat:-9}" -ge 3 ] || [ "$available" -lt "${NEED_MB:?}" ]; then
    echo "안전선: 시작하지 않았다(여유 메모리 $available MB)" >err.txt
    finish 3
fi
stamp() { date -d "@$1" '+%m-%d %H:%M:%S.000'; }
kills=$(oom_kills) reclaimed=$(reclaims) began=$(date +%s)
since=$(stamp "$began")
earlier_evictions >earlier.txt
service="am start-foreground-service -n $app/.ProbeService"
if [ "$tool" = app ]; then
    run-as "$app" rm -rf files/result.jsonl files/saved
    $service -e arguments "$*" >/dev/null 2>err.txt
    sleep 0.3
    work=$(pidof "$app")
    running() { [ -n "$work" ] && [ -d "/proc/$work" ]; } # 다 돌면 앱이 스스로 끝난다
    end() { am force-stop "$app"; }
    collect() {
        run-as "$app" cat files/result.jsonl >out.txt
        grep '^{' out.txt >out.jsonl
        run-as "$app" tar -cf - -C files saved 2>/dev/null | tar -xf - 2>/dev/null
        code=$(sed -n 's/^끝: 종료 코드 //p' out.txt)
        code=${code:-1}
    }
else
    if pm path "$app" >/dev/null; then $service >/dev/null; else echo "시험 앱이 없어 폰이 잠들 수 있다" >>conditions.txt; fi
    [ "$tool" != mg-npu ] || set -- --lib "$lib" "$@"
    LD_LIBRARY_PATH="$lib" "$lib/$tool" "$@" >out.jsonl 2>>err.txt &
    work=$!
    echo 900 >"/proc/$work/oom_score_adj" # 메모리가 모자라면 다른 앱보다 이 프로세스가 먼저 죽게 한다
    running() { kill -0 "$work" 2>/dev/null; }
    end() { kill "$work"; }
    collect() { wait "$work"; code=$?; }
fi
turn=0 stopped=
stop() {
    [ -z "$stopped" ] || return
    stopped=$turn
    echo "안전선: $1" >>err.txt
    end
}

while running; do
    # mg-asr 는 CPU 가 encoder 한 조각을 푸는 동안(수십 초) 멈추라는 말을 듣지 못한다. 3초 남짓 기다리고 끝낸다
    [ -z "$stopped" ] || [ $((turn - stopped)) -lt 10 ] || kill -9 "$work"
    read -r now _ </proc/uptime
    if [ $((turn % 10)) = 0 ]; then
        read_thermal
        if [ "$(battery level)" -lt 30 ] || [ "${heat:-9}" -ge 3 ]; then stop "배터리나 Thermal Status $heat"; fi
    fi
    degrees=${skin%%.*}
    if [ "${degrees:-0}" -ge "${REST_AT:-43}" ]; then
        touch rest
    elif [ "${degrees:-0}" -lt "${RESUME_AT:-42}" ]; then
        rm -f rest
    fi
    if [ $((turn % 3)) = 0 ]; then
        watch_evictions
        [ "$evicted" -le "${KILL_LIMIT:-25}" ] || stop "시스템이 프로세스 $evicted개를 끝냈다"
        [ "${lowest:-900}" -ge 900 ] || stop "adj $lowest 인 프로세스가 끝났다"
    fi
    [ "$(oom_kills)" = "$kills" ] || stop "커널 OOM"
    read_memory
    [ "${available:-0}" -ge "${FLOOR_MB:-1200}" ] || stop "여유 메모리 $available MB"
    printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$now" "$(field VmRSS "/proc/$work/status")" "$available" \
        "$swap" "$heat" "$skin" "$free" "$evicted" "$(field RssAnon "/proc/$work/status")" "$cached" "$pool" >>samples.tsv
    turn=$((turn + 1))
    sleep 0.2
done
collect
conditions 끝
took=$(($(date +%s) - began))
watch_evictions
before=0
while read -r at; do [ "$at" -lt $((began - took)) ] || before=$((before + 1)); done <earlier.txt
echo "종료 코드 $code, ${took}초, 커널 OOM 킬 $(($(oom_kills) - kills))건, 시스템이 끝낸 프로세스 $evicted건(가장 낮은 adj ${lowest:-없음}). 시작하기 앞의 같은 ${took}초에는 $before건. 배터리 $charged -> $(charge) uAh" >>conditions.txt
set -- $reclaimed $(reclaims)
echo "기다리며 되찾은 횟수(allocstall) $(($3 - $1)), 그때 뒤진 페이지(pgscan_direct) $(($4 - $2))" >>conditions.txt
finish "$code"
