# 기기 안에서 도는 쪽. 앱이 처리하는 동안 메모리, CPU, 온도, 배터리를 적는다. measure_app.py 가 보내고 띄운다. (mksh, toybox)
#
#   sh sample_app.sh <실행 폴더>
#
# 앱과는 따로 돈다. adbd 가 다시 떠서 함께 죽어도 앱의 처리는 이어지고, 다시 띄우면 같은 파일에 이어 적는다.
# 실행 폴더에 stop 이 생기면 끝난다. 파일의 첫 칸은 모두 기기가 켜진 뒤의 초다.
#   samples.tsv   1초 남짓마다. 칸의 이름은 아래 columns
#   cores.tsv     엔진이 쓸 수 있는 코어가 바뀔 때마다: 허락된 코어, cpuset
#   memory.tsv    30초 남짓마다 dumpsys meminfo: PSS 합, native heap PSS, swap PSS (kB)
#   evictions.tsv 1분 남짓마다 그사이 시스템이 메모리 때문에 끝낸 프로세스 수와 가장 낮은 adj
#   conditions.txt 시작과 끝의 배터리와 온도, 커널 OOM 킬
#
# 안전선: 배터리가 30% 아래면 시험 처리만 취소하고 재기를 끝낸다. 사용자가 앱을 쓰고 있을 수 있어 앱은 끝내지 않는다.
# 조각마다 저장되어 있어 잃는 것은 없다. 뜨거울 때는 앱이 스스로 쉰다.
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
    until=$(date '+%m-%d %H:%M:%S.000')
    set -- $(evictions "$since")
    [ "$1" = 0 ] || printf '%s\t%s\t%s\n' "$(now)" "$1" "$2" >>evictions.tsv
    since=$until
    echo "$since" >since # 다시 떠도 빈틈에서 끝난 것까지 센다
}

[ -f samples.tsv ] || echo "$columns" | tr ' ' '\t' >samples.tsv
[ -f kills ] || oom_kills >kills
[ -f since ] || date '+%m-%d %H:%M:%S.000' >since
since=$(cat since)
conditions "시작"
turn=0 cores=
while [ ! -f stop ]; do
    [ $((turn % 8)) != 0 ] || slow_values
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
    printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$(now)" "$engine" \
        "$(field VmRSS "$status")" "$(field RssAnon "$status")" "$(field VmSwap "$status")" \
        "$(field VmRSS "/proc/${main:-0}/status")" "$(adj "${engine:-0}")" "$(adj "${main:-0}")" "$ticks" \
        "$(field MemAvailable /proc/meminfo)" "$(field SwapFree /proc/meminfo)" \
        "$heat" "$skin" "$level" "$charge" "$battery_temp" "$mhz" "$charging" "$screen" >>samples.tsv
    if [ -n "$level" ] && [ "$level" -lt 30 ]; then
        echo "안전선: 배터리 $level%" >>conditions.txt
        printf '%s\n' do=cancel "id=measure-${PWD##*/}" >cancel && chmod 644 cancel
        am instrument --no-restart -w -e request "$PWD/cancel" $app.driver/.Driver >/dev/null 2>&1 </dev/null
        break
    fi
    [ $((turn % 50)) != 49 ] || count_evictions
    turn=$((turn + 1))
    sleep 1
done
count_evictions
conditions "끝"
echo "커널 OOM 킬 $(($(oom_kills) - $(cat kills)))건" >>conditions.txt
rm -f pid stop
