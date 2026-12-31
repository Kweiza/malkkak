# 기기 안에서 도는 쪽. 앱이 처리하는 동안 메모리, CPU, 온도, 배터리를 적는다. measure_app.py 가 보내고 띄운다. (mksh, toybox)
#
#   sh sample_app.sh <실행 폴더>
#
# 앱과는 따로 돈다. adbd 가 다시 떠서 함께 죽어도 앱의 처리는 이어지고, 다시 띄우면 같은 파일에 이어 적는다.
# 실행 폴더에 stop 이 생기면 끝난다. 파일의 첫 칸은 모두 기기가 켜진 뒤의 초다.
#   samples.tsv   1초 남짓마다. 칸의 이름은 아래 columns
#   cores.tsv     엔진이 쓸 수 있는 코어가 바뀔 때마다: 허락된 코어, cpuset
#   memory.tsv    30초 남짓마다 dumpsys meminfo: PSS 합, native heap PSS, swap PSS (kB)
#   evictions.tsv 15초 남짓마다 그사이 시스템이 메모리 때문에 끝낸 프로세스 수와 가장 낮은 adj. measure_app.py 가 since 에 적은 때(앱에 시킨 때)부터 센다
#   conditions.txt 시작과 끝의 배터리와 온도, 커널 OOM 킬
#
# 안전선: 배터리 30% 아래, Thermal Status 3 이상, 여유 메모리 FLOOR_MB(기본 1200) 아래, 시스템이 끝낸 프로세스가
# KILL_LIMIT(기본 25)개를 넘거나 그 가운데 하나라도 adj 900 미만, 커널 OOM 이면 시험 처리만 취소하고 재기를 끝낸다.
# 사용자가 앱을 열거나 녹음을 시작해도 비켜 준다. 앱은 끝내지 않는다. 조각마다 저장되어 있어 잃는 것은 없다.
app=app.malgyeol
columns='uptime engine rss anon swap app_rss engine_adj app_adj ticks available swap_free thermal skin level charge battery_temp max_mhz charging screen'
run=$1
cd "$run" || exit 1
. "${0%/*}/device_state.sh"
grep -q sample_app.sh "/proc/$(cat pid 2>/dev/null || echo 0)/cmdline" 2>/dev/null && exit 0
echo $$ >pid

now() { read -r uptime _ </proc/uptime; echo "$uptime"; }
adj() { cat "/proc/$1/oom_score_adj" 2>/dev/null; }
# 열 때문에 시스템이 낮춘 최고 클럭. 묶음마다 하나씩, 느린 코어부터
max_mhz() { for policy in /sys/devices/system/cpu/cpufreq/policy*; do echo $(($(cat "$policy/scaling_max_freq" 2>/dev/null || echo 0) / 1000)); done | tr '\n' ',' ; }
slow_values() {
    read_thermal
    set -- $(dumpsys battery | grep -E '^  (status|level|temperature|Charge counter):' | tr -dc '0-9\n')
    # dumpsys battery 는 Charge counter, status, level, temperature 차례로 낸다. status 2 가 충전 중이다
    charge=$1 level=$3 battery_temp=$4
    [ "$2" = 2 ] && charging=1 || charging=0
    mhz=$(max_mhz)
    [ "$(cmd deviceidle get screen)" = true ] && screen=1 || screen=0
}
memory() {
    dumpsys meminfo "$1" 2>/dev/null | {
        total= native= swap=
        while read -r a b c d rest; do
            case "$a $b" in
            'TOTAL PSS:') total=$c ;;
            'Native Heap') [ -n "$native" ] || native=$c ;;
            esac
            case "$d $rest" in *'TOTAL SWAP PSS:'*) swap=${rest##*PSS:} ;; esac
        done
        printf '%s\t%s\t%s\t%s\n' "$(now)" "$total" "$native" "$(echo $swap)" >>memory.tsv
    }
}
count_evictions() {
    [ -f since ] || return 0 # 아직 시키지 않았다. 측정 도구를 깔고 앱을 깨우는 동안 끝난 것은 시험이 끝낸 것이 아니다
    since=$(cat since)
    until=$(date '+%m-%d %H:%M:%S.000')
    set -- $(evictions "$since")
    if [ "$1" != 0 ]; then
        printf '%s\t%s\t%s\n' "$(now)" "$1" "$2" >>evictions.tsv
        evicted=$((evicted + $1))
        [ "$2" -ge 900 ] || danger="adj $2 인 프로세스가 끝났다"
    fi
    [ "$evicted" -le "${KILL_LIMIT:-25}" ] || danger="시스템이 프로세스 $evicted개를 끝냈다"
    echo "$until" >since # 다시 떠도 빈틈에서 끝난 것까지 센다
}
# 사용자가 이 앱을 보고 있거나 녹음하고 있다. 다른 앱이 떠 있는지는 보지 않는다
owner_is_here() {
    [ "$screen" = 1 ] && dumpsys activity activities | grep -q "topResumedActivity=.* $app/" && return
    tail -n 2 "/sdcard/Android/data/$app/files/measure-${PWD##*/}.tsv" 2>/dev/null | grep -q RECORDING
}
# 하나라도 넘었으면 danger 에 까닭을 적는다
look_for_danger() {
    [ "$(oom_kills)" = "$(cat kills)" ] || danger="커널 OOM"
    [ "${available:-0}" -ge "${FLOOR_MB:-1200}" ] || danger="여유 메모리 $available MB"
    [ "${heat:-9}" -lt 3 ] || danger="Thermal Status $heat"
    [ "${level:-100}" -ge 30 ] || danger="배터리 $level%"
}

[ -f samples.tsv ] || echo "$columns" | tr ' ' '\t' >samples.tsv
[ -f kills ] || oom_kills >kills
conditions "시작"
turn=0 cores= danger= evicted=0
[ ! -f evictions.tsv ] || while read -r _ count _; do evicted=$((evicted + count)); done <evictions.tsv
while [ ! -f stop ]; do
    if [ $((turn % 8)) = 0 ]; then
        slow_values
        ! owner_is_here || danger="사용자가 앱을 쓴다"
    fi
    engine=$(pidof $app:engine) main=$(pidof $app)
    ticks=
    if [ -n "$engine" ]; then
        set -- $(cat "/proc/$engine/stat" 2>/dev/null)
        ticks=$((${14:-0} + ${15:-0}))
        allowed="$(grep Cpus_allowed_list "/proc/$engine/status" 2>/dev/null | cut -f2)	$(cat "/proc/$engine/cpuset" 2>/dev/null)"
        [ "$allowed" = "$cores" ] || printf '%s\t%s\n' "$(now)" "$allowed" >>cores.tsv
        cores=$allowed
        [ $((turn % 25)) != 10 ] || memory "$engine"
    fi
    status=/proc/${engine:-0}/status
    available=$(field MemAvailable /proc/meminfo)
    printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$(now)" "$engine" \
        "$(field VmRSS "$status")" "$(field RssAnon "$status")" "$(field VmSwap "$status")" \
        "$(field VmRSS "/proc/${main:-0}/status")" "$(adj "${engine:-0}")" "$(adj "${main:-0}")" "$ticks" \
        "$available" "$(field SwapFree /proc/meminfo)" \
        "$heat" "$skin" "$level" "$charge" "$battery_temp" "$mhz" "$charging" "$screen" >>samples.tsv
    [ $((turn % 10)) != 9 ] || count_evictions
    look_for_danger
    if [ -n "$danger" ]; then
        echo "안전선: $danger" >>conditions.txt
        : >halted # 재는 쪽을 다시 켜지 않게
        printf '%s\n' do=cancel "id=measure-${PWD##*/}" >cancel && chmod 644 cancel
        am instrument --no-restart -w -e request "$PWD/cancel" $app.driver/.Driver >/dev/null 2>&1 </dev/null
        break
    fi
    turn=$((turn + 1))
    sleep 1
done
count_evictions
conditions "끝"
echo "커널 OOM 킬 $(($(oom_kills) - $(cat kills)))건" >>conditions.txt
rm -f pid stop
