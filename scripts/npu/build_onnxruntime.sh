#!/bin/bash
# ONNX Runtime 을 원격 측정(telemetry)을 뺀 채 arm64-v8a 로 빌드한다.
#
#   scripts/npu/build_onnxruntime.sh
#
# 공식 배포본에는 사용 기록을 Microsoft 로 보내는 코드가 들어 있고 기본으로 켜져 있어 앱에 넣을 수 없다.
# 소스는 공식 1.30.0 과 같은 commit 이고, 그것이 내려받는 의존성은 소스의 cmake/deps.txt 가 해시를 정한다.
# 결과는 $MALGYEOL_HOME/third_party/qnn/ort-<판>-<빌드>/{lib,include}. JOBS 는 동시에 도는 컴파일의 수(기본 4).
# 어느 것을 앱에 실을지는 libraries.lock.json 이 정한다. 그 자리는 여러 작업 가지가 함께 쓰므로 앞의 것을 덮지 않는다.
set -euo pipefail

version=1.30.0
revision=2 # 빌드 방법을 바꾸면 올리고, libraries.lock.json 의 자리와 SHA-256 을 고친다
commit=f2c39fe2f838cf35ce7da92824f5a5e3ee6e88a7
home=$(cd "${MALGYEOL_HOME:-$HOME/Developments/malgyeol}" && pwd -P) # CMake 는 링크를 푼 경로를 쓴다. 같아야 아래에서 지워진다
sdk=${ANDROID_HOME:-$HOME/Library/Android/sdk}
ndk=${ANDROID_NDK_HOME:-$sdk/ndk/27.1.12297006}
source=$home/third_party/onnxruntime-$version
build=$source/build-android
out=$home/third_party/qnn/ort-$version-$revision

if [ "$(git -C "$source" rev-parse HEAD 2>/dev/null)" != "$commit" ]; then
    mkdir -p "$source"
    git -C "$source" init -q
    git -C "$source" fetch -q --depth 1 https://github.com/microsoft/onnxruntime "$commit"
    git -C "$source" checkout -q FETCH_HEAD
fi

# 라이브러리에 이 컴퓨터의 경로가 남지 않게 한다. 환경 변수로 주어야 NDK 의 옵션에 보태진다. CMAKE_CXX_FLAGS 로 주면 NDK 가 정한 것
# (-fstack-protector-strong, -D_FORTIFY_SOURCE=2 따위)이 통째로 사라진다. 앞 빌드의 CMakeCache 도 새로 준 것을 이기므로 처음부터 만든다.
flags="-ffile-prefix-map=$build=build -ffile-prefix-map=$source=onnxruntime"
rm -rf "$build"
CFLAGS=$flags CXXFLAGS=$flags python3 "$source/tools/ci_build/build.py" --build_dir "$build" --config Release --update --build --skip_submodule_sync \
    --android --android_sdk_path "$sdk" --android_ndk_path "$ndk" --android_abi arm64-v8a --android_api 33 \
    --cmake_generator Ninja --parallel "${JOBS:-4}" --build_shared_lib --skip_tests --enable_lto --no_telemetry \
    --cmake_extra_defines onnxruntime_BUILD_UNIT_TESTS=OFF

# 기호로는 일부만 빠진 것을 모른다. 옵션이 두 언어에 다 들어갔는지 본다
for language in C CXX; do
    grep -qE "^CMAKE_${language}_FLAGS:.* -fstack-protector-strong .*-D_FORTIFY_SOURCE=2" "$build/Release/CMakeCache.txt" || { echo "$language 에 NDK 의 보호 옵션이 없다" >&2; exit 1; }
done

# 확인을 마친 것만 제자리에 놓는다
staged=$build/installed
cmake --install "$build/Release" --prefix "$staged" >/dev/null
"$(echo "$ndk"/toolchains/llvm/prebuilt/*/bin/llvm-strip)" "$staged/lib/libonnxruntime.so"
"$(dirname "$0")/check_onnxruntime.sh" "$staged/lib/libonnxruntime.so"
if [ ! -e "$out" ]; then
    mv "$staged" "$out"
elif ! cmp "$staged/lib/libonnxruntime.so" "$out/lib/libonnxruntime.so"; then
    echo "$out 에 있는 것과 다르다. 다른 가지가 쓰고 있을 수 있어 덮지 않는다. revision 을 올린다" >&2
    exit 1
fi
