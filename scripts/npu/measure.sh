# 기기 안에서 도는 쪽. on_device.py 가 보내고 띄운다. (mksh, toybox)
#
#   sh measure.sh <실행 폴더> <라이브러리 폴더> <mg-npu | mg-asr | app> [도구의 옵션...]
#
# mg-npu 는 encoder 만, mg-asr 는 전사 전체다. app 이면 mg-npu 의 일을 adb 셸이 아니라 미리 설치한 시험 앱(native/npu/probe-app)이 전면 서비스에서 자기 권한과 자기 라이브러리로 돌린다.
# 연결과 무관하게 끝까지 돌고 결과를 실행 폴더에 남긴다. 끝나면 exit_code 를 쓴다.
#   out.jsonl 올리고 돌린 사건마다 한 줄, err.txt, samples.tsv 0.3초 남짓마다 잰 값, conditions.txt 시작과 끝의 배터리와 온도
#
# 화면이 꺼진 폰은 도는 것이 있어도 잠든다. 시험 앱이 설치돼 있으면 재는 동안 폰을 깨워 두게 한다(실제 앱의 전사와 같다).
#
# 표면이 REST_AT(기본 43)도에 이르면 실행 폴더에 rest 파일을 두고, RESUME_AT(기본 42)도 아래로 식으면 지운다. mg-asr 에
# --rest-file 로 그것을 주면 실제 앱처럼 조각 사이에서 쉰다. 앱은 Thermal Status 3(45도)에서 쉬지만 여기서는 그것이 안전선이다.
# 쉬기로 한 뒤에도 돌던 묶음이 끝날 때까지 1도쯤 더 오르므로 넉넉히 앞에서 쉰다.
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
app=app.malgyeol.npuprobe
finish() {
    am force-stop "$app"
    echo "$1" >exit_code
    rm -f pid
    exit
}

rm -f exit_code out.jsonl err.txt samples.tsv conditions.txt rest
conditions 시작
charged=$(charge)
available=$(field MemAvailable /proc/meminfo)
if [ "$(battery level)" -lt 30 ] || [ "${heat:-9}" -ge 3 ] || [ "$available" -lt "${NEED_MB:?}" ]; then
    echo "안전선: 시작하지 않았다(여유 메모리 $available MB)" >err.txt
    finish 3
fi
stamp() { date -d "@$1" '+%m-%d %H:%M:%S.000'; }
kills=$(oom_kills) began=$(date +%s)
since=$(stamp "$began")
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
        set -- $(evictions "$since")
        [ "$1" -le "${KILL_LIMIT:-25}" ] || stop "시스템이 프로세스 $1개를 끝냈다"
        [ "$2" = 없음 ] || [ "$2" -ge 900 ] || stop "adj $2 인 프로세스가 끝났다"
    fi
    [ "$(oom_kills)" = "$kills" ] || stop "커널 OOM"
    available=$(field MemAvailable /proc/meminfo)
    [ "${available:-0}" -ge "${FLOOR_MB:-1200}" ] || stop "여유 메모리 $available MB"
    printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$now" "$(field VmRSS "/proc/$work/status")" "$available" \
        "$(field SwapFree /proc/meminfo)" "$heat" "$skin" "$(field MemFree /proc/meminfo)" >>samples.tsv
    turn=$((turn + 1))
    sleep 0.2
done
collect
conditions 끝
took=$(($(date +%s) - began))
set -- $(evictions "$since") $(evictions "$(stamp $((began - took)))")
echo "종료 코드 $code, ${took}초, 커널 OOM 킬 $(($(oom_kills) - kills))건, 시스템이 끝낸 프로세스 $1건(가장 낮은 adj $2). 시작하기 앞의 같은 ${took}초에는 $(($3 - $1))건. 배터리 $charged -> $(charge) uAh" >>conditions.txt
finish "$code"
