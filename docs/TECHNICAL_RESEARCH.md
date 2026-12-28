# 런타임 · 가속 · 라이선스 조사

- 조사일: 2026-12-29 (KST). 아래 revision 은 모두 이날 조회한 값이다.
- 범위: `docs/SPEC.md` 3, 4, 5, 13절. 대상 기기는 Galaxy S24 Ultra(SM8650, Adreno 750, Hexagon v75).
- 조사하는 동안 연결된 실기기가 없었다(`adb devices` 가 비어 있음). **S24 Ultra 에서 우리가 돌려 본 것은 하나도 없다.** 속도, 메모리, 발열, GPU/NPU 가속은 전부 「미검증」이다.

## 0. 결론

| 물음 | 답 |
|---|---|
| 1. 전사 런타임 | transcribe.cpp, multimodal.cpp, CrispASR 셋 다 Cohere 2.0 2B 와 단어 타임스탬프를 지원한다. Vulkan 코드가 있는 것은 transcribe.cpp 와 CrispASR 이고, multimodal.cpp 의 Android 판은 CPU 전용이다. Adreno 750 Vulkan 은 드라이버 오류가 많고, Q8_0 은 오답 보고가 있다. |
| 2. Hexagon FP16 | 길은 있다. SM8650 은 HTP v75 이고 FP16 연산을 지원하며, 일반 앱은 unsigned PD 로 접근한다. 고정 shape 이 필요하고, FP16 encoder(약 3.9 GB)는 세션 하나의 한도(3.75 GB)를 넘어 나눠야 한다. 실기기 동작은 미검증이다. |
| 3. mortenfc NPU 모델 | decoder 와 타임스탬프 헤드는 공식과 같고, **encoder 는 다르다**(Nordic LoRA 혼합 + 4비트). 한국어 수치가 없다. 기본 모델로 쓸 수 없다. |
| 4. 화자 분리 런타임 | Android 에 가장 가까운 것은 transcribe.cpp 의 `nemotron3_diar` 다. 공식 q8_0 GGUF 는 **NVIDIA NeMo-Speech.cpp 용**이고 transcribe.cpp 는 읽지 못한다(직접 확인). |
| 5. 라이선스 | 두 모델 모두 앱 배포와 가중치 재배포가 된다. Qualcomm QNN `.so` 는 앱 안에 넣어 배포할 수만 있고 따로 올릴 수 없다. |
| 6. 16KB page | 우리가 빌드한 transcribe.cpp 와 확인한 AAR 의 arm64 `.so` 는 모두 16KB 정렬이다. DSP 가 싣는 `libQnnHtpV*Skel.so` 만 4KB 다. |

추천 구성은 [8절](#8-추천-구성)에 있다.

## 1. 표기와 확인한 판

### 1.1 근거 표기

| 표기 | 뜻 |
|---|---|
| [실측] | 이번 조사에서 직접 돌리거나 파일을 재서 확인했다 |
| [코드] | 소스나 모델 파일 헤더에서 확인했다. 돌려 보지는 않았다 |
| [주장] | README, 모델 카드, 공식 문서에 적힌 말이다. 우리가 재현하지 않았다 |
| [이슈] | 이슈나 PR 에 올라온 제3자 보고다 |
| [추론] | 위의 근거로 미루어 본 것이다 |
| 미검증 | 확인하지 못했다 |

소스 경로는 `~/Developments/malgyeol/third_party/` 아래를 기준으로 적는다.

### 1.2 모델

| 저장소 (huggingface.co) | revision | 고친 날 | 라이선스 | 메모 |
|---|---|---|---|---|
| [CohereLabs/cohere-transcribe-2.0](https://huggingface.co/CohereLabs/cohere-transcribe-2.0) | `e7a14c47621a0b2f905fe22e42f601ac0e218201` | 2026-12-14 | Apache-2.0 | BF16 safetensors 4,294,823,566 B, 접근 제한 없음 |
| [handy-computer/cohere-transcribe-2.0-gguf](https://huggingface.co/handy-computer/cohere-transcribe-2.0-gguf) | `c5ee570b152bafdede71a08da15a10526d889209` | 2026-12-07 | Apache-2.0 | F16 과 BF16 각 4,343,263,616 B, Q8_0 2,352,361,856 B |
| [mortenfc/cohere-transcribe-2-npu](https://huggingface.co/mortenfc/cohere-transcribe-2-npu) | `11dee593381c38352c7ba10df7f8ea956f2f3c23` | 2026-12-15 | Apache-2.0 | 4절 |
| [mortenfc/cohere-transcribe-2-nordic](https://huggingface.co/mortenfc/cohere-transcribe-2-nordic) | `3e371ed43185783c74381d7474eb1421abacfd7b` | 2026-12-22 | Apache-2.0 | NPU 판의 원본 |
| [gn64/cohere-transcribe-2-2b-onnx-int8](https://huggingface.co/gn64/cohere-transcribe-2-2b-onnx-int8) | `dea20293acc6bc8190b7c63c2a2eeb5ef0478627` | 2026-12-08 | Apache-2.0 | 2.4절 |
| [nvidia/Nemotron-3-Diarization](https://huggingface.co/nvidia/Nemotron-3-Diarization) | `52a432672732425e4c19765b9fec9b5810e6f4ba` | 2026-11-10 | OpenMDW-1.1 | `.nemo` 198,676,480 B, safetensors FP32 396,954,592 B, q8_0 GGUF 107,012,128 B |
| [handy-computer/Nemotron-3-Diarization-gguf](https://huggingface.co/handy-computer/Nemotron-3-Diarization-gguf) | `dfb4385f5adcd8a108821404b787dbf3835b4590` | 2026-12-07 | OpenMDW-1.1 | F16 200,706,784 B, Q8_0 108,664,384 B |
| [Emerald7664/nemotron-3-diarization-onnx-int8](https://huggingface.co/Emerald7664/nemotron-3-diarization-onnx-int8) | `4d36c25dfa21d5ea454a1e2122b6cc3a49b7a9b2` | 2026-09-27 | OpenMDW-1.1 | ONNX 107,243,199 B |
| [litert-community/Nemotron-3-Diarization-LiteRT](https://huggingface.co/litert-community/Nemotron-3-Diarization-LiteRT) | `0508a6a5a68ab9e87abeee8185760e3a10cb67d5` | 2026-12-16 | OpenMDW-1.1 | SPEC 밖에서 찾은 것 |

### 1.3 런타임과 도구

| 저장소 (github.com) | commit | 날짜 | 라이선스 |
|---|---|---|---|
| [handy-computer/transcribe.cpp](https://github.com/handy-computer/transcribe.cpp) v0.6.0 | `fcdf11ce393741db1bf7a84c9d3b6d74c6684866` | 2026-12-07 | MIT (번들 ggml 1.1.0) |
| [KittenML/multimodal.cpp](https://github.com/KittenML/multimodal.cpp) v0.1.5 | `d797e45df9a5d89a92d48ba31058753b7160ae07` | 2026-12-28 | Apache-2.0 |
| [CrispStrobe/CrispASR](https://github.com/CrispStrobe/CrispASR) v0.8.61 | `ae9ff06b3c6f78ae175d1c2c369988bd4f0d43da` | 2026-12-28 | MIT |
| [NVIDIA/NeMo-Speech.cpp](https://github.com/NVIDIA/NeMo-Speech.cpp) | `0ebf18b708e45a699177cb90814f81217eb0e598` | 2026-12-23 | Apache-2.0 |
| [ggml-org/ggml](https://github.com/ggml-org/ggml) v1.3.0 | `1b7fc2e968acd728a254926a97e673ce375e0942` | 2026-12-16 | MIT |
| [microsoft/onnxruntime](https://github.com/microsoft/onnxruntime) (최신 릴리스 1.32.0) | `ab4fade32988b80f1dd5ad20244dd31106227566` | 2026-12-28 | MIT |
| [onnxruntime/onnxruntime-qnn](https://github.com/onnxruntime/onnxruntime-qnn) (최신 릴리스 2.9.0) | `fa12c102042e6f1ac6fa94369de376018610a52e` | 2026-12-28 | MIT |
| [google-ai-edge/LiteRT](https://github.com/google-ai-edge/LiteRT) (최신 릴리스 2.5.0) | `e9281ea8d2b42b95e1463f6ea8e24fed46563734` | 2026-12-28 | Apache-2.0 |
| [qualcomm/ai-hub-models](https://github.com/qualcomm/ai-hub-models) v0.70.0 | `822d69e7e0a3548a4ea8795c7584967533e5e9ae` | 2026-12-24 | BSD-3-Clause |

QNN Execution Provider 는 이제 microsoft/onnxruntime 과 별도인 `onnxruntime/onnxruntime-qnn` 에서 플러그인으로 나온다. 2.9.0 은 QAIRT 2.53.0 과 ORT 1.30.0 을 기준으로 한다.

## 2. SPEC 4 항목별 표

### 2.1 전사 쪽

| 항목 | CohereLabs 공식 | transcribe.cpp | multimodal.cpp | CrispASR | mortenfc NPU | gn64 INT8 |
|---|---|---|---|---|---|---|
| Android ARM64 | 해당 없음 (PyTorch) | 공식 빌드와 문서 없음. 직접 빌드 성공 [실측], 실행 미검증 | 지원. AAR 과 패키지 스크립트 있음 [코드], S24 실행 보고 있음 [이슈] | `build-android.sh` 있음 [코드], 실행 미검증 | Android 앱에서 쓴다 [주장] | ORT 로 가능 [추론], 미검증 |
| Cohere 2.0 2B | 원본 | 지원 `src/arch/cohere_v2` [코드], Mac 에서 한국어 동작 [실측] | 지원 `docs/models/cohere-transcribe.md` [코드] | 지원 `src/cohere_v2.cpp` [코드] | encoder 가 공식과 다름 [실측] | 2B 를 변환한 것 [주장] |
| Nemotron 3 | 없음 | 지원 `src/arch/nemotron3_diar` [코드] | 지원 `docs/models/nemotron-diar.md` [코드] | 지원 `src/nemotron3_diar.cpp` [코드] | 없음 | 없음 |
| 단어 타임스탬프 | 지원 (CTC + 경계 헤드) | 지원 [실측] | 지원 [코드] | 지원 [코드] | 헤드 포함, 공식과 같은 가중치 [실측] | 미검증 |
| 정밀도 | BF16 | BF16, F16, Q8_0, Q6_K, Q5_K_M, Q4_K_M | bf16, q8_0, q4_k | f16, q8_0, q4_k 등 | encoder w4 + fp16 연산, decoder Q8_0 | INT8 동적 양자화 |
| Vulkan | 없음 | 있음 `TRANSCRIBE_VULKAN` (기본 꺼짐) [코드] | 없음. 로드맵에만 있음 [주장] | 있음 `--vulkan` [코드] | 없음 | 없음 |
| QNN HTP | 없음 | 없음. 번들 ggml 에 hexagon 백엔드 코드는 있으나 빌드 옵션이 없음 [코드] | 없음. 로드맵에만 있음 [주장] | 확인한 범위에 없음 | SM8650 용 있음 [코드] | 없음 (CPU 전용 연산) |
| Adreno GPU | 없음 | Vulkan 경유, 미검증 | 없음 | Vulkan 경유, 미검증 | 없음 | 없음 |
| 변환 과정 | 원본 | `scripts/convert-cohere_v2.py` | `tools/convert_cohere_transcribe_gguf.py` | 자체 GGUF 형식, 배포본 [cstr/cohere-transcribe-2.0-GGUF](https://huggingface.co/cstr/cohere-transcribe-2.0-GGUF) | QNN 문맥 바이너리만 배포 | 완성된 ONNX 배포 |
| CPU fallback | 해당 없음 | ggml 스케줄러가 CPU 를 항상 등록 `src/transcribe-load-common.cpp:458` [코드] | CPU 가 기본 | CPU 백엔드를 함께 둠 [코드] | decoder 는 GGUF 와 ONNX 로 따로 배포, NPU 밖에서 실행 | 전부 CPU |
| 라이선스 (가중치 / 코드) | Apache-2.0 | 배포 GGUF Apache-2.0 / MIT | Apache-2.0 / Apache-2.0 | Apache-2.0 / MIT | Apache-2.0 | Apache-2.0 |
| 앱 배포 | 가능 | 가능 | 가능 | 가능 | 가능하나 기본 모델로는 부적합 | 가능하나 부적합 |
| 내려받기 · 재배포 | 로그인 없이 받음, 고지 유지하면 재배포 가능 | 같음 | 같음 | 같음 | 같음 | 같음 |
| 16KB page | 해당 없음 | 직접 빌드한 `.so` 모두 정렬됨 [실측] | 16384 링크와 검사 코드 있음 `packaging/android/build_aar.sh:136` [코드] | 스크립트에 플래그 없음 [코드], NDK r28 이상이면 기본 적용 | 파일은 해당 없음, QNN 런타임은 7절 | 해당 없음 |

### 2.2 화자 분리 쪽

| 항목 | nvidia 공식 | NeMo-Speech.cpp | Emerald7664 INT8 | 참고: litert-community |
|---|---|---|---|---|
| Android ARM64 | 해당 없음 (NeMo, transformers) | 언급 없음 [코드]. 직접 이식해야 함 | ORT 로 가능 [추론], 미검증 | Kotlin 예제 앱 있음 [주장] |
| Cohere 2.0 2B | 없음 | 확인하지 않음 | 없음 | 없음 |
| Nemotron 3 | 원본 | 지원 [코드] | 1 스텝 그래프 [코드] | 지원, 고정 shape 그래프 [주장] |
| 단어 타임스탬프 | 해당 없음 (10 ms 화자 확률) | 해당 없음 | 해당 없음 | 해당 없음 |
| 정밀도 | FP32 safetensors, q8_0 GGUF | q8_0 GGUF 등 | INT8 (`MatMulInteger` 128개) [코드] | FP16 저장, FP32 또는 FP16 연산 |
| Vulkan | 없음 | 있음 [주장], Adreno 미검증 | 없음 | 없음 |
| QNN HTP | 없음 | 없음 | 없음 | 없음 |
| Adreno GPU | 없음 | 미검증 | 없음 | OpenCL 로 전 노드 실행, Galaxy S26 [주장]. S24 Ultra 미검증 |
| 변환 과정 | 원본 | 공식 GGUF 를 그대로 씀 | 완성본만 배포 | `conversion/` 스크립트 배포 |
| CPU fallback | 해당 없음 | ggml | 전부 CPU | LiteRT 의 CPU(XNNPACK) |
| 라이선스 (가중치 / 코드) | OpenMDW-1.1 | Apache-2.0 (코드) | OpenMDW-1.1 | OpenMDW-1.1 |
| 앱 배포 | 가능 | 가능 | 가능 | 가능 |
| 내려받기 · 재배포 | 로그인 없이 받음, 사본과 고지를 붙이면 재배포 가능 | 해당 없음 | 같음 | 같음 |
| 16KB page | 해당 없음 | 미검증 | 해당 없음 | `libLiteRt.so` 2.5.0 정렬됨 [실측] |

transcribe.cpp, multimodal.cpp, CrispASR 의 화자 분리는 5절에 따로 적는다.

### 2.3 런타임 쪽

| 항목 | ONNX Runtime + QNN EP | ggml | LiteRT | Qualcomm AI Hub |
|---|---|---|---|---|
| Android ARM64 | 지원. Maven 배포 [실측: AAR 확인] | 지원 [코드] | 지원. Maven 배포 [실측: AAR 확인] | 클라우드 변환과 원격 기기 시험. 계정 필요 |
| Cohere 2.0 2B | ONNX 변환본이 있어야 함 | 위의 런타임을 통해서 | `.litertlm` 이 있으나 영어 고정, 단어 타임스탬프 없음 [주장] | 목록에 없음 [코드] |
| Nemotron 3 | ONNX 변환본이 있어야 함 | 위의 런타임을 통해서 | 위 표 참고 | 목록에 없음. pyannote 만 있음 [코드] |
| 단어 타임스탬프 | 모델 그래프에 달림 | 모델 코드에 달림 | 모델 그래프에 달림 | 해당 없음 |
| FP32 / BF16 / FP16 / INT8 | HTP 는 FP16 과 INT8. BF16 은 SM8750 이상 [주장] | 넷 다. Adreno 에서는 3.2절 주의 | FP32, FP16, INT8 | QNN 과 같음 |
| Vulkan | 해당 없음 | 있음 | 문서에 WebGPU(Vulkan) 항목 있음 [주장], Android 적용은 미검증 | 없음 |
| QNN HTP | 지원 [주장], SM8650 코드 있음 [코드] | `ggml-hexagon` 이 v75 지원 [코드]. QNN 이 아니라 자체 커널 | Qualcomm AOT 와 기기 내 컴파일 [주장] | 지원 |
| Adreno GPU | QNN GPU 백엔드 있음, 미검증 | Vulkan, OpenCL | OpenCL, OpenGL [주장] | 지원 |
| 변환 과정 | 고정 shape ONNX, EPContext 문맥 바이너리 | GGUF 변환 스크립트 | tflite 변환 뒤 SoC 별 AOT | 클라우드에서 변환 |
| CPU fallback | 기본 켜짐. `session.disable_cpu_ep_fallback=1` 로 막아 확인할 수 있음 [주장] | 스케줄러가 op 단위로 CPU 로 보냄 | 가속기를 여럿 지정하면 지원 안 되는 연산을 CPU 로 넘김 [주장] | 해당 없음 |
| 코드 라이선스 | MIT + Qualcomm 런타임 별도 | MIT | Apache-2.0 + Qualcomm 런타임 별도 | BSD-3-Clause |
| 앱 배포 | 가능 (6절 조건) | 가능 | 가능 (6절 조건) | 변환물 조건은 미검증 |
| 재배포 | QNN `.so` 단독 재배포 불가 | 가능 | QNN `.so` 단독 재배포 불가 | 미검증 |
| 16KB page | 정렬됨. Skel 만 예외 [실측] | 빌드 옵션에 달림 | 정렬됨 [실측] | 해당 없음 |

### 2.4 gn64 INT8 을 직접 돌린 결과

Mac(arm64) CPU 에서 공식 저장소의 시험 음성을 넣고, 공식 저장소에 든 verbatim 출력과 비교했다 [실측]. 언어는 음성에 맞게 지정했다.

| 음성 | gn64 INT8, ORT 1.30.0 | 공식 출력과 비교 |
|---|---|---|
| `ko_kr-1679` (10.0초) | **빈 출력** (토큰 2개) | 공식은 「에어로스미스는 투어 콘서트에 남아 있는 공연들을 취소했다.」 |
| `ko_kr-1670` (25.8초) | 「미국 지질조사국 **천문지지락팀** … **플레그스테프**의 … 대학교로 **긴 글렌쿠스는** …」 | 공식은 「… 천문지질학팀 … 플래그스태프의 … 대학 소속인 글렌 쿠싱은 …」 |
| `ja_jp-1744` (10.0초) | 앞부분이 다른 문장으로 바뀜 | 크게 다름 |
| `en_us-1671` (10.0초) | 정상 | 같음 |
| `en_us-1852` (25.7초) | 거의 정상 | 끝의 인용 표기와 대소문자만 다름 |

- 한국어 두 개는 ORT 1.24.2 에서도 하나는 빈 출력, 하나는 깨진 문장이었다. KleidiAI 커널을 꺼도, 언어를 `<|unklang|>` 로 바꿔도 마찬가지였다.
- 영어는 되고 한국어와 일본어가 무너진다. **한국어에는 쓸 수 없다.** x86 이나 Android CPU 에서도 같은지는 미검증이다.
- 같은 한국어 음성 두 개를 transcribe.cpp Q8_0(Mac, Metal)에 넣으면 공식 문장과 글자까지 같다 [실측]. INT8 이라서가 아니라 이 변환본의 문제로 보인다 [추론].

## 3. 물음 1: 전사 런타임과 Adreno 750 Vulkan

### 3.1 세 런타임 비교

| | transcribe.cpp | multimodal.cpp | CrispASR |
|---|---|---|---|
| 단어 타임스탬프 방식 | CTC 정렬(8층) + 경계 헤드(24층), 10 ms | 같은 헤드 사용 | 같은 헤드 사용 |
| verbatim / clean | 지원 | 지원 | 지원 |
| Android GPU | Vulkan 빌드 성공 [실측], 실행 미검증 | 없음 (CPU 전용) | Vulkan 빌드 스크립트. Radeon 780M 에서만 측정했다고 적음 |
| C API | 있음 | JNI 와 AAR | 있음 |
| 화자 분리까지 한 런타임 | 됨 | 됨 | 됨 |

- transcribe.cpp 문서의 정확도 [주장]: LibriSpeech WER BF16 1.35 %, F16 1.36 %, Q8_0 1.37 %, Q4_K_M 1.38 %. FLEURS 한국어 CER Q8_0 4.05 %. 단어 시각은 양자화에 민감해 Q8_0 이상을 권한다.
- **BF16/F16 을 CPU 로 돌리면 F32 로 올려 약 13 GB 를 쓴다** [주장]. 12 GB 기기에서는 불가능하다. CPU 로 돌릴 때는 Q8_0(약 2.4~2.65 GB)이 현실적이다.
- multimodal.cpp PR #94 의 Galaxy S24(SM-S921U1, 8 GB) CPU 측정 [이슈]: 11초 영어에 bf16 55.6초, q8_0 7.2초, q4_k 7.1초. 최대 메모리 4136 / 2643 / 1757 MiB. `adb shell` 실행이고 q8_0 의 세 번 값이 35.1 / 6.8 / 7.2초로 흩어져, S24 Ultra 의 예상치로 쓰면 안 된다.
- 공식 모델 카드의 단어 시각 평가는 영어, 프랑스어, 네덜란드어뿐이다. **한국어 단어 시각 정확도는 미검증**이다.
- 무음 환각: CrispASR 에서 디지털 무음에 같은 말을 반복하는 문제가 있었고(이슈 #643, 2026-12-09 닫힘) 원인은 dither 가 없는 것이었다. transcribe.cpp 도 dither 를 쓰지 않는다(`src/arch/cohere_v2/weights.cpp:262`). 20초 디지털 무음을 Q8_0(Mac, Metal)에 넣었을 때는 빈 출력으로 정상이었다 [실측]. 길이와 정밀도를 바꾼 시험은 아직 없다.

### 3.2 Adreno 750 Vulkan 의 알려진 문제

모두 ggml-org/llama.cpp 의 이슈와 PR 이다. 「번들」은 transcribe.cpp `fcdf11c` 에 든 ggml 이다.

| 번호 | 내용 | 상태 | 번들에 있나 |
|---|---|---|---|
| [#29165](https://github.com/ggml-org/llama.cpp/pull/29165) | Galaxy S24(Adreno 750). 서브그룹을 쓰는 `mul_mat_vec` 파이프라인을 만들다 드라이버가 죽는다. **Q8_0, Q2_K~Q6_K, IQ4_XS 는 수정과 무관하게 오답**(상대 오차 0.06~0.31). F32, F16, BF16, Q4_0, Q5_0 등은 정확 | 열림 | 충돌 경로는 아래 #30826 으로 피할 가능성이 큼 [추론]. 오답은 남음 |
| [#30826](https://github.com/ggml-org/llama.cpp/pull/30826) | `subgroupAdd` 오답. Qualcomm 드라이버에서 서브그룹 연산을 끔 | 병합 2026-11-20 | 있음 `ggml-vulkan.cpp:4848` |
| [#30824](https://github.com/ggml-org/llama.cpp/pull/30824) | `rms_norm` 셰이더 오컴파일 | 병합 2026-11-18 | 있음 |
| [#30821](https://github.com/ggml-org/llama.cpp/pull/30821) | 8비트 벡터 pack/unpack 오컴파일 | 병합 2026-12-19 | **없음** (ggml v1.3.0 에도 없음) |
| [#35596](https://github.com/ggml-org/llama.cpp/pull/35596) | 한 번에 약 2초 넘게 제출하면 device lost | 병합 2026-12-23 | **없음** |
| [#34727](https://github.com/ggml-org/llama.cpp/pull/34727) | 헤드가 큰 attention 에서 행 수 제한 | 병합 2026-12-24 | **없음** |
| [#35603](https://github.com/ggml-org/llama.cpp/pull/35603) | 양자화 행렬곱의 fp16 셰이더가 몇 배 느려 fp32 셰이더로 바꾸자는 PR | 열림 | **없음** |
| [#29786](https://github.com/ggml-org/llama.cpp/issues/29786) | 진단 없이 abort (Adreno 830) | 닫힘 (해결됨으로 표시) | 고친 내용이 번들에 있는지 미검증 |

정리하면 이렇다.

1. Adreno Vulkan 에서는 **F16 을 먼저** 쓴다. Q8_0 은 오답 보고가 있어 기본값으로 쓰지 않는다.
2. 번들 ggml 에 위의 세 수정을 넣거나, 2026-12-24 이후 ggml 로 올린다.
3. 드라이버가 죽는 문제는 CPU fallback 으로 잡히지 않는다. 앱에서는 GPU 시험을 별도 프로세스에서 먼저 돌려야 한다.
4. op 별로 CPU 와 결과를 대조하기 전에는 「GPU 가속 검증 완료」로 적지 않는다.
5. 제출 크기는 환경변수 `GGML_VK_MAX_NODES_PER_SUBMIT` 로 줄일 수 있다(`ggml-vulkan.cpp:4870`).

F16 자체도 확인이 필요하다. encoder 45층의 활성값 하나가 약 29,000 이고 [주장, transcribe.cpp], CrispASR 문서는 2B 의 SwiGLU 곱이 약 44,000 까지 간다고 적는다(`docs/architecture.md:523`). FP16 최댓값 65,504 안이지만 여유가 작다. 타임스탬프 CTC 헤드는 logit 이 약 77,000 이라 FP16 으로 계산하면 넘치며, transcribe.cpp 는 그 헤드를 항상 F32 로 둔다.

OpenCL 은 대안이지만 Adreno 750(Z Fold6)에서 F16 × F32 행렬곱이 가끔 틀린다는 보고가 열려 있다([#35543](https://github.com/ggml-org/llama.cpp/issues/35543)). transcribe.cpp 에는 OpenCL 빌드 옵션이 없다.

## 4. 물음 3: mortenfc NPU 모델은 공식과 같은가

공식 `e7a14c4` 와 `mortenfc/cohere-transcribe-2-nordic` `3e371ed` 의 텐서를 직접 받아 비교했다 [실측].

| 부분 | 결과 |
|---|---|
| 텐서 이름과 shape | 1827개 모두 같음 |
| decoder + bridge | 147 / 147 비트까지 같음 |
| 타임스탬프 헤드 | 33 / 33 비트까지 같음 |
| encoder (0, 8, 24, 47층 등 표본 134개) | **40개 다름.** 표본 층의 FFN 과 attention 선형 가중치 전부이며 상대 차이 0.010~0.651 |
| NPU 저장소의 `decoder/…-q8_0.gguf` | 공식 decoder 를 Q8_0 으로 바꾼 값과 34쌍 중 32쌍 완전 일치, 나머지 차이 1.5e-5 이하 |

- encoder 는 북유럽어 LoRA 를 절반 섞은 것이다(카드에도 적혀 있다). NPU 팩은 그것을 다시 **4비트 가중치 + FP16 연산**으로 바꿨다.
- 저장소에는 한국어와 무관한 Nordic 용 decoder(Qwen3 14층)도 따로 있다.
- 카드의 성능 근거는 영어와 독일어뿐이다. 한국어 결과는 없다.
- 판단: 한국어가 나오기는 할 것으로 보이나 [추론] 동등성이 확인되지 않았고 encoder 가 다르므로, **SPEC 4 에 따라 기본 모델로 쓰지 않는다.**

참고할 가치는 있다. SM8650 용 그래프의 모양이 우리가 만들 것과 거의 같다 [코드].

- 입력 `mel [1,1,3000,128]`(30초 고정), 마스크 두 개. encoder 를 5조각으로 나눴고 합계 약 1.14 GB(4비트).
- 8층과 24층 출력을 밖으로 내보내므로 타임스탬프 헤드를 NPU 밖에서 돌릴 수 있다.
- README 는 QAIRT 2.52 라고 적었지만 파일에 박힌 값은 `v2.50.0.260828221209` 다. 런타임 판을 맞출 때 주의한다.

## 5. 물음 4: Nemotron 3 Diarization 런타임

### 5.1 공식 q8_0 GGUF 는 NeMo-Speech.cpp 용이다

- 헤더가 `general.architecture=sortformer`, `sortformer.version=v3` 이고, `nemo-speech.cpp/src/asr/diar/sortformer_model.cpp:16` 이 이 키들을 읽는다 [코드].
- transcribe.cpp 로 열면 `sortformer: missing KV stt.sortformer.max_speakers` 오류로 실패한다 [실측]. transcribe.cpp 에는 handy-computer GGUF 나 `scripts/convert-nemotron3_diar.py` 로 만든 파일을 쓴다.
- **설정값 함정**: 모델 카드의 30.4초 설정은 speaker cache 264, FIFO 40, chunk 340, right context 40, update 300 이다. 그러나 공식 GGUF 에 박힌 값은 264 / 0 / 264 / 0 / 264 이고, NeMo-Speech.cpp 의 오프라인 프리셋은 `{264, 0, 264, 188, 1, 1}` 이다(`aosc_state.h:41`). 이 런타임을 쓰려면 값을 직접 넣어야 한다.
- transcribe.cpp 의 기본 프리셋은 카드와 같은 `264, 40, 340, 40, 300` 이다(`src/arch/nemotron3_diar/stream.cpp:53`) [코드].

### 5.2 Android 후보

| 순위 | 런타임 | 근거 | 남은 일 |
|---|---|---|---|
| 1 | transcribe.cpp `nemotron3_diar` | 스트리밍 C API(begin, feed, flush)로 상태가 이어진다 [코드]. AMI DER 이 NeMo, BF16, F16 모두 9.21 %, Q8_0 9.22 % [주장]. CPU 메모리 Q8_0 약 216~270 MB, F16 약 730 MB [주장] | S24 Ultra 실행, 한국어 회의 DER |
| 2 | LiteRT (litert-community) | Adreno GPU 전 노드 실행을 Galaxy S26 에서 확인했다고 적음 [주장]. 오프라인 97.6초를 FP32 로 약 1.0초, 구간이 기준과 같음. **FP16 연산은 경계가 움직이므로 FP32 를 권함** | Adreno 750 실행. 예제 앱의 Kotlin 상태 코드 검토 |
| 3 | multimodal.cpp `nemotron_diar` | Galaxy S25 CPU 100초 음성: f32 3.36초, f16 2.94초, q8_0 2.99초 [이슈 #539] | 전사와 런타임을 맞출 때만 의미 있음 |
| 4 | CrispASR `nemotron3_diar` | 코드 있음 | Android 측정 없음 |
| 5 | ONNX Runtime + [beshkenadze](https://huggingface.co/beshkenadze/nemotron-3-diarization-onnx) 또는 Emerald7664 | 한 스텝만 계산하는 그래프 [코드] | mel 과 speaker cache 갱신을 직접 구현해야 함. INT8 정확도는 스웨덴어 자료뿐 |
| 6 | NeMo-Speech.cpp 이식 | 공식 GGUF 를 그대로 쓴다 | Android 지원이 없어 직접 이식 |

어느 런타임이든 mel 앞에서 파형을 최댓값으로 정규화하지 않아야 카드의 스트리밍 결과와 맞는다. NeMo-Speech.cpp 의 `diarize_offline` 은 정규화를 하고 약 6.6분까지만 받으므로 긴 녹음에는 맞지 않는다 [코드].

## 6. 물음 2: SM8650 Hexagon 에서 FP16 encoder

### 6.1 조건

| 항목 | 확인한 것 |
|---|---|
| HTP 버전 | SM8650 은 SoC ID 57, **v75** (`onnxruntime-qnn` 의 `soc_table.h:29`, LiteRT `supported_soc.csv:17`) [코드] |
| FP16 | HTP 가 float 그래프를 FP16 으로 계산한다 [주장]. FP32 연산은 없다. **BF16 은 SM8750 이상**이라 쓸 수 없다. 공식 BF16 가중치는 FP16 으로 바꿔야 한다 |
| 고정 shape | 필요하다. ORT QNN EP 는 동적 shape 에 `Dynamic shape is not supported yet` 오류를 낸다 (`qnn_model.cc:164`) [코드] |
| 메모리 | cDSP 는 32비트라 세션당 4 GB, 실제로 3.75 GB 까지 쓴다 [주장, Qualcomm 문서]. encoder 는 약 19.7억 파라미터로 FP16 이면 약 3.9 GB 이므로 **나눠야 한다**. 여러 세션을 동시에 올릴 때 S24 Ultra 의 실제 한도는 미검증 |
| 문맥 바이너리 | SoC 와 SDK 판에 묶인다. 만든 QAIRT 와 앱에 넣는 런타임의 판을 맞춘다 |
| 일반 앱 권한 | 기본이 unsigned PD 라 루팅이나 서명이 필요 없다 [주장]. `<uses-native-library android:name="libcdsprpc.so" android:required="false"/>`, `ADSP_LIBRARY_PATH` 를 앱의 네이티브 폴더로 지정, `useLegacyPackaging=true` 가 필요하다 (ORT QNN 시험 앱) [코드]. **S24 Ultra 앱에서의 실행은 미검증** |
| 재배포 | QNN 라이브러리는 앱에 넣어서만 배포한다 (6.4, 7절) |

### 6.2 길 비교

| 길 | 장점 | 걸리는 점 | 순위 |
|---|---|---|---|
| ONNX Runtime QNN EP 2.9.0 | Maven 으로 받는다. EPContext 로 미리 만든 바이너리를 싣는다. CPU fallback 을 금지해 증명할 수 있다 | encoder 의 고정 shape ONNX 를 직접 만들어야 한다 | 1 |
| LiteRT 2.5.0 Qualcomm | SM8650 을 AOT 와 기기 내 컴파일 대상으로 적는다 [주장]. Play AI Pack 과 이어진다 | tflite 로 다시 변환해야 한다. AOT 는 x86-64 Linux 전용 | 2 |
| QNN/QAIRT 직접 | 가장 세밀하게 다룬다 | 코드가 많고, SDK 를 받을 때 약관 동의가 필요하다 | ORT 로 안 될 때 |
| ggml-hexagon | GGUF 를 그대로 쓸 수 있다. v75 커널이 있다 | S24 Ultra(SM-S928B)에서 `HOSTBUF=1` 이면 쓰레기 출력(llama.cpp #32994, 열림), v75 attention 오답(#26759, 고치지 않고 닫힘). 앱에 넣는 방법도 아직 논의 중(#35801) | 실험 |

참고 사례: [diarizeapp/cohere-transcribe-2.0-onnx-qnn](https://huggingface.co/diarizeapp/cohere-transcribe-2.0-onnx-qnn)(`ad960a1`, CC-BY-4.0 표기)은 같은 2B encoder 를 12층씩 4조각(각 약 1.02~1.04 GB), 500 / 1000 / 2000 프레임 고정 shape 으로 만들었고 QAIRT 2.53 을 쓴다. 다만 `htp_arch` 가 **73**(Snapdragon X Elite)이라 SM8650 에 그대로 쓸 수 없고, 정확도와 타임스탬프 자료가 없다. 나눠 싣는 방식이 가능하다는 참고로만 쓴다.

Mac 에서는 QNN 문맥 바이너리를 만들 수 없다. 호스트 도구가 Linux 와 Windows 용뿐이다 [주장]. x86-64 Linux 장비나 컨테이너(Mac 의 에뮬레이션에서 되는지는 미검증), 또는 계정이 필요한 AI Hub 가 있어야 한다.

### 6.3 실기기 없이 되는 것과 기기가 있어야 하는 것

| 실기기 없이 | 기기가 있어야 |
|---|---|
| encoder 를 고정 shape FP16 ONNX 로 내보내고 PC 에서 공식 출력과 비교 | 앱에서 unsigned PD 로 HTP 세션 열기 |
| 45층 등에서 FP16 넘침 여부 측정 | SM8650 HTP 의 실제 FP16 출력과 공식 출력 비교 |
| 연산 지원표 대조, 그래프 분할 | 여러 조각을 함께 올릴 때의 메모리 한도 |
| x86-64 Linux 에서 SM8650 용 문맥 바이너리 생성 | HTP 프로파일, CPU fallback 비율 |
| APK 빌드, 매니페스트, 16KB 정렬 검사 | 속도, 발열, 배터리, 장시간 안정성 |
| Vulkan 셰이더 빌드 | Adreno 드라이버 충돌과 op 별 정확도 |

### 6.4 쓰게 될 Maven 묶음

| 묶음 | 크기 | 라이선스 |
|---|---|---|
| `com.qualcomm.qti:qnn-runtime:2.53.0` | 84,395,958 B | Qualcomm AI Stack License |
| `com.qualcomm.qti:onnxruntime-android-qnn:2.9.0` | 약 1.86 MB | MIT |
| `com.microsoft.onnxruntime:onnxruntime-android:1.30.0` | 재지 않음 | MIT |

문맥 바이너리를 미리 만들면 91.6 MB 짜리 `libQnnHtpPrepare.so` 는 빼도 된다. 이 파일은 기기에서 컴파일할 때만 필요하다 [주장]. v75 에 필요한 것은 `libQnnHtp.so`, `libQnnSystem.so`, `libQnnHtpV75Stub.so`, `libQnnHtpV75Skel.so` 이며 합쳐 약 31 MB 다 [실측: 파일 크기].

## 7. 물음 5, 6: 라이선스와 16KB page

### 7.1 라이선스

법률 검토가 아니라 원문을 읽고 정리한 것이다.

| 대상 | 라이선스 | 앱 배포 | 재배포 | 지킬 것 |
|---|---|---|---|---|
| Cohere Transcribe 2.0 | Apache-2.0 | 가능 | 가능 | 라이선스 사본, 고친 점 표시, NOTICE 유지 |
| Nemotron 3 Diarization | OpenMDW-1.1 | 가능 | 가능 | 라이선스 사본과 저작권 · 출처 고지 유지. 이 모델이 특허나 저작권을 침해한다고 먼저 소송을 걸면 권리가 끝난다. 출력물에는 제한이 없다 |
| transcribe.cpp, CrispASR, ggml, ORT, ORT QNN EP | MIT | 가능 | 가능 | 저작권 고지 |
| multimodal.cpp, NeMo-Speech.cpp, LiteRT | Apache-2.0 | 가능 | 가능 | 고지와 NOTICE |
| QNN 런타임 `libQnn*.so` | Qualcomm AI Stack License | **앱에 넣은 목적 코드로만 가능** | **단독 재배포 불가** | 역설계 금지, 고지 유지. Qualcomm 이 통지로 해지할 수 있고, 금지 용도(직장 · 교육에서의 감정 인식 등) 목록이 있다 |

- OpenMDW-1.1 은 SPDX 목록 3.29.0 에 아직 없다(1.0 만 있음). 라이선스 화면에는 식별자만 쓰지 말고 전문을 넣는다.
- `qnn-runtime` 의 POM 은 라이선스 이름을 「Qualcomm AI Hub Model License」로 적지만, AAR 안의 `LICENSE.pdf` 는 AI Stack License 다. 이 표는 PDF 를 따랐다.
- QNN 라이브러리는 git 저장소나 모델 묶음에 넣지 않고 Gradle 이 Maven 에서 받게 한다.
- SPEC 13 의 모델 내려받기는 Hugging Face 에서 revision 을 고정한 주소로 받고 SHA-256 을 확인하면 된다. 두 모델 모두 로그인이나 약관 동의가 필요 없다.

### 7.2 16KB page

ELF LOAD 구간의 `p_align` 최솟값을 쟀다 [실측].

| 대상 | 정렬 |
|---|---|
| 직접 빌드한 transcribe.cpp (`libtranscribe`, `libggml`, `libggml-base`, `libggml-cpu`, `libggml-vulkan`) | 16384 |
| QNN 2.53.0 의 arm64 `.so` (Htp, Prepare, System, Gpu, V75Stub 등) | 16384 |
| `libonnxruntime.so`, `libonnxruntime4j_jni.so` 1.30.0, QNN EP 2.9.0 | 16384 |
| `libLiteRt.so`, Qualcomm dispatch 와 compiler plugin 2.5.0 | 16384 |
| `libQnnHtpV*Skel.so` | **4096** |

- Skel 은 32비트 Hexagon 파일이고 Android 링커가 아니라 DSP 가 싣는다. 16KB 기기에서 문제가 되지 않을 것으로 보이나 [추론], Play 검사기가 어떻게 다루는지는 미검증이다.
- 빌드 조건: NDK r28 이상은 기본, r27 은 `ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON` 이 필요하다.
- Google 문서(2026-12-09 갱신)에 따르면 targetSdk 35 이상은 16KB 지원이 필수이고, 2027-02-01 부터는 지원하지 않는 업데이트를 낼 수 없다.
- RELRO 정렬과 16KB 기기에서의 실제 실행은 확인하지 않았다.

직접 빌드한 조건: transcribe.cpp `fcdf11c`, NDK 27.1.12297006, android-34, arm64-v8a, `-march=armv8.6-a+dotprod+i8mm+fp16+bf16`, `TRANSCRIBE_VULKAN=ON`, `TRANSCRIBE_BUILD_SHARED=ON`, `ANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON`. 상태는 「빌드 검증 완료」이고 실기기 실행은 미검증이다.

## 8. 추천 구성

### 8.1 전사

| 순위 | 구성 | 까닭 |
|---|---|---|
| **1순위** | transcribe.cpp `cohere_v2`, **F16 GGUF, Vulkan** | SPEC 5.2 의 우선 후보와 같다. F16 은 Adreno 750 에서 정확하다고 보고된 형식이고, 단어 타임스탬프 헤드를 F32 로 지킨다. 화자 분리도 같은 런타임으로 된다 |
| **대안 (fallback)** | 같은 런타임의 **Q8_0, CPU** | 드라이버 문제를 피한다. 메모리 약 2.4~2.65 GB [주장]. SPEC 14.6 기준을 통과해야 쓸 수 있다 |
| 비교용 | multimodal.cpp CPU | S24 에서 돌아간 보고가 있어 속도와 결과를 견주기 좋다 |

- 1순위의 전제: 번들 ggml 에 #30821, #35596, #34727 을 넣고, 실기기에서 op 별 대조를 통과한다.
- 쓰지 않는 것: Q8_0 Vulkan(오답 보고), gn64 INT8(한국어 실패), litert-community 전사 모델(영어 고정, 단어 타임스탬프 없음), mortenfc NPU(encoder 가 다름).

### 8.2 화자 분리

| 순위 | 구성 | 까닭 |
|---|---|---|
| **1순위** | transcribe.cpp `nemotron3_diar`, **F16 GGUF, CPU**, 30.4초 프리셋 | CPU 에서는 F32 로 올려 계산하므로 SPEC 의 FP32 기준에 가깝다. 카드와 같은 cache / FIFO 값이 기본이다. 모델이 작아 GPU 를 전사에 남겨 둘 수 있다 |
| **대안** | LiteRT 고정 shape 그래프, Adreno GPU, **FP32 연산** | CPU 가 느리거나 발열이 클 때. 상태 갱신 코드가 앱 쪽에 있어 따로 검증해야 한다 |
| 그다음 | 1순위의 Q8_0 | 메모리가 급할 때. 우리 자료로 DER 을 잰 뒤 |

### 8.3 NPU 시도 순서

전사의 encoder 만 대상으로 한다. decoder 와 타임스탬프 헤드는 GPU 나 CPU 에 둔다.

1. **접근 시험**: 작은 FP16 그래프로 앱 권한, unsigned PD, v75 라이브러리 적재를 확인한다. mortenfc 의 SM8650 팩도 적재 시험에는 쓸 수 있지만 정확도 판단에는 쓰지 않는다.
2. **ORT QNN EP**: 공식 encoder 를 30초 또는 35초 고정 shape FP16 ONNX 로 내보내고(8층과 24층 출력을 함께 꺼냄) 4~5조각으로 나눈다. x86-64 Linux 에서 QAIRT 2.53 으로 SM8650 문맥 바이너리를 만든다. `session.disable_cpu_ep_fallback=1` 과 프로파일로 NPU 실행을 증명한다.
3. **LiteRT AOT**: 2번이 연산 지원이나 메모리에서 막힐 때.
4. **ggml-hexagon**: 위가 모두 막힐 때의 실험. `HOSTBUF=0` 으로 시작한다.

멈추는 기준: FP16 출력이 넘치거나, 양자화 없이는 올라가지 않는데 양자화한 결과가 SPEC 14.6 을 넘지 못하면 GPU FP16 으로 돌아간다. 공식 전처리는 최대 35초 단위로 자르므로, 30초 고정 입력을 쓰면 자르는 위치가 달라진다. 그 차이도 정확도 시험에 넣는다.

## 9. 미검증 목록

| 항목 | 확인할 방법 |
|---|---|
| S24 Ultra 의 Adreno 드라이버에서 F16 Vulkan 이 죽지 않고 맞는 값을 내는가 | 별도 프로세스에서 op 별 대조, 그다음 encoder 전체 대조 |
| 4.34 GB 모델을 Vulkan 버퍼로 올릴 수 있는가 | 기기의 버퍼 · 할당 한도 조회, 실제 적재 |
| 한국어 단어 시각 정확도, 한국어 회의 DER | SPEC 14 평가 자료 |
| 긴 디지털 무음과 정밀도별 환각 | 무음 길이와 F16 / Q8_0 을 바꿔 시험 |
| 앱 권한에서 HTP 실행, 조각별 메모리 한도 | 8.3의 1번 |
| Mac 의 Linux 컨테이너에서 QNN 문맥 바이너리 생성 | x86-64 에뮬레이션 시험. 안 되면 Linux 장비 |
| LiteRT 화자 분리의 Adreno 750 결과 | 예제 앱을 실기기에서 실행 |
| Skel 파일에 대한 Play 의 16KB 검사 | 내부 시험 트랙에 올려 확인 |
