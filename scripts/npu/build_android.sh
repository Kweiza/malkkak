#!/bin/bash
# NPU 라이브러리(libmalgyeol_npu.so), 재는 도구(mg-npu), 시험 앱(npuprobe.apk)을 arm64-v8a 로 빌드한다.
#
#   scripts/npu/build_android.sh
#
# 먼저 scripts/npu/fetch_assets.py 와 build_onnxruntime.sh. 전사 전체를 재는 mg-asr 도 함께 빌드한다(build_android.sh cpu).
# 기기로 보낼 것은 QNN 라이브러리까지 native/npu/build/device 에 모은다. 저장소에는 넣지 않는다.
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
home=${MALGYEOL_HOME:-$HOME/Developments/malgyeol}
sdk=${ANDROID_HOME:-$HOME/Library/Android/sdk}
ndk=${ANDROID_NDK_HOME:-$sdk/ndk/27.1.12297006}
aar=$home/third_party/qnn/aar
# 앱과 같은 ONNX Runtime 을 쓴다
ort=$home/third_party/qnn/$(sed -n 's#.*"\(.*\)/lib/libonnxruntime\.so".*#\1#p' "$root/scripts/npu/libraries.lock.json")
probe=$home/models/npu/probe
source=$root/native/npu
build=$source/build/android
device=$source/build/device

cmake -S "$source" -B "$build" -G Ninja -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-33 -DANDROID_STL=c++_static \
    -DMG_NPU_ORT="$ort" >"$source/build.configure.log" 2>&1 || { tail -20 "$source/build.configure.log" >&2; exit 1; }
rm "$source/build.configure.log"
cmake --build "$build" -j 4 | grep -E 'warning|error|FAILED' && exit 1

strip=$(echo "$ndk"/toolchains/llvm/prebuilt/*/bin/llvm-strip)
nm=$(echo "$ndk"/toolchains/llvm/prebuilt/*/bin/llvm-nm)
extra=$("$nm" -D --defined-only "$build/libmalgyeol_npu.so" | awk '{ print $NF }' | sed 's/@.*//' | grep -v '^mg_npu_' || true)
[ -z "$extra" ] || { echo "내보내면 안 되는 기호: $extra" | head -5 >&2; exit 1; }
mkdir -p "$device"
for file in mg-npu libmalgyeol_npu.so libnpuprobe.so; do "$strip" -o "$device/$file" "$build/$file"; done
cp "$ort/lib/libonnxruntime.so" "$aar/ep/jni/arm64-v8a/libonnxruntime_providers_qnn.so" "$device/"
# 앱에 싣는 것과 같은 QNN 라이브러리. 칩마다 다른 것(Stub, Skel)은 QNN 이 휴대폰을 보고 고른다.
grep -o 'aar/runtime/[^"]*' "$root/scripts/npu/libraries.lock.json" | while read -r path; do cp "$(dirname "$aar")/$path" "$device/"; done

"$root/scripts/asr/build_android.sh" cpu
for file in mg-asr libmalgyeol_asr.so; do "$strip" -o "$device/$file" "$root/native/asr/build/android-cpu/$file"; done

# 시험 앱. 화면 하나뿐이라 Gradle 없이 도구를 바로 부른다.
tools=$(ls -d "$sdk"/build-tools/* | sort -V | tail -1)
platform=$(ls -d "$sdk"/platforms/android-* | sort -V | tail -1)/android.jar
app=$source/build/app
rm -rf "$app" && mkdir -p "$app/classes" "$app/stage/lib/arm64-v8a" "$app/stage/assets/probe"
javac -nowarn --release 17 -cp "$platform" -d "$app/classes" "$source"/probe-app/java/app/malgyeol/npuprobe/*.java 2>&1 | grep -v 'system modules' || true
"$tools/d8" --min-api 33 --lib "$platform" --output "$app/stage" "$app"/classes/app/malgyeol/npuprobe/*.class
cp "$device"/*.so "$app/stage/lib/arm64-v8a/"
rm "$app/stage/lib/arm64-v8a/libmalgyeol_asr.so" # 시험 앱은 encoder 만 돌린다
cp "$probe"/{probe_ctx.onnx,probe_ctx_qnn.bin,x.f16} "$app/stage/assets/probe/"
"$tools/aapt2" link -o "$app/unaligned.apk" -I "$platform" --manifest "$source/probe-app/AndroidManifest.xml"
(cd "$app/stage" && zip -qr ../unaligned.apk classes.dex lib assets)
"$tools/zipalign" -f -P 16 4 "$app/unaligned.apk" "$app/aligned.apk"
"$tools/apksigner" sign --ks "$HOME/.android/debug.keystore" --ks-pass pass:android --out "$source/build/npuprobe.apk" "$app/aligned.apk"
"$tools/aapt2" dump permissions "$source/build/npuprobe.apk"
ls -l "$device" "$source/build/npuprobe.apk" | awk '{ print $5, $9 }'
