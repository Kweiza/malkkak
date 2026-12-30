#!/bin/bash
# 공식 encoder 전체를 칩 하나에서 도는 문맥 바이너리 조각으로 만든다.
#
#   scripts/npu/build_encoder.sh <칩> <이름> [export_encoder.py 옵션...]
#   scripts/npu/build_encoder.sh SM8650 fp16
#   scripts/npu/build_encoder.sh SM8650 w8 --bits 8
#   scripts/npu/build_encoder.sh SM8750 w8-sm8750 --bits 8
#
# 결과는 $MALGYEOL_HOME/models/npu/<이름>/part<k>_ctx.onnx 와 part<k>_ctx_qnn.bin.
# 이미 만든 조각은 건너뛴다. JOBS 는 동시에 도는 컨테이너의 수, SPLITS 는 조각이 바뀌는 층이다.
set -euo pipefail

chip=$1 name=$2
shift 2
root=$(cd "$(dirname "$0")/../.." && pwd)
out=${MALGYEOL_HOME:-$HOME/Developments/malgyeol}/models/npu/$name
splits=${SPLITS:-6,12,18,24,30,36,42}
parts=$(awk -F, '{ print NF }' <<<"$splits")

TQDM_DISABLE=1 uv run -q --project "$root/reference/npu" python "$root/reference/npu/export_encoder.py" "$out" --splits "$splits" "$@"
compile() {
    [ -s "$2/part$3_ctx_qnn.bin" ] || CPUS=1 MEMORY=4500m "$1/scripts/npu/compile_context.sh" "$4" "$2" "part$3" >"$2/part$3.log" 2>&1 ||
        { tail -5 "$2/part$3.log" >&2; exit 255; }
    echo "part$3: $(head -1 "$2/part$3.log")"
}
export -f compile
seq 0 "$parts" | xargs -P "${JOBS:-3}" -I{} bash -c 'compile "$@"' _ "$root" "$out" {} "$chip"
