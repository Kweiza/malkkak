#!/bin/bash
# 화자 배정 라이브러리를 arm64-v8a 로 빌드하고 앱에 넣어도 되는 모양인지 확인한다.
# 검사: arm64 ELF, 모든 LOAD 구간 16 KB 정렬, 내보낸 기호가 C 헤더와 같음, 의존은 Android 기본 라이브러리뿐.
set -euo pipefail
root=$(cd "$(dirname "$0")/../.." && pwd)
sdk=${ANDROID_HOME:-$HOME/Library/Android/sdk}
ndk=${ANDROID_NDK_HOME:-$sdk/ndk/27.1.12297006}
out=$root/native/align/build/android-arm64
mkdir -p "$out"
cmake -S "$root/native/align" -B "$out" -G Ninja -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-31 -DANDROID_STL=c++_static > "$out.log" 2>&1 ||
  { tail -20 "$out.log"; exit 1; }
ninja -C "$out" >> "$out.log" 2>&1 || { grep -E 'error|FAILED' "$out.log" | head; exit 1; }

tools=$(echo "$ndk"/toolchains/llvm/prebuilt/*/bin)
so=$out/libmalgyeol_align.so
header=$("$tools/llvm-readelf" -h "$so")
[[ $header == *AArch64* ]] || { echo "arm64 가 아니다: $so"; exit 1; }
aligns=$("$tools/llvm-readelf" -lW "$so" | awk '$1 == "LOAD" { print $NF }' | sort -u | tr '\n' ' ')
[ "$aligns" = "0x4000 " ] || { echo "16 KB 정렬이 아니다: $aligns"; exit 1; }
exported=$("$tools/llvm-nm" -D --defined-only "$so" | awk '{print $NF}' | sed 's/@.*//' | sort)
declared=$(sed -nE 's/^MG_ALIGN_API .*(mg_align_[a-z_]+)\(.*/\1/p' "$root/native/align/include/malgyeol_align.h" | sort)
[ "$exported" = "$declared" ] || {
  echo "내보낸 기호가 헤더와 다르다(<: 라이브러리, >: 헤더)"
  diff <(echo "$exported") <(echo "$declared") | grep '^[<>]' | head
  exit 1
}
needed=$("$tools/llvm-readelf" -d "$so" | sed -n 's/.*NEEDED.*\[\(.*\)\]/\1/p' | sort | tr '\n' ' ')
for library in $needed; do
  [[ " libc.so libdl.so libm.so " == *" $library "* ]] || { echo "앱에 없는 라이브러리에 기댄다: $library"; exit 1; }
done
"$tools/llvm-strip" --strip-unneeded -o "$so.stripped" "$so"
echo "$(basename "$so"): arm64, LOAD 정렬 $aligns, strip 뒤 $(stat -f %z "$so.stripped" 2>/dev/null || stat -c %s "$so.stripped") 바이트"
echo "내보낸 기호 $(echo "$exported" | wc -l | tr -d ' ') 개(헤더와 같음), NEEDED: $needed"
