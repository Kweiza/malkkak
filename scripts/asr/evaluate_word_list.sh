#!/bin/bash
# docs/ACCURACY_REPORT.md 의 「자주 쓰는 단어」 표를 다시 만든다.
#
#   scripts/asr/evaluate_word_list.sh                 # 고르는 묶음과 판정 묶음 전부(맥 Metal 에서 20분쯤)
#   scripts/asr/evaluate_word_list.sh hike-judge      # 이름이 이것으로 시작하는 것만
#
# 먼저: scripts/asr/fetch_assets.py fleurs-ko fleurs-ko-train-dev hike gguf-q8, native/asr/build/host 빌드.
# 합성 음성은 이 맥의 say 로 만든다. 결과와 정답은 $OUT 에 남고 저장소에 넣지 않는다.
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
home=${MALGYEOL_HOME:-$HOME/Developments/malgyeol}
out=${OUT:-$home/datasets/asr-runs/word-list}
model=${MODEL:-$home/models/cohere-transcribe-2.0/gguf/cohere-transcribe-2.0-Q8_0.gguf}
native=$root/native/asr/build/host/mg-asr
backend=${BACKEND:-metal}

bench() { (cd "$root/bench/asr" && uv run -q --group sets python "$@"); }
run() { # <결과 이름> <묶음> [mg-asr 옵션]
    local name=$1 set=$2
    shift 2
    "$native" --model "$model" --backend "$backend" --list "$out/sets/$set.list" "$@" >"$out/$name.jsonl.part"
    mv "$out/$name.jsonl.part" "$out/$name.jsonl"
}

mkdir -p "$out"
bench word_sets.py "$out/sets"
for list in "$out/sets/${1:-}"*.list; do
    set=$(basename "$list" .list)
    run "$set" "$set"
    for words in "$out/sets/$set"-*.words; do
        run "$(basename "$words" .words)" "$set" --words "$words"
    done
done
bench word_list_score.py "$out/sets" "$out" --changes | tee "$out/score.md"
