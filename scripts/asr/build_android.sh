#!/bin/bash
# 전사 엔진을 arm64-v8a 로 빌드하고 산출물을 검사한다.
#
#   scripts/asr/build_android.sh cpu        # CPU 만
#   scripts/asr/build_android.sh vulkan     # CPU + Vulkan
#   scripts/asr/build_android.sh vulkan-unsafe  # 양자화 모델도 Vulkan 으로 받는다. 재 볼 때만 쓰고 앱에 넣지 않는다
#
# 검사: arm64 ELF, 16 KB 페이지 정렬, mg_asr_* 말고는 내보내지 않음, 의존 라이브러리.
# 빌드가 됐다는 것이 기기에서 돈다는 뜻은 아니다.
set -euo pipefail

variant=${1:?"cpu 또는 vulkan 을 준다"}
root=$(cd "$(dirname "$0")/../.." && pwd)
home=${MALGYEOL_HOME:-$HOME/Developments/malgyeol}
sdk=${ANDROID_HOME:-$HOME/Library/Android/sdk}
ndk=${ANDROID_NDK_HOME:-$sdk/ndk/27.1.12297006}
source=$root/native/asr
build=$source/build/android-$variant

args=(
    -S "$source" -B "$build" -G Ninja
    -DCMAKE_BUILD_TYPE=Release
    -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake"
    -DANDROID_ABI=arm64-v8a
    -DANDROID_PLATFORM=android-31
    -DANDROID_STL=c++_static
)
case $variant in
cpu) ;;
vulkan | vulkan-unsafe)
    # NDK 에는 C++ 헤더(vulkan.hpp)와 SPIR-V 헤더가 없어 고정한 판을 쓴다.
    prefix=$source/build/vulkan-deps
    cmake -S "$home/third_party/SPIRV-Headers" -B "$prefix/spirv-build" \
        -DSPIRV_HEADERS_ENABLE_TESTS=OFF -DCMAKE_INSTALL_PREFIX="$prefix" >/dev/null
    cmake --install "$prefix/spirv-build" >/dev/null
    args+=(
        -DMG_ASR_VULKAN=ON
        -DMG_ASR_ALLOW_UNSAFE_PRECISION="$([ "$variant" = vulkan-unsafe ] && echo ON || echo OFF)"
        -DVulkan_INCLUDE_DIR="$home/third_party/Vulkan-Headers/include"
        -DVulkan_GLSLC_EXECUTABLE="$(command -v glslc)"
        -DSPIRV-Headers_DIR="$prefix/share/cmake/SPIRV-Headers"
    )
    ;;
*) echo "모르는 종류: $variant" >&2; exit 2 ;;
esac

mkdir -p "$source/build"
cmake "${args[@]}" >"$build.configure.log" 2>&1 || { tail -20 "$build.configure.log" >&2; exit 1; }
cmake --build "$build" >"$build.build.log" 2>&1 || { grep -E 'error|FAILED' "$build.build.log" | head -20 >&2; exit 1; }

readelf=$(echo "$ndk"/toolchains/llvm/prebuilt/*/bin/llvm-readelf)
nm=$(echo "$ndk"/toolchains/llvm/prebuilt/*/bin/llvm-nm)
strip=$(echo "$ndk"/toolchains/llvm/prebuilt/*/bin/llvm-strip)
library=$build/libmalgyeol_asr.so
failed=0

for file in "$library" "$build/mg-asr"; do
    header=$("$readelf" -h "$file")
    [[ $header == *AArch64* ]] || { echo "arm64 가 아니다: $file"; failed=1; }
    # LOAD 줄의 맨 끝 칸이 정렬 값이다.
    for align in $("$readelf" -lW "$file" | awk '$1 == "LOAD" { print $NF }'); do
        ((align >= 16384)) || { echo "16 KB 정렬이 아니다($align): $file"; failed=1; }
    done
done
extra=$("$nm" -D --defined-only "$library" | awk '{ print $NF }' | sed 's/@.*//' | grep -v '^mg_asr_' || true)
[ -z "$extra" ] || { echo "내보내면 안 되는 기호: $extra" | head -5; failed=1; }

"$strip" -o "$build/stripped.so" "$library"
echo "정렬: $("$readelf" -lW "$library" | awk '$1 == "LOAD" { print $NF }' | sort -u | tr '\n' ' ')"
echo "의존: $("$readelf" -d "$library" | awk '/NEEDED/ { gsub(/[\[\]]/, "", $NF); print $NF }' | tr '\n' ' ')"
echo "내보낸 mg_asr_* 기호: $("$nm" -D --defined-only "$library" | grep -c mg_asr_)"
echo "크기(기호 제거 뒤): $(stat -f %z "$build/stripped.so" 2>/dev/null || stat -c %s "$build/stripped.so") 바이트"
rm -f "$build/stripped.so"
[ $failed = 0 ] && echo "검사 통과: $library"
exit $failed
