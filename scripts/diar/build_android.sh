#!/bin/bash
# 화자 분리 엔진을 arm64-v8a 로 빌드하고 앱에 넣어도 되는 모양인지 확인한다.
#   - 모든 LOAD 구간이 16 KB(0x4000) 로 정렬됐는가
#   - 밖으로 보이는 기호가 mg_diar_* 뿐인가 (전사 엔진의 ggml 과 섞이지 않는다)
#   - 시스템 밖 라이브러리에 기대지 않는가
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
sdk=${ANDROID_HOME:-$HOME/Library/Android/sdk}
ndk=${ANDROID_NDK_HOME:-$sdk/ndk/27.1.12297006}
out=$root/native/diar/build/android-arm64
cmake -S "$root/native/diar" -B "$out" -G Ninja -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-31 -DANDROID_STL=c++_static > "$out.log" 2>&1 ||
  { tail -20 "$out.log"; exit 1; }
ninja -C "$out" malgyeol_diar mg-diar test_speaker_cache test_mel test_engine >> "$out.log" 2>&1 || { grep -E 'error|FAILED' "$out.log" | head; exit 1; }

tools=$(echo "$ndk"/toolchains/llvm/prebuilt/*/bin)
for f in "$out/libmalgyeol_diar.so" "$out/mg-diar"; do
  "$tools/llvm-strip" --strip-unneeded -o "$f.stripped" "$f"
  bad=$("$tools/llvm-readelf" -lW "$f" | awk '$1 == "LOAD" && $NF != "0x4000"')
  [ -z "$bad" ] || { echo "16 KB 정렬이 아니다: $f"; echo "$bad"; exit 1; }
  echo "$(basename "$f"): 16 KB 정렬, strip 뒤 $(stat -f %z "$f.stripped" 2>/dev/null || stat -c %s "$f.stripped") 바이트"
done
so=$out/libmalgyeol_diar.so
leaked=$("$tools/llvm-nm" -D --defined-only "$so" | awk '{print $NF}' | sed 's/@.*//' | grep -v '^mg_diar_' || true)
[ -z "$leaked" ] || { echo "밖으로 새는 기호: $(echo "$leaked" | head -5 | tr '\n' ' ')"; exit 1; }
needed=$("$tools/llvm-readelf" -d "$so" | sed -n 's/.*NEEDED.*\[\(.*\)\]/\1/p' | sort | tr '\n' ' ')
echo "내보낸 기호: $("$tools/llvm-nm" -D --defined-only "$so" | wc -l | tr -d ' ') 개(mg_diar_*), NEEDED: $needed"
