#!/bin/bash
# docs/ACCURACY_REPORT.md 의 「빠진 말 다시 듣기」 표를 다시 만든다.
#
#   scripts/asr/evaluate_rehear.sh            # 묶음 만들기, 방법 비교, 헛말, 판정 모두
#   scripts/asr/evaluate_rehear.sh judge      # 그 가운데 하나(sets, methods, sounds, judge)
#
# 먼저: scripts/asr/fetch_assets.py fleurs-ko fleurs-ko-train-dev zeroth-ko rirs-noises ami-sdm gguf-q8,
# scripts/align/fetch_assets.sh, scripts/diar/fetch_assets.sh ami, native/asr/build/host 빌드,
# scripts/asr/evaluate_cuts.sh(고르는 데 이미 쓴 발화를 안다). judge 는 음성 31시간을 두 번 돌려 맥에서 한 시간 넘게 걸린다.
# 한 번 들은 것은 $OUT/heard-*.db 에 남아 다시 듣지 않는다. 전사문이 들어 있으므로 저장소에 넣지 않는다.
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
data=${MALGYEOL_HOME:-$HOME/Developments/malgyeol}/datasets
out=${OUT:-$data/asr-runs/rehear}

study() { (cd "$root/bench/asr" && uv run -q python rehear_study.py "$out" "$@") | tee "$out/$1.md"; }

mkdir -p "$out"
for step in ${1:-sets methods sounds judge}; do
    case $step in
    sets)
        [ -d "$data/rirs-noises/RIRS_NOISES" ] || unzip -q "$data/rirs-noises/rirs_noises.zip" RIRS_NOISES/README \
            'RIRS_NOISES/real_rirs_isotropic_noises/RVB2014_type1_*' 'RIRS_NOISES/pointsource_noises/*' -d "$data/rirs-noises"
        (cd "$root/bench/asr" && uv run -q --group sets python quiet_sets.py "$out")
        ;;
    methods) study methods tune-faint tune-quiet tune-ami tune-sdm tune-tight tune-joined ;;
    sounds) study sounds tune-sounds judge-sounds ;;
    judge) study judge judge-faint judge-faint-f judge-quiet judge-quiet-f judge-sdm judge-ami judge-tight judge-joined judge-short ;;
    *) sed -n '2,12p' "$0"; exit 2 ;;
    esac
done
