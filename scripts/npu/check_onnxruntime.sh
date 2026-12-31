#!/bin/bash
# libonnxruntime.so 에 원격 측정이나 이 컴퓨터의 경로가 들어 있지 않은지, NDK 의 보호가 빠지지 않았는지 본다. 하나라도 어긋나면 실패한다.
#
#   scripts/npu/check_onnxruntime.sh <libonnxruntime.so>
set -euo pipefail

library=$1
ndk=${ANDROID_NDK_HOME:-${ANDROID_HOME:-$HOME/Library/Android/sdk}/ndk/27.1.12297006}
tools=$(echo "$ndk"/toolchains/llvm/prebuilt/*/bin)
# 1DS SDK 의 이름공간과 자리, 그것을 부르는 ORT 의 클래스, Java 쪽 다리, 자료를 보내는 주소
traces='Microsoft.{0,2}Applications|PosixTelemetry|posix/telemetry\.cc|onnxruntime[_/]telemetry|HttpClient_Android|EventsSDK|events\.data\.microsoft\.com|ORT_DISABLE_TELEMETRY'

found=$({ "$tools/llvm-strings" "$library"; "$tools/llvm-nm" -DC "$library"; } | grep -cE "$traces" || true)
echo "원격 측정의 흔적: $found"
paths=$("$tools/llvm-strings" "$library" | grep -c "$HOME" || true)
echo "이 컴퓨터의 경로: $paths"
echo "네트워크 함수: $("$tools/llvm-nm" -D --undefined-only "$library" | grep -cwE 'socket|connect|getaddrinfo|send|sendto' || true)"
# 스택 보호와 _FORTIFY_SOURCE 가 켜져 있으면 밖에서 가져오는 함수다
guards=$("$tools/llvm-nm" -D --undefined-only "$library" | grep -oE '__\w+_chk(_fail)?' | sort -u | tr '\n' ' ' || true)
echo "보호: ${guards:-없음}"
echo "내보내는 기호: $("$tools/llvm-nm" -D --defined-only "$library" | wc -l | tr -d ' ')"
echo "LOAD 정렬: $("$tools/llvm-readelf" -lW "$library" | awk '/LOAD/ { print $NF }' | sort -u | tr '\n' ' ')"
"$tools/llvm-strings" "$library" | grep 'ORT Build Info' | cut -c1-160
echo "$(wc -c <"$library") B, SHA-256 $(shasum -a 256 "$library" | cut -d' ' -f1)"
[ "$found" = 0 ] && [ "$paths" = 0 ] && [[ $guards == *__stack_chk_fail* && $guards == *_chk\ * ]]
