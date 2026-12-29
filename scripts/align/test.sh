#!/bin/bash
# 화자 배정의 모든 자동 시험: C++(보통 빌드, 주소 · 정의되지 않은 동작 검사기 빌드)와 채점 코드(pytest).
# 모델과 평가 자료가 없어도 돈다.
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
source=$root/native/align
logs=$(mktemp -d)
trap 'rm -rf "$logs"' EXIT

cpp() {  # 폴더 cmake옵션...
  local build=$source/build/$1
  shift
  mkdir -p "$build"
  cmake -S "$source" -B "$build" -G Ninja "$@" > "$build.log" 2>&1 && ninja -C "$build" >> "$build.log" 2>&1 ||
    { grep -E 'error|FAILED|CMake Error' "$build.log" | head; return 1; }
  ctest --test-dir "$build" -j 4 --output-on-failure
}

cpp pc > "$logs/pc" 2>&1 & pids=($!)
cpp asan -DCMAKE_BUILD_TYPE=Debug -DMG_ALIGN_SANITIZE=ON > "$logs/asan" 2>&1 & pids+=($!)
(cd "$root/bench/align" && uv run -q pytest -q -p no:cacheprovider) > "$logs/pytest" 2>&1 & pids+=($!)
status=0
for i in 0 1 2; do
  name=$(echo pc asan pytest | cut -d ' ' -f $((i + 1)))
  if wait "${pids[$i]}"; then
    echo "$name: $(grep -E 'tests passed|passed' "$logs/$name" | tail -1)"
  else
    status=1
    echo "$name: 실패"
    tail -40 "$logs/$name"
  fi
done
exit $status
