# 기기 안에서 도는 측정 스크립트가 함께 쓰는 함수. (mksh, toybox)  measure.sh 와 scripts/android/sample_app.sh 가 읽는다.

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
# 900 부터는 뒤에 남겨 둔 앱). 없으면 0 과 「없음」. 이름은 읽지 않는다
evictions() {
    logcat -d -b all -T "$1" -s killinfo 2>/dev/null | {
        count=0 lowest=
        while IFS='[,' read -r _ _ _ adj _; do
            case $adj in [0-9]*) ;; *) continue ;; esac # logcat 이 버퍼마다 넣는 구분 줄을 건너뛴다
            count=$((count + 1))
            [ "${lowest:-9999}" -le "$adj" ] || lowest=$adj
        done
        echo "$count ${lowest:-없음}"
    }
}
# 바로 앞 2분에 끝난 것
recent_evictions() { evictions "$(date -d @$(($(date +%s) - 120)) '+%m-%d %H:%M:%S.000')"; }
conditions() {
    read_thermal
    echo "$1 $(date +%T): 배터리 $(battery level)% ($(power)), $(battery temperature) (0.1도), Thermal Status $heat, 표면 $skin도, GPU $(gpu_value temp) (0.001도), 여유 메모리 $(field MemAvailable /proc/meminfo) MB" >>conditions.txt
}
