#!/bin/bash
# ONNX Runtime 을 원격 측정(telemetry)을 뺀 채 arm64-v8a 로 빌드한다.
#
#   scripts/npu/build_onnxruntime.sh
#
# 공식 배포본에는 사용 기록을 Microsoft 로 보내는 코드가 들어 있고 기본으로 켜져 있어 앱에 넣을 수 없다.
# 소스는 공식 1.30.0 과 같은 commit 이고, 그것이 내려받는 의존성은 소스의 cmake/deps.txt 가 해시를 정한다.
# 결과는 $MALGYEOL_HOME/third_party/qnn/ort/{lib,include}. JOBS 는 동시에 도는 컴파일의 수(기본 4).
set -euo pipefail

version=1.30.0
commit=f2c39fe2f838cf35ce7da92824f5a5e3ee6e88a7
home=${MALGYEOL_HOME:-$HOME/Developments/malgyeol}
sdk=${ANDROID_HOME:-$HOME/Library/Android/sdk}
ndk=${ANDROID_NDK_HOME:-$sdk/ndk/27.1.12297006}
source=$home/third_party/onnxruntime-$version
build=$source/build-android
out=$home/third_party/qnn/ort

if [ "$(git -C "$source" rev-parse HEAD 2>/dev/null)" != "$commit" ]; then
    mkdir -p "$source"
    git -C "$source" init -q
    git -C "$source" fetch -q --depth 1 https://github.com/microsoft/onnxruntime "$commit"
    git -C "$source" checkout -q FETCH_HEAD
fi

# 라이브러리에 이 컴퓨터의 경로가 남지 않게 한다.
flags="-ffile-prefix-map=$build=build -ffile-prefix-map=$source=onnxruntime"
python3 "$source/tools/ci_build/build.py" --build_dir "$build" --config Release --update --build --skip_submodule_sync \
    --android --android_sdk_path "$sdk" --android_ndk_path "$ndk" --android_abi arm64-v8a --android_api 33 \
    --cmake_generator Ninja --parallel "${JOBS:-4}" --build_shared_lib --skip_tests --enable_lto --no_telemetry \
    --cmake_extra_defines onnxruntime_BUILD_UNIT_TESTS=OFF CMAKE_CXX_FLAGS="$flags" CMAKE_C_FLAGS="$flags"

rm -rf "$out" && mkdir -p "$out"
cmake --install "$build/Release" --prefix "$out" >/dev/null
"$(echo "$ndk"/toolchains/llvm/prebuilt/*/bin/llvm-strip)" "$out/lib/libonnxruntime.so"
"$(dirname "$0")/check_onnxruntime.sh" "$out/lib/libonnxruntime.so"
