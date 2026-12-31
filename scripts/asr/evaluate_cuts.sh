#!/bin/bash
# docs/ACCURACY_REPORT.md 의 「자르는 자리」 표를 다시 만든다.
#
#   scripts/asr/evaluate_cuts.sh            # 손해, 방법 비교, 판정 모두
#   scripts/asr/evaluate_cuts.sh judge      # 그 가운데 하나(loss, methods, judge)
#
# 먼저: scripts/asr/fetch_assets.py fleurs-ko fleurs-ko-train-dev gguf-q8, scripts/align/fetch_assets.sh,
# scripts/diar/fetch_assets.sh(AMI), native/asr/build/host 빌드, scripts/asr/evaluate.sh(asr-longform 의 긴 음성).
# 한 번 들은 구간은 $OUT/heard-*.db 에 남아 다시 듣지 않는다. 전사문이 들어 있으므로 저장소에 넣지 않는다.
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
out=${OUT:-${MALGYEOL_HOME:-$HOME/Developments/malgyeol}/datasets/asr-runs/cuts}

study() { (cd "$root/bench/asr" && uv run -q python cut_study.py "$out" "$@") | tee "$out/$1.md"; }

mkdir -p "$out"
for step in ${1:-loss methods judge}; do
    case $step in
    loss) study loss judge-tight12 judge-tight judge-joined tune-tight tune-joined tune-ami ;;
    methods) study methods tune-tight tune-joined tune-ami ;;
    judge) study judge judge-tight12 judge-tight judge-joined judge-ami ;;
    *) sed -n '2,10p' "$0"; exit 2 ;;
    esac
done
