#!/bin/bash
# 화자 분리의 모든 자동 시험. 모델이나 자료가 없는 시험은 Skipped 로 나온다(통과가 아니다).
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
build=$root/native/diar/build/pc
python=${MALGYEOL_HOME:-$HOME/Developments/malgyeol}/third_party/venv-diar/bin/python
mkdir -p "$(dirname "$build")"
cmake -S "$root/native/diar" -B "$build" -G Ninja > "$build.log" 2>&1 || { tail -20 "$build.log"; exit 1; }
ninja -C "$build" >> "$build.log" 2>&1 || { grep -E 'error|FAILED' "$build.log" | head; exit 1; }
status=0
(cd "$root" && "$python" -m pytest -q -p no:cacheprovider bench/diar 2>&1 | tail -3) & py=$!
ctest --test-dir "$build" -j 4 --output-on-failure || status=1
wait $py || status=1
exit $status
