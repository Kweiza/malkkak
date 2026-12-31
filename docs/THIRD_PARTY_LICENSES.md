# 출처와 라이선스

말깍의 코드는 [Apache License 2.0](../LICENSE) 입니다. 아래는 그 라이선스가 아니라 저마다의 라이선스를 따르는 것들입니다.

앱에 들어 있는 남의 것과 그 라이선스입니다. 앱에서는 **설정 → 출처와 라이선스** 에서 같은 목록과 라이선스 전문을 볼 수 있고, 인터넷이 없는 판에서도 열립니다. 법률 검토가 아니라 원문을 읽고 정리한 것입니다.

## 모델

앱에 들어 있지 않고 사용자가 설치합니다. 고정한 revision 과 SHA-256 은 `core/modelmanager/src/main/resources` 의 목록에 있습니다.

| 모델 | 라이선스 | 고친 점 |
|---|---|---|
| [CohereLabs/cohere-transcribe-2.0](https://huggingface.co/CohereLabs/cohere-transcribe-2.0) | Apache-2.0 | [handy-computer 의 GGUF 변환](https://huggingface.co/handy-computer/cohere-transcribe-2.0-gguf)을 고치지 않고 그대로 씁니다 |
| 위 모델의 encoder 를 NPU 에서 돌게 바꾼 「빠른 전사」. 칩마다 하나씩이고 휴대폰에는 맞는 것 하나만 설치됩니다: [kweiza/cohere-transcribe-2.0-encoder-w8-sm8650](https://huggingface.co/kweiza/cohere-transcribe-2.0-encoder-w8-sm8650), [kweiza/cohere-transcribe-2.0-encoder-w8-sm8750](https://huggingface.co/kweiza/cohere-transcribe-2.0-encoder-w8-sm8750), [kweiza/cohere-transcribe-2.0-encoder-w8-sm8850](https://huggingface.co/kweiza/cohere-transcribe-2.0-encoder-w8-sm8850) | Apache-2.0 | encoder 만 떼어 가중치를 8비트로 줄이고 칩에 맞는 NPU 형식(QNN 문맥 바이너리)으로 컴파일했습니다. 셋 다 같은 라이선스로 공개해 두었습니다 |
| [nvidia/Nemotron-3-Diarization](https://huggingface.co/nvidia/Nemotron-3-Diarization) | OpenMDW-1.1 | 공식 파일을 휴대폰에서 GGUF 로 바꿉니다. 값은 바꾸지 않습니다 |

OpenMDW-1.1 은 SPDX 목록 3.29.0 에 아직 없습니다. 그래서 이름만 적지 않고 전문을 앱에 넣었습니다.

## 네이티브 엔진

`libmalgyeol_engine.so` 와 `libmalgyeol_attribution.so` 에 함께 컴파일됩니다. 소스는 `scripts/asr/assets.lock.json` 이 고정한 커밋에서 받습니다.

| 이름 | 판 | 라이선스 | 저작권자 | 쓰임 |
|---|---|---|---|---|
| [transcribe.cpp](https://github.com/handy-computer/transcribe.cpp) | fcdf11c | MIT | The transcribe.cpp authors | 전사 엔진 |
| [ggml](https://github.com/ggml-org/ggml) | transcribe.cpp 에 포함 | MIT | The ggml authors. YaRN 부분은 Jeffrey Quesnelle and Bowen Peng | 두 엔진의 텐서 계산 |
| [llamafile](https://github.com/mozilla-ai/llamafile) sgemm | ggml 에 포함 | MIT | Mozilla Foundation | 행렬곱 |
| [llama.cpp](https://github.com/ggml-org/llama.cpp) unicode | transcribe.cpp 에 포함 | MIT | The ggml authors | 토크나이저 |
| [miniz](https://github.com/richgel999/miniz) | 3.1.1, transcribe.cpp 에 포함 | MIT | RAD Game Tools and Valve Software, Rich Geldreich and Tenacious Software LLC | 압축률 계산(앱에서는 부르지 않음) |
| [Silero VAD](https://github.com/snakers4/silero-vad) 에서 옮긴 코드 | 6.2.3, transcribe.cpp 에 포함 | MIT | Silero Team | 말소리 찾기(앱에서는 부르지 않음) |
| [SLEEF](https://github.com/shibatch/sleef) `xlogf` 를 옮긴 코드 | transcribe.cpp 에 포함 | BSL-1.0 | Naoki Shibata and contributors | 로그 계산 |
| [Vulkan-Headers](https://github.com/KhronosGroup/Vulkan-Headers) | 6802bb4 | Apache-2.0 | The Khronos Group Inc. | 헤더만 |
| [SPIRV-Headers](https://github.com/KhronosGroup/SPIRV-Headers) | 4965431 | MIT-Khronos-old | The Khronos Group Inc. | 헤더만 |
| LLVM libc++, libc++abi, libunwind | Android NDK 27.1.12297006 | Apache-2.0 WITH LLVM-exception | The LLVM Project | C++ 실행 라이브러리(정적 링크) |

## NPU 로 전사하는 라이브러리

앱에 따로 실리는 열 파일입니다. 저장소에는 넣지 않고, 자리와 SHA-256 만 `scripts/npu/libraries.lock.json` 에 고정합니다.

| 이름 | 판 | 라이선스 | 저작권자 | 쓰임 |
|---|---|---|---|---|
| [ONNX Runtime](https://github.com/microsoft/onnxruntime) | 1.30.0 (f2c39fe) | MIT | Microsoft Corporation | 그래프 실행. 공식 배포본에는 원격 측정이 켜져 있어 빼고 직접 만들었습니다(`scripts/npu/build_onnxruntime.sh`) |
| [ONNX Runtime QNN Execution Provider](https://github.com/onnxruntime/onnxruntime-qnn) | 2.9.0 | MIT | Qualcomm Technologies, Inc., Microsoft Corporation | ONNX Runtime 과 QNN 을 잇는 것 |
| Qualcomm AI Engine Direct(QNN) `libQnnHtp`, `libQnnSystem`, `libQnnHtpV75`, `V79`, `V81` 의 `Stub` 과 `Skel` | 2.53.0 | Qualcomm AI Stack License | Qualcomm Technologies, Inc. | NPU 를 부르는 것. **앱에 넣은 채로만 나눠 줄 수 있고**, 라이브러리만 따로 내보내지 못합니다 |

ONNX Runtime 에 링크된 것입니다. 만들 때 실제로 링크한 목록에서 옮겼습니다.

| 이름 | 판 | 라이선스 |
|---|---|---|
| [Abseil](https://github.com/abseil/abseil-cpp) | 20250814.0 | Apache-2.0 |
| [Arm KleidiAI](https://github.com/ARM-software/kleidiai) | 1.20.0 | Apache-2.0 |
| [Boost.Mp11](https://github.com/boostorg/mp11) | 1.82.0 | BSL-1.0 |
| [cpuinfo](https://github.com/pytorch/cpuinfo) | 66ee79c | BSD-2-Clause |
| [date](https://github.com/HowardHinnant/date) | 3.0.1 | MIT |
| [Eigen](https://github.com/eigen-mirror/eigen) | 1d8b82b | MPL-2.0 (고치지 않고 썼습니다) |
| [FlatBuffers](https://github.com/google/flatbuffers) | 23.5.26 | Apache-2.0 |
| [Guidelines Support Library](https://github.com/microsoft/GSL) | 4.2.1 | MIT |
| [JSON for Modern C++](https://github.com/nlohmann/json) | 3.11.3 | MIT |
| [ONNX](https://github.com/onnx/onnx) | 1.22.0 | Apache-2.0 |
| [Protocol Buffers](https://github.com/protocolbuffers/protobuf), utf8_range | 33.6 | BSD-3-Clause, MIT |
| [RE2](https://github.com/google/re2) | 2024-07-02 | BSD-3-Clause |
| [SafeInt](https://github.com/dcleblanc/SafeInt) | 3.0.28 | MIT |

## 그림과 소리

| 이름 | 라이선스 | 고친 점 |
|---|---|---|
| [Material Symbols](https://github.com/google/material-design-icons) (Google) | Apache-2.0 | `scripts/android/fetch_icons.sh` 로 받은 벡터 그림 |
| [FLEURS](https://huggingface.co/datasets/google/fleurs) ko_kr, revision `70bb2e84b976b7e960aa89f1c648e09c59f894dd` (Google) | CC-BY-4.0 | test 의 앞 세 문장을 이어 붙이고 16비트 WAV 로 바꿨습니다(42.6초). 벤치마크에만 씁니다. 만드는 법은 `bench/asr/make_app_sample.py` |

앱 아이콘은 직접 만들었습니다.

## 저장소에만 있고 앱에는 들어가지 않는 것

| 이름 | 라이선스 | 쓰임과 고친 점 |
|---|---|---|
| [한국어 위키백과](https://ko.wikipedia.org) 문서 제목(kowiki 20261201) | CC-BY-SA-4.0 | `bench/asr/word_lists/unrelated_*.txt`. 무작위로 뽑아 추렸습니다 |
| [FLEURS](https://huggingface.co/datasets/google/fleurs) ko_kr (Google) | CC-BY-4.0 | `bench/asr/word_lists/fleurs_names.tsv`. 정답 글에 나오는 고유 명사를 뽑고 발음을 적었습니다 |

## 라이브러리

릴리스 앱(online)에 실제로 들어가는 의존성의 POM 에서 [licensee](https://github.com/cashapp/licensee) 플러그인이 뽑은 것입니다. 허용하지 않은 라이선스가 끼면 빌드가 멈추고, 이 표가 실제와 다르면 `LicensesTest` 가 실패합니다. 다를 때는 시험이 만든 `app/build/third-party-libraries.md` 의 줄로 바꿉니다.

BSD-3-Clause 하나는 DataStore 가 품은 Protocol Buffers(Copyright 2008 Google Inc.)입니다. `androidx.sqlite:sqlite-bundled` 가 품은 SQLite 는 퍼블릭 도메인입니다.

<!-- 라이브러리 시작 -->

| 라이브러리 | 버전 | 라이선스 |
|---|---|---|
| androidx.activity:activity | 1.13.1 | Apache-2.0 |
| androidx.activity:activity-compose | 1.13.1 | Apache-2.0 |
| androidx.activity:activity-ktx | 1.13.1 | Apache-2.0 |
| androidx.annotation:annotation | 1.10.0 | Apache-2.0 |
| androidx.annotation:annotation-experimental | 1.5.0 | Apache-2.0 |
| androidx.annotation:annotation-jvm | 1.10.0 | Apache-2.0 |
| androidx.arch.core:core-common | 2.2.0 | Apache-2.0 |
| androidx.arch.core:core-runtime | 2.2.0 | Apache-2.0 |
| androidx.autofill:autofill | 1.0.0 | Apache-2.0 |
| androidx.collection:collection | 1.6.0 | Apache-2.0 |
| androidx.collection:collection-jvm | 1.6.0 | Apache-2.0 |
| androidx.collection:collection-ktx | 1.6.0 | Apache-2.0 |
| androidx.compose.animation:animation | 1.13.1 | Apache-2.0 |
| androidx.compose.animation:animation-android | 1.13.1 | Apache-2.0 |
| androidx.compose.animation:animation-core | 1.13.1 | Apache-2.0 |
| androidx.compose.animation:animation-core-android | 1.13.1 | Apache-2.0 |
| androidx.compose.foundation:foundation | 1.13.1 | Apache-2.0 |
| androidx.compose.foundation:foundation-android | 1.13.1 | Apache-2.0 |
| androidx.compose.foundation:foundation-layout | 1.13.1 | Apache-2.0 |
| androidx.compose.foundation:foundation-layout-android | 1.13.1 | Apache-2.0 |
| androidx.compose.material3:material3 | 1.5.0 | Apache-2.0 |
| androidx.compose.material3:material3-android | 1.5.0 | Apache-2.0 |
| androidx.compose.material3:material3-ripple | 1.5.0 | Apache-2.0 |
| androidx.compose.material3:material3-ripple-android | 1.5.0 | Apache-2.0 |
| androidx.compose.material:material-ripple | 1.13.1 | Apache-2.0 |
| androidx.compose.material:material-ripple-android | 1.13.1 | Apache-2.0 |
| androidx.compose.runtime:runtime | 1.13.1 | Apache-2.0 |
| androidx.compose.runtime:runtime-android | 1.13.1 | Apache-2.0 |
| androidx.compose.runtime:runtime-annotation | 1.13.1 | Apache-2.0 |
| androidx.compose.runtime:runtime-annotation-android | 1.13.1 | Apache-2.0 |
| androidx.compose.runtime:runtime-retain | 1.13.1 | Apache-2.0 |
| androidx.compose.runtime:runtime-retain-android | 1.13.1 | Apache-2.0 |
| androidx.compose.runtime:runtime-saveable | 1.13.1 | Apache-2.0 |
| androidx.compose.runtime:runtime-saveable-android | 1.13.1 | Apache-2.0 |
| androidx.compose.ui:ui | 1.13.1 | Apache-2.0 |
| androidx.compose.ui:ui-android | 1.13.1 | Apache-2.0 |
| androidx.compose.ui:ui-geometry | 1.13.1 | Apache-2.0 |
| androidx.compose.ui:ui-geometry-android | 1.13.1 | Apache-2.0 |
| androidx.compose.ui:ui-graphics | 1.13.1 | Apache-2.0 |
| androidx.compose.ui:ui-graphics-android | 1.13.1 | Apache-2.0 |
| androidx.compose.ui:ui-text | 1.13.1 | Apache-2.0 |
| androidx.compose.ui:ui-text-android | 1.13.1 | Apache-2.0 |
| androidx.compose.ui:ui-tooling-preview | 1.13.1 | Apache-2.0 |
| androidx.compose.ui:ui-tooling-preview-android | 1.13.1 | Apache-2.0 |
| androidx.compose.ui:ui-unit | 1.13.1 | Apache-2.0 |
| androidx.compose.ui:ui-unit-android | 1.13.1 | Apache-2.0 |
| androidx.compose.ui:ui-util | 1.13.1 | Apache-2.0 |
| androidx.compose.ui:ui-util-android | 1.13.1 | Apache-2.0 |
| androidx.concurrent:concurrent-futures | 1.2.0 | Apache-2.0 |
| androidx.core:core | 1.20.0 | Apache-2.0 |
| androidx.core:core-ktx | 1.20.0 | Apache-2.0 |
| androidx.core:core-viewtree | 1.0.0 | Apache-2.0 |
| androidx.customview:customview | 1.0.0 | Apache-2.0 |
| androidx.customview:customview-poolingcontainer | 1.0.0 | Apache-2.0 |
| androidx.datastore:datastore | 1.3.0 | Apache-2.0 |
| androidx.datastore:datastore-android | 1.3.0 | Apache-2.0 |
| androidx.datastore:datastore-core | 1.3.0 | Apache-2.0 |
| androidx.datastore:datastore-core-android | 1.3.0 | Apache-2.0 |
| androidx.datastore:datastore-core-okio | 1.3.0 | Apache-2.0 |
| androidx.datastore:datastore-core-okio-jvm | 1.3.0 | Apache-2.0 |
| androidx.datastore:datastore-preferences | 1.3.0 | Apache-2.0 |
| androidx.datastore:datastore-preferences-android | 1.3.0 | Apache-2.0 |
| androidx.datastore:datastore-preferences-core | 1.3.0 | Apache-2.0 |
| androidx.datastore:datastore-preferences-core-android | 1.3.0 | Apache-2.0 |
| androidx.datastore:datastore-preferences-external-protobuf | 1.3.0 | BSD-3-Clause |
| androidx.datastore:datastore-preferences-proto | 1.3.0 | Apache-2.0 |
| androidx.emoji2:emoji2 | 1.7.0 | Apache-2.0 |
| androidx.exifinterface:exifinterface | 1.3.6 | Apache-2.0 |
| androidx.fragment:fragment | 1.5.4 | Apache-2.0 |
| androidx.graphics:graphics-path | 1.1.0 | Apache-2.0 |
| androidx.graphics:graphics-shapes | 1.0.1 | Apache-2.0 |
| androidx.graphics:graphics-shapes-android | 1.0.1 | Apache-2.0 |
| androidx.hilt:hilt-lifecycle-viewmodel | 1.4.0 | Apache-2.0 |
| androidx.hilt:hilt-lifecycle-viewmodel-compose | 1.4.0 | Apache-2.0 |
| androidx.interpolator:interpolator | 1.0.0 | Apache-2.0 |
| androidx.lifecycle:lifecycle-common | 2.11.1 | Apache-2.0 |
| androidx.lifecycle:lifecycle-common-java8 | 2.11.1 | Apache-2.0 |
| androidx.lifecycle:lifecycle-common-jvm | 2.11.1 | Apache-2.0 |
| androidx.lifecycle:lifecycle-livedata | 2.11.1 | Apache-2.0 |
| androidx.lifecycle:lifecycle-livedata-core | 2.11.1 | Apache-2.0 |
| androidx.lifecycle:lifecycle-livedata-core-ktx | 2.11.1 | Apache-2.0 |
| androidx.lifecycle:lifecycle-process | 2.11.1 | Apache-2.0 |
| androidx.lifecycle:lifecycle-runtime | 2.11.1 | Apache-2.0 |
| androidx.lifecycle:lifecycle-runtime-android | 2.11.1 | Apache-2.0 |
| androidx.lifecycle:lifecycle-runtime-compose | 2.11.1 | Apache-2.0 |
| androidx.lifecycle:lifecycle-runtime-compose-android | 2.11.1 | Apache-2.0 |
| androidx.lifecycle:lifecycle-runtime-ktx | 2.11.1 | Apache-2.0 |
| androidx.lifecycle:lifecycle-runtime-ktx-android | 2.11.1 | Apache-2.0 |
| androidx.lifecycle:lifecycle-service | 2.11.1 | Apache-2.0 |
| androidx.lifecycle:lifecycle-viewmodel | 2.11.1 | Apache-2.0 |
| androidx.lifecycle:lifecycle-viewmodel-android | 2.11.1 | Apache-2.0 |
| androidx.lifecycle:lifecycle-viewmodel-compose | 2.11.1 | Apache-2.0 |
| androidx.lifecycle:lifecycle-viewmodel-compose-android | 2.11.1 | Apache-2.0 |
| androidx.lifecycle:lifecycle-viewmodel-ktx | 2.11.1 | Apache-2.0 |
| androidx.lifecycle:lifecycle-viewmodel-savedstate | 2.11.1 | Apache-2.0 |
| androidx.lifecycle:lifecycle-viewmodel-savedstate-android | 2.11.1 | Apache-2.0 |
| androidx.loader:loader | 1.0.0 | Apache-2.0 |
| androidx.media3:media3-common | 1.11.2 | Apache-2.0 |
| androidx.media3:media3-container | 1.11.2 | Apache-2.0 |
| androidx.media3:media3-database | 1.11.2 | Apache-2.0 |
| androidx.media3:media3-datasource | 1.11.2 | Apache-2.0 |
| androidx.media3:media3-decoder | 1.11.2 | Apache-2.0 |
| androidx.media3:media3-exoplayer | 1.11.2 | Apache-2.0 |
| androidx.media3:media3-extractor | 1.11.2 | Apache-2.0 |
| androidx.media3:media3-session | 1.11.2 | Apache-2.0 |
| androidx.media:media | 1.7.0 | Apache-2.0 |
| androidx.navigation:navigation-common | 2.10.2 | Apache-2.0 |
| androidx.navigation:navigation-common-android | 2.10.2 | Apache-2.0 |
| androidx.navigation:navigation-compose | 2.10.2 | Apache-2.0 |
| androidx.navigation:navigation-compose-android | 2.10.2 | Apache-2.0 |
| androidx.navigation:navigation-runtime | 2.10.2 | Apache-2.0 |
| androidx.navigation:navigation-runtime-android | 2.10.2 | Apache-2.0 |
| androidx.navigationevent:navigationevent | 1.1.2 | Apache-2.0 |
| androidx.navigationevent:navigationevent-android | 1.1.2 | Apache-2.0 |
| androidx.navigationevent:navigationevent-compose | 1.1.2 | Apache-2.0 |
| androidx.navigationevent:navigationevent-compose-android | 1.1.2 | Apache-2.0 |
| androidx.profileinstaller:profileinstaller | 1.4.0 | Apache-2.0 |
| androidx.room3:room3-common | 3.0.3 | Apache-2.0 |
| androidx.room3:room3-common-jvm | 3.0.3 | Apache-2.0 |
| androidx.room3:room3-runtime | 3.0.3 | Apache-2.0 |
| androidx.room3:room3-runtime-android | 3.0.3 | Apache-2.0 |
| androidx.savedstate:savedstate | 1.5.0 | Apache-2.0 |
| androidx.savedstate:savedstate-android | 1.5.0 | Apache-2.0 |
| androidx.savedstate:savedstate-compose | 1.5.0 | Apache-2.0 |
| androidx.savedstate:savedstate-compose-android | 1.5.0 | Apache-2.0 |
| androidx.savedstate:savedstate-ktx | 1.5.0 | Apache-2.0 |
| androidx.sqlite:sqlite | 2.7.1 | Apache-2.0 |
| androidx.sqlite:sqlite-android | 2.7.1 | Apache-2.0 |
| androidx.sqlite:sqlite-async | 2.7.1 | Apache-2.0 |
| androidx.sqlite:sqlite-async-android | 2.7.1 | Apache-2.0 |
| androidx.sqlite:sqlite-bundled | 2.7.1 | Apache-2.0 |
| androidx.sqlite:sqlite-bundled-android | 2.7.1 | Apache-2.0 |
| androidx.sqlite:sqlite-framework | 2.7.1 | Apache-2.0 |
| androidx.sqlite:sqlite-framework-android | 2.7.1 | Apache-2.0 |
| androidx.startup:startup-runtime | 1.1.1 | Apache-2.0 |
| androidx.tracing:tracing | 2.0.1 | Apache-2.0 |
| androidx.tracing:tracing-android | 2.0.1 | Apache-2.0 |
| androidx.versionedparcelable:versionedparcelable | 1.1.1 | Apache-2.0 |
| androidx.viewpager:viewpager | 1.0.0 | Apache-2.0 |
| androidx.window:window | 1.5.0 | Apache-2.0 |
| androidx.window:window-core | 1.5.0 | Apache-2.0 |
| androidx.window:window-core-android | 1.5.0 | Apache-2.0 |
| com.google.code.findbugs:jsr305 | 3.0.2 | Apache-2.0 |
| com.google.dagger:dagger | 2.61 | Apache-2.0 |
| com.google.dagger:dagger-lint-aar | 2.61 | Apache-2.0 |
| com.google.dagger:hilt-android | 2.61 | Apache-2.0 |
| com.google.dagger:hilt-core | 2.61 | Apache-2.0 |
| com.google.guava:failureaccess | 1.0.2 | Apache-2.0 |
| com.google.guava:guava | 33.3.1-android | Apache-2.0 |
| com.google.guava:listenablefuture | 9999.0-empty-to-avoid-conflict-with-guava | Apache-2.0 |
| com.squareup.okio:okio | 3.17.0 | Apache-2.0 |
| com.squareup.okio:okio-jvm | 3.17.0 | Apache-2.0 |
| jakarta.inject:jakarta.inject-api | 2.0.1 | Apache-2.0 |
| javax.inject:javax.inject | 1 | Apache-2.0 |
| org.jetbrains.kotlin:kotlin-stdlib | 2.5.0 | Apache-2.0 |
| org.jetbrains.kotlinx:atomicfu | 0.28.0 | Apache-2.0 |
| org.jetbrains.kotlinx:atomicfu-jvm | 0.28.0 | Apache-2.0 |
| org.jetbrains.kotlinx:kotlinx-coroutines-android | 1.11.0 | Apache-2.0 |
| org.jetbrains.kotlinx:kotlinx-coroutines-core | 1.11.0 | Apache-2.0 |
| org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm | 1.11.0 | Apache-2.0 |
| org.jetbrains.kotlinx:kotlinx-serialization-core | 1.13.0 | Apache-2.0 |
| org.jetbrains.kotlinx:kotlinx-serialization-core-jvm | 1.13.0 | Apache-2.0 |
| org.jetbrains.kotlinx:kotlinx-serialization-json | 1.13.0 | Apache-2.0 |
| org.jetbrains.kotlinx:kotlinx-serialization-json-jvm | 1.13.0 | Apache-2.0 |
| org.jetbrains:annotations | 23.0.0 | Apache-2.0 |
| org.jspecify:jspecify | 1.0.0 | Apache-2.0 |

<!-- 라이브러리 끝 -->
