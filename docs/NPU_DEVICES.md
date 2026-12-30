# NPU 로 전사하는 휴대폰

어느 갤럭시의 NPU 에서 「빠른 전사」를 쓸 수 있는지, 칩마다의 모델을 어떻게 만들고 어디까지 확인했는지 적는다. 기준일은 2026-12-30 이다. S24 Ultra 에서 잰
속도와 정확도, 앱에 이은 방식은 [HARDWARE_ACCELERATION.md](HARDWARE_ACCELERATION.md) 에 있다. 상태 말은 SPEC 20 을 따른다.

## 「지원」은 두 가지다

| | 칩 | 무엇을 확인했나 | 상태 |
|---|---|---|---|
| **실측한 칩** | Snapdragon 8 Gen 3 (SM8650) | S24 Ultra 에서 속도, 열, 메모리, FLEURS 382발화의 글 | NPU 가속 검증 완료 |
| **자기 확인만 하는 칩** | Snapdragon 8 Elite (SM8750), 8 Elite Gen 5 (SM8850) | 이 맥에서 문맥 바이너리를 만들고 x86 시뮬레이터로 돌려 보았다. 휴대폰에서 돌린 적이 없다 | 빌드 검증 완료. 휴대폰에서의 동작, 속도, 정확도, 열, 메모리는 **미검증** |

자기 확인만 하는 칩에서는 앱이 「얼마나 빠르고 정확한지는 재 보지 못했다」고 말하고, 처음 쓸 때 아래의 「자기 확인」을 통과해야 NPU 를 쓴다. 통과하지 못하면 CPU 로 한다.

## 국내판 갤럭시의 칩 (2024~2026년)

메모리와 모델 번호는 삼성닷컴 국내 고객지원의 모델 페이지(`www.samsung.com/sec/support/model/<모델>…`)에서 읽었다. 색과 판매처마다의 SKU 를 다 보지는 않았다.

### Snapdragon

| 제품 | 모델 | 출시 | 칩 | 메모리 GB | 칩의 출처 |
|---|---|---|---|---|---|
| S24 Ultra | SM-S928N | 2024-01 | 8 Gen 3 for Galaxy | 12 | [뉴스룸](https://news.samsung.com/kr/세상과-소통하는-방식을-혁신하는-새로운-ai폰의-시) |
| Z Fold6 | SM-F956N | 2024-07 | 8 Gen 3 for Galaxy | 12 | [제품](https://www.samsung.com/sec/smartphones/galaxy-z-fold6-f956/SM-F956NZSAKOO/) |
| Z Flip6 | SM-F741N | 2024-07 | 8 Gen 3 for Galaxy | 12 | [제품](https://www.samsung.com/sec/smartphones/galaxy-z-flip6-f741/SM-F741NZYEKOO/) |
| Z Fold Special Edition | SM-F958N | 2024-10 | 8 Gen 3 for Galaxy | 16 | [뉴스룸](https://news.samsung.com/kr/삼성전자-갤럭시-z-폴드-스페셜-에디션-국내-출시-2) |
| S25, S25+ | SM-S931N, SM-S936N | 2025-02 | 8 Elite for Galaxy | 12 | [제품](https://www.samsung.com/sec/smartphones/galaxy-s25/) |
| S25 Ultra | SM-S938N | 2025-02 | 8 Elite for Galaxy | 12. 1TB 는 16 인 SKU 와 12 인 SKU 가 함께 있다 | [제품](https://www.samsung.com/sec/smartphones/galaxy-s25-ultra/) |
| S25 Edge | SM-S937N | 2025-05 | 8 Elite for Galaxy | 12 | [뉴스룸](https://news.samsung.com/kr/삼성전자-갤럭시-s25-엣지-국내-출시) |
| Z Fold7 | SM-F966N | 2025-07 | 8 Elite for Galaxy | 12, 16(1TB) | [뉴스룸](https://news.samsung.com/kr/삼성전자-갤럭시-z-폴드7·z-플립7-갤럭시-워치8·워치8) |
| Z TriFold | SM-F968N | 2025-12 | 8 Elite for Galaxy | 16 | [뉴스룸](https://news.samsung.com/kr/삼성전자-갤럭시-z-트라이폴드-공개) |
| S26 Ultra | SM-S948N | 2026-03 | 8 Elite Gen 5 for Galaxy | 12, 16(1TB) | [뉴스룸](https://news.samsung.com/kr/삼성전자-3세대-ai폰-갤럭시-s26-시리즈-공개) |
| Z Fold8, Z Fold8 Ultra | SM-F971N, SM-F976N | 2026-08 | 8 Elite Gen 5 for Galaxy | 12, 16(1TB) | [뉴스룸](https://news.samsung.com/kr/삼성전자-갤럭시-z-폴드8-울트라·폴드8·플립8-등-폴더) |

아래 표의 태블릿 가운데 Snapdragon 을 쓴 것은 없다. 업무용(Tab Active, XCover)은 조사하지 않았다.

### Exynos 와 Dimensity

| 제품 | 모델 | 출시 | 칩 | 메모리 GB | 칩의 출처 |
|---|---|---|---|---|---|
| S24, S24+ | SM-S921N, SM-S926N | 2024-01 | Exynos 2400 | 8, 12 | 삼성의 국내 자료에서 칩 이름을 찾지 못했다. [언론](https://www.ilovepc.co.kr/news/articleView.html?idxno=48832) |
| S24 FE | SM-S721N | 2024-11 | Exynos 2400e | 8 | [뉴스룸](https://news.samsung.com/kr/삼성전자-갤럭시-s24-fe-국내-출시) |
| Z Flip7 | SM-F766N | 2025-07 | Exynos 2500 | 12 | [뉴스룸](https://news.samsung.com/kr/삼성전자-갤럭시-z-플립7-공개) |
| Z Flip7 FE | SM-F761N | 2025-07 | Exynos 2400 | 8 | 위와 같다 |
| S25 FE | SM-S731N | 2025-09 | Exynos 2400 | 8 | [해외 뉴스룸](https://news.samsung.com/global/meet-samsung-galaxy-s25-fe-the-gateway-to-the-galaxy-ai-and-flagship-essentials) |
| S26, S26+ | SM-S942N, SM-S947N | 2026-03 | Exynos 2600 | 12 | [뉴스룸](https://news.samsung.com/kr/삼성전자-3세대-ai폰-갤럭시-s26-시리즈-공개) |
| Z Flip8 | SM-F776N | 2026-08 | Exynos 2600 | 12 | [뉴스룸](https://news.samsung.com/kr/삼성전자-갤럭시-z-폴드8-울트라·폴드8·플립8-등-폴더) |
| S26 FE | SM-S741N | 2026-09 | Exynos 2500 | 8 | [제품](https://www.samsung.com/sec/smartphones/galaxy-s26-fe/) |
| Tab S10 FE, FE+ | SM-X520N, SM-X620N | 2025-04 | Exynos 1580 | 8, 12 | [해외 뉴스룸](https://news.samsung.com/global/galaxy-tab-s10-fe-series-brings-intelligent-experiences-to-the-forefront-with-premium-versatile-design) |
| Tab S10 Lite | SM-X400N | 2025-09 (제3자) | Exynos 1380 | 8 | [해외 뉴스룸](https://news.samsung.com/global/galaxy-tab-s10-lite-a-value-packed-tablet-for-everyday-needs) |
| Tab S10+, S10 Ultra | SM-X820N, SM-X920N | 2024-10 | Dimensity 9300+ | 12, 16(Ultra 1TB) | [뉴스룸](https://news.samsung.com/kr/삼성전자-갤럭시-탭-s10-시리즈-국내-출시) |
| Tab S11, S11 Ultra | SM-X730N, SM-X930N | 2025-09 | Dimensity 9400+ | 12, 16(Ultra 1TB) | [해외 뉴스룸](https://news.samsung.com/global/meet-samsung-galaxy-tab-s11-series-packing-everything-you-expect-from-a-premium-tablet) |
| Tab S12+, S12 Ultra | SM-X840N, SM-X940N | 2026-10 | Dimensity 9500 | 12, 16(Ultra 1TB) | [해외 뉴스룸](https://news.samsung.com/global/samsung-introduces-galaxy-tab-s12-series-the-ultimate-productivity-powerhouse-built-for-growth) |

해외 뉴스룸만 있는 것은 국내판도 같은 칩인지 삼성의 국내 자료로 확인하지 못했다. Galaxy A, M, 퀀텀은 다 보지 않았다. Dimensity 의 NPU 는 다루지 않는다.

### 「for Galaxy」는 다른 칩인가

QNN 이 보는 것은 SoC 번호와 HTP 판이고, 「for Galaxy」 용 번호는 따로 없다(SM8650 은 57/v75, SM8750 은 69/v79, SM8850 은 87/v81). S24 Ultra 가 바로 「for Galaxy」이고,
57 번으로 만든 모델이 거기서 돌았다. Z Fold6, Z Flip6, Z Fold Special Edition 도 같은 이름의 칩이라 같은 모델을 쓰지만 그 기기들에서 재지는 않았다.

앱은 `Build.SOC_MODEL` 로 칩을 알아본다. S24 Ultra 국내판에서 `SM8650` 을 읽었고, 나머지는 공개된 사용자 보고에서 `SM8750`(S25, S25+, S25 Ultra, Z Fold7), `SM8850`(S26 Ultra, Z Fold8)으로
나왔다. `-AC` 같은 꼬리가 붙은 예는 없었다. S25 Edge, Z TriFold, Z Fold8 Ultra 국내판의 값은 찾지 못했다. 값이 다르면 그 휴대폰에서는 「빠른 전사」가 보이지 않고 CPU 로 전사한다.

## 칩마다 파일을 따로 두는 까닭

세 칩의 모델은 가중치와 양자화(w8), 조각을 나눈 자리(6블록씩 여덟)가 모두 같고, 컴파일할 때 정하는 칩만 다르다. 그래도 파일을 셋으로 나눈다.

- **v75 용을 새 칩에서 돌리지 않는다.** Qualcomm 은 다른 HTP 판의 문맥 바이너리를 올리면 결과가 정해져 있지 않다고 적는다("Loading a context binary generated for a different HTP arch may give
  indeterminate result", [HTP 문서](https://docs.qualcomm.com/bundle/publicresource/80-63442-10/topics/htp_backend.md)). 이 맥의 시뮬레이터에서는 v75 용이 v79 로 지정해도 돌았지만 휴대폰의 증거가 아니다.
- **여러 칩을 한 파일에 담을 수 있고, 그때 가중치는 한 벌만 들어간다.** 우리 도구(ONNX Runtime QNN EP 2.9.0)에 `soc_model=57,69,87` 처럼 주면 된다([문서](https://github.com/onnxruntime/onnxruntime-qnn/blob/main/docs/execution_providers/QNN-ExecutionProvider.md)). 작은 시험 그래프는 칩 하나일 때 577,536 바이트, 셋일 때 690,143 바이트였다.
  실제 조각 하나(여덟 가운데 둘째, 가중치 261.9 MB)를 세 칩으로 묶으면 320,138,855 바이트로, SM8650 하나짜리 290,586,624 바이트보다 10% 크다. 여덟 조각이 모두 이만큼 늘면 약 2.57 GB 다(어림).
  그래도 고르지 않았다. 휴대폰은 나누어 받지 못하고 파일을 통째로 받으므로, 다른 칩의 그래프까지 받아 **휴대폰 하나가 받는 양은 오히려 는다**. 줄어드는 것은 올려 두는 쪽의 합계(셋을 더해 7.00 GB)뿐이다.
  칩을 하나 더할 때마다 이미 설치한 모든 휴대폰의 모델도 바뀐 것이 된다. 그리고 이 꼴은 S24 Ultra 에서 재 본 적이 없고, x86 시뮬레이터는 여는 순간 죽어(종료 코드 139) 이 맥에서 확인할 길도 없다.
  우리가 쓰는 2.9.0 은 이 기능의 시험 일곱을 QAIRT 2.53 에서 실패한다며 꺼 두었다([PR 1153](https://github.com/onnxruntime/onnxruntime-qnn/pull/1153). Windows arm64 의 이야기이고 Android 는 적혀 있지 않다).

그래서 휴대폰은 제 칩의 것 하나(약 2.3 GB)만 받는다. 앱에 싣는 것은 칩마다 Stub 과 Skel 두 파일이다.

| 칩 | soc_model / htp_arch | 파일 | 크기(바이트) | SHA-256 | 올린 곳 |
|---|---|---|---|---|---|
| SM8650 | 57 / 75 | `cohere-transcribe-2.0-encoder-w8-sm8650.bin` | 2,332,126,281 | `fbe20877d30fe2a9d9a4fadca45ffdbf5cc84ea0e7cfd81dfa9f2f9d708d9b78` | `kweiza/cohere-transcribe-2.0-encoder-w8-sm8650` |
| SM8750 | 69 / 79 | `cohere-transcribe-2.0-encoder-w8-sm8750.bin` | 2,319,948,873 | `f2a936f422fa52eb6016b40fa213ebec4b792e391d489657ffbf64f21a507662` | `kweiza/cohere-transcribe-2.0-encoder-w8-sm8750` `737b6b016c895b330eb0a062f1fe8b0fd115e66b` |
| SM8850 | 87 / 81 | `cohere-transcribe-2.0-encoder-w8-sm8850.bin` | 2,347,277,385 | `cf2cb73fb527b0ebd922870715be6201e87c344f75b4e3e92f31c965b5020572` | `kweiza/cohere-transcribe-2.0-encoder-w8-sm8850` `1e3b0b76afb03f7c1c2e069b07505f0bf07d48c5` |

칩의 번호는 QNN 의 것이고 VTCM 은 셋 다 8 MB 로 두었다. 컴파일은 조각마다 SM8750 이 149~237초, SM8850 이 276~405초 걸렸다(최고 RSS 2.2~2.5 GB, CPU 2개. 맥이 바쁜 때라 두 칩의 차이는 칩 탓이 아닐 수 있다).

## 자기 확인

앱은 「빠른 전사」를 처음 쓸 때 전사에 앞서 짧은 시험 입력을 NPU 에서 한 번 돌리고, 공식 encoder(FP32)가 같은 입력에 낸 답과 견준다. S24 Ultra 를 비롯해 모든 칩이 한다.

- **입력**: 식으로 만든 3초짜리 소리(모음과 마찰음)다. 사람의 녹음이 아니다. NPU 의 FP16 이 넘치는지도 드러나게 음성만큼 큰 값이 나오는 것으로 골랐다(블록 8 의 최댓값 3,932. 음성 30발화는 4,116~4,422).
  입력, 답, 한도가 모두 `core/engine/src/main/resources/npu/check.bin`(369 KB)에 있고 `reference/npu/make_check.py` 가 만든다.
- **견주는 법**: 출력 셋(마지막 출력, 블록 8, 블록 24)마다 걸음 하나의 상대 오차를 구해 중앙값과 90% 자리를 본다. 출력 전체를 한 번에 견주면 값이 유난히 큰 걸음 몇 개가 좌우해, 글이 모두 같은 발화도 34% 까지 벌어져 쓸 수 없다.
  수가 아닌 값(NaN, Inf)이 하나라도 있으면 오차와 상관없이 틀린 것이다.
- **한도**: S24 Ultra 에서 글이 공식과 모두 같았던 w8 의 출력 30발화로 정했다.

| | 마지막 출력 | 블록 8 | 블록 24 |
|---|---|---|---|
| S24 Ultra 의 앱이 시험 입력에 낸 답, 중앙값 | 0.0107 | 0.0022 | 0.0024 |
| S24 Ultra, 30발화의 중앙값 가운데 가장 큰 것 | 0.0228 | 0.0025 | 0.0044 |
| **한도(중앙값)** | **0.1** | **0.02** | **0.03** |
| 다른 발화의 답과 견준 것 가운데 가장 작은 것 | 1.218 | 0.347 | 0.372 |
| S24 Ultra 의 앱이 시험 입력에 낸 답, 90% 자리 | 0.0170 | 0.0026 | 0.0033 |
| S24 Ultra, 30발화의 90% 자리 가운데 가장 큰 것 | 0.33 | 0.084 | 0.20 |
| **한도(90% 자리)** | **0.5** | **0.2** | **0.3** |

- **결과**: 맞으면 그대로 NPU 로 전사하고 다시 확인하지 않는다. 틀리면 그 자리에서 CPU 로 바꾸고 다시는 그 모델을 쓰지 않는다. 답을 보지 못한 것(열지 못함, 엔진이 죽음)은 메모리가 모자라서일 수도 있어 한 번 더 해 보고, 두 번이면 하루 동안 CPU 로 하다가 다시 해 본다. 사람이 멈춘 것은 세지 않는다.
  까닭, 견준 값, 걸린 시간은 고급 설정과 진단의 「NPU 확인」에 나온다. 벤치마크와 진단의 「모델을 연 시간」에는 넣지 않는다. 모델 파일, 앱, 시스템이 바뀌면 다시 확인한다.
- **드는 시간**: 조각 여덟을 한 번 갈아 끼우는 만큼이다. S24 Ultra 의 앱에서 한 번 재어 9.3초였다(2026-12-30, 배터리 80%, 배터리 온도 31.6도, Thermal Status 0). 진단 화면에 ms 로 남는다.
- **S24 Ultra 의 앱에서 본 것**(`scripts/android/measure_app.py run`, 약 24초의 시험 음성 하나): 확인은 맞는 답으로 끝났고, 세 칩의 시뮬레이터가 낸 값과 거의 같다. 이어질 전사는 하지 못했다. 전사를 시작한 지 8초 만에 측정 도구의 안전선이
  처리를 멈췄다. 뒤의 앱이 31개 끝났는데(한도 25개), 시작하기 앞의 준비에서 9개, 시작한 뒤 3초 안에 22개다. 여유 메모리의 최저는 2,818 MB, 끝난 것의 가장 낮은 adj 는 905, 커널 OOM 은 0건이다.
  새 판을 깔기 앞 10분에는 5개만 끝났고, 깐 뒤에는 우리가 아무것도 돌리지 않은 4초 동안에도 32개가 끝난 적이 있다. 그래서 22개가 모두 전사 때문인지는 모른다.
  그때의 측정 도구는 준비하는 동안 끝난 9개까지 한도에 넣었다. 지금은 앱에 시킨 때부터 센다.
- **거르는지 본 것**(`native/npu/tests/test_check.cpp`, PC): 0, 부호 뒤집힘, 1.2배, 한 걸음 밀림, 한 칸 밀림, 15% 의 잡음, 끝의 5분의 1이 빔, 두 출력이 바뀜, 채우지 않음, NaN 이나 Inf 하나를 모두 틀렸다고 한다. S24 Ultra 만큼의 오차는 통과한다.
- **거르지 못하는 것**: 이 입력에서 드러나지 않는 잘못(35초를 다 채운 소리에서만 틀리는 것 따위), 한도 안의 작은 정확도 차이, 걸음 몇 개만 틀린 것, 느림과 열. 통과했다고 정확도를 잰 것은 아니다.

## 이 맥에서 확인한 것: x86 시뮬레이터

새 칩의 휴대폰이 없어, 문맥 바이너리를 만드는 컨테이너(x86-64)의 `libQnnHtp.so` 로 돌려 보았다. Qualcomm 은 이것을 가속기의 기능 시뮬레이터라고 적는다("x86 Linux host backend serves as an functional
simulator for the hardware accelerator"). 시간과 전력은 흉내 내지 않으므로 속도에 대해서는 아무것도 말해 주지 않는다. 조각 하나에 5분쯤 걸려 위의 시험 입력 하나와 발화 하나만 돌렸다.

- **시뮬레이터를 얼마나 믿을 수 있나**: SM8650 용을 FLEURS 발화 하나로 앞의 두 조각까지 돌려 S24 Ultra 가 낸 블록 8 과 견주었다. 바이트까지 같지는 않지만 걸음마다 상대 오차의 중앙값이 0.0005 로, 8비트로 줄인 데서 온 오차(폰과 공식 0.0017, 시뮬레이터와 공식 0.0017)보다 작다.
- **세 칩의 출력**: 자기 확인의 시험 입력(3초, 38걸음)을 칩마다 여덟 조각 끝까지 돌렸다. 세 칩의 조각이 넘기는 중간 값과 마지막 출력이 모두 바이트까지 같고, 공식 encoder(FP32)와 견준 오차는 자기 확인의 한도 안이다.

  | 세 칩 모두 | 중앙값 | 90% 자리 | 가장 큰 것 | 한도(중앙값 / 90%) |
  |---|---|---|---|---|
  | 마지막 출력 | 0.0106 | 0.0159 | 0.0545 | 0.1 / 0.5 |
  | 블록 8 | 0.0022 | 0.0027 | 0.0034 | 0.02 / 0.2 |
  | 블록 24 | 0.0024 | 0.0034 | 0.0045 | 0.03 / 0.3 |

- **이것이 말해 주는 것**: 칩마다의 파일에 같은 가중치와 같은 계산이 온전히 들어 있고, 파일이 상하거나 조각이 뒤바뀌지 않았다. 바이트까지 같다는 것은 시뮬레이터가 칩의 판마다 다른 반올림까지 흉내 내지는 않는다는 뜻이기도 하다.
  실제 칩의 정확도는 여전히 미검증이고, 그래서 자기 확인을 둔다.

## 앱에 실리는 라이브러리와 APK

칩마다 Stub 과 Skel 이 하나씩 더 들어간다. 나머지 QNN 과 ONNX Runtime 라이브러리는 칩이 달라도 같은 것을 쓴다. 같은 main(`4276296`) 위에서 견준 크기(바이트)는 이렇다.

| | 전 | 뒤 | 차이 |
|---|---|---|---|
| online 릴리스 APK | 40,165,589 | 51,377,508 | +11.2 MB |
| offline 릴리스 APK | 40,161,405 | 51,373,504 | +11.2 MB |
| 깔 때 풀리는 라이브러리(V79, V81 의 Stub 과 Skel) | | 44,210,760 | +44.2 MB |

늘어난 11.2 MB 는 압축된 V79 두 파일 5.2 MB, V81 두 파일 5.6 MB, 시험 입력 0.3 MB 다. 라이브러리의 SHA-256 은 `scripts/npu/libraries.lock.json` 에 있고 `scripts/npu/check_apk.py` 가 다 만든 APK 와 견준다.
다른 칩의 휴대폰에도 셋이 다 깔린다. 휴대폰마다 다른 APK 를 나눠 주지 않기 때문이다.

## 새 칩의 모델을 올리는 차례

1. 위 표의 파일을 저장소(`kweiza/cohere-transcribe-2.0-encoder-w8-<칩>`)에 올린다. SM8650 의 저장소와 같은 꼴로, 모델 카드에 「휴대폰에서 재지 않았다」고 적는다.
2. 올린 commit 을 `scripts/npu/context.lock.json` 의 그 칩 `revision` 에 적는다. 비어 있는 동안은 앱의 목록에 들어가지 않는다.
3. `python3 scripts/npu/pack_context.py <칩> --fetch` 로 받아 해시가 같은지 본다.
4. `~/Developments/malgyeol/third_party/venv-diar/bin/python scripts/models/make_catalog.py` 로 앱의 목록을 다시 만들고 `./gradlew :core:modelmanager:testDebugUnitTest` 를 돌린다.

실기기에서 재고 나면 `measured` 를 `true` 로 바꾸고 목록을 다시 만든다. 그러면 「재 보지 못했다」는 말이 사라진다. 자기 확인은 그대로 한다.

## 미검증

- **폰 미검증**: S24 Ultra 의 앱에서 자기 확인에 이은 전사, 두 번째 전사에서 다시 확인하지 않는 것, 화자 나누기. 확인만 통과했고 전사는 안전선에 멈췄다.
- SM8750, SM8850 휴대폰에서의 모든 것: unsigned PD 로 열리는지, 메모리(12 GB 와 16 GB), 속도, 열, 정확도.
- S24 Ultra 말고 SM8650 을 쓰는 Z Fold6, Z Flip6, Z Fold Special Edition.
- 고급 설정과 진단의 「NPU 확인」 줄과 재지 않은 칩의 안내 문구를 화면에서 보기. 에뮬레이터에는 맞는 칩이 없어 나오지 않는다.
