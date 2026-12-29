#!/bin/bash
# docs/ACCURACY_REPORT.md 의 전사 절을 다시 만든다.
#
#   scripts/asr/evaluate.sh            # FLEURS Korean 시험 묶음 전체와 긴 음성
#   LIMIT=5 scripts/asr/evaluate.sh    # 앞에서 5개만, 긴 음성은 건너뜀(도구 점검용)
#
# 먼저: scripts/asr/fetch_assets.py, cmake 로 native/asr/build/host 빌드.
# 결과 JSONL 은 $OUT 에 남는다. 전사문이 들어 있으므로 저장소에 넣지 않는다.
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
home=${MALGYEOL_HOME:-$HOME/Developments/malgyeol}
out=${OUT:-$home/datasets/asr-runs/$(date +%Y%m%d-%H%M%S)}
gguf=$home/models/cohere-transcribe-2.0/gguf/cohere-transcribe-2.0
fleurs=$home/datasets/fleurs-ko_kr
longform=$home/datasets/asr-longform
native=$root/native/asr/build/host/mg-asr
backend=${BACKEND:-metal}

official() { uv run -q --project "$root/reference/asr" python "$root/reference/asr/transcribe_official.py" "$@"; }
bench() { local script=$1; shift; (cd "$root/bench/asr" && uv run -q python "$script" "$@"); }

mkdir -p "$out"
[ -d "$fleurs/audio/test" ] || { mkdir -p "$fleurs/audio"; tar -xzf "$fleurs/test.tar.gz" -C "$fleurs/audio"; }
cut -f2 "$fleurs/test.tsv" | sed "s|^|$fleurs/audio/test/|" | sed -n "1,${LIMIT:-\$}p" >"$out/fleurs.list"

official --dtype float32 --list "$out/fleurs.list" --out "$out/official-fp32.jsonl"
official --list "$out/fleurs.list" --out "$out/official-bf16.jsonl"
official --dtype float16 --no-words --list "$out/fleurs.list" --out "$out/official-fp16.jsonl"
for precision in F16 Q8_0; do
    "$native" --model "$gguf-$precision.gguf" --backend "$backend" --list "$out/fleurs.list" \
        >"$out/native-$precision-$backend.jsonl"
done
bench score.py "공식 FP32=$out/official-fp32.jsonl" "공식 BF16=$out/official-bf16.jsonl" \
    "공식 FP16=$out/official-fp16.jsonl" "F16=$out/native-F16-$backend.jsonl" "Q8=$out/native-Q8_0-$backend.jsonl" | tee "$out/score.md"
[ -z "${LIMIT:-}" ] || exit 0

bench make_longform.py "$out/official-bf16.jsonl" "$longform"
ls "$longform"/*.wav >"$out/longform.list"
official --list "$out/longform.list" --out "$out/longform-official.jsonl"
for precision in F16 Q8_0; do
    "$native" --pieces --model "$gguf-$precision.gguf" --backend "$backend" --list "$out/longform.list" \
        >"$out/longform-$precision.jsonl"
done
bench longform.py "공식 BF16=$out/official-bf16.jsonl,$out/longform-official.jsonl" \
    "F16=$out/native-F16-$backend.jsonl,$out/longform-F16.jsonl" \
    "Q8=$out/native-Q8_0-$backend.jsonl,$out/longform-Q8_0.jsonl" | tee "$out/longform.md"
bench speed.py "공식 BF16=$out/official-bf16.jsonl" "F16=$out/native-F16-$backend.jsonl" \
    "Q8=$out/native-Q8_0-$backend.jsonl" | tee "$out/speed.md"
