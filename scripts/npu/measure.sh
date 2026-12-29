# 기기 안에서 도는 쪽. run_on_device.py 가 보내고 띄운다. (mksh, toybox)
#
#   sh measure.sh <실행 폴더> <라이브러리 폴더 | app> [mg-npu 옵션...]
#
# app 이면 adb 셸이 아니라 미리 설치한 시험 앱(native/npu/probe-app)이 전면 서비스에서 자기 권한과 자기 라이브러리로 돌린다.
# 연결과 무관하게 끝까지 돌고 결과를 실행 폴더에 남긴다. 끝나면 exit_code 를 쓴다.
#   out.jsonl 올리고 돌린 사건마다 한 줄, err.txt, samples.tsv 0.3초 남짓마다 잰 값, conditions.txt 시작과 끝의 배터리와 온도
#
# 안전선: 시작할 때 여유 메모리가 NEED_MB 아래, 배터리 30% 아래, Thermal Status 3 이상이면 돌리지 않는다. 도는 동안에는
# 배터리와 온도, 여유 메모리 FLOOR_MB(기본 1200) 아래, 시스템이 끝낸 프로세스가 KILL_LIMIT(기본 25)개를 넘거나 그 가운데
# 하나라도 oom_score_adj 900 미만(뒤에 남겨 둔 앱보다 중요한 것), 커널 OOM 이면 멈춘다.
run=$1 lib=$2
shift 2
cd "$run" || exit 1
grep -q measure.sh "/proc/$(cat pid 2>/dev/null || echo 0)/cmdline" 2>/dev/null && exit 0
echo $$ >pid

field() { while read -r key value _; do [ "$key" = "$1:" ] && echo $((value / 1024)) && return; done <"$2" 2>/dev/null; }
battery() { dumpsys battery | grep "^  $1:" | head -n 1 | tr -dc 0-9; }
thermal() { # 온도 단계와 표면 온도(도)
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
oom_kills() { grep '^oom_kill ' /proc/vmstat | tr -dc 0-9; }
charge() { dumpsys battery | grep '^  Charge counter:' | tr -dc 0-9; }
power() { case $(dumpsys battery) in *'powered: true'*) echo '전원 연결' ;; *) echo '전원 없음' ;; esac; }
# 그때부터 메모리가 모자라 시스템이 끝낸 프로세스의 수와 가장 낮은 oom_score_adj(없으면 9999). 이름은 읽지 않는다
evictions() {
    logcat -d -b all -T "$1" -s killinfo 2>/dev/null | {
        count=0 lowest=9999
        while IFS='[,' read -r _ _ _ adj _; do
            case $adj in [0-9]*) ;; *) continue ;; esac # logcat 이 끼워 넣는 구분 줄은 세지 않는다
            count=$((count + 1))
            [ "$lowest" -le "$adj" ] || lowest=$adj
        done
        echo "$count $lowest"
    }
}
conditions() {
    read_thermal
    echo "$1 $(date +%T): 배터리 $(battery level)% ($(charge) uAh, $(power)), Thermal Status $heat, 표면 $skin도, 여유 메모리 $(field MemAvailable /proc/meminfo) MB" >>conditions.txt
}
finish() { echo "$1" >exit_code; rm -f pid; exit; }

rm -f exit_code out.jsonl err.txt samples.tsv conditions.txt
conditions 시작
available=$(field MemAvailable /proc/meminfo)
if [ "$(battery level)" -lt 30 ] || [ "${heat:-9}" -ge 3 ] || [ "$available" -lt "${NEED_MB:?}" ]; then
    echo "안전선: 시작하지 않았다(여유 메모리 $available MB)" >err.txt
    finish 3
fi
stamp() { date -d "@$1" '+%m-%d %H:%M:%S.000'; }
kills=$(oom_kills) began=$(date +%s)
since=$(stamp "$began")
app=app.malgyeol.npuprobe
if [ "$lib" = app ]; then
    run-as "$app" rm -rf files/result.jsonl files/saved
    am start-foreground-service -n "$app/.ProbeService" -e arguments "$*" >/dev/null 2>err.txt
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
    LD_LIBRARY_PATH="$lib" "$lib/mg-npu" --lib "$lib" "$@" >out.jsonl 2>err.txt &
    work=$!
    echo 900 >"/proc/$work/oom_score_adj" # 메모리가 모자라면 다른 앱보다 이 프로세스가 먼저 죽게 한다
    running() { kill -0 "$work" 2>/dev/null; }
    end() { kill "$work"; }
    collect() { wait "$work"; code=$?; }
fi
stop() {
    echo "안전선: $1" >>err.txt
    end
}

turn=0
while running; do
    read -r now _ </proc/uptime
    if [ $((turn % 10)) = 0 ]; then
        read_thermal
        if [ "$(battery level)" -lt 30 ] || [ "${heat:-9}" -ge 3 ]; then stop "배터리나 Thermal Status $heat"; fi
    fi
    if [ $((turn % 3)) = 0 ]; then
        set -- $(evictions "$since")
        [ "$1" -le "${KILL_LIMIT:-25}" ] || stop "시스템이 프로세스 $1개를 끝냈다"
        [ "$2" -ge 900 ] || stop "adj $2 인 프로세스가 끝났다"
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
echo "종료 코드 $code, ${took}초, 커널 OOM 킬 $(($(oom_kills) - kills))건, 시스템이 끝낸 프로세스 $1건(가장 낮은 adj $2). 시작하기 앞의 같은 ${took}초에는 $(($3 - $1))건" >>conditions.txt
finish "$code"
