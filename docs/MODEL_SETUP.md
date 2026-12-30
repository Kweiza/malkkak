# 모델 설치와 관리

앱에는 가중치를 넣지 않는다. 처음 한 번 설치하면 그 뒤로는 인터넷 없이 쓴다.
어느 파일을 쓰는지는 앱에 고정되어 있고, SHA-256 이 다르면 어디서 온 파일이든 설치되지 않는다.

## 파일

| 앱 안의 이름 | 받는 파일 | 저장소와 revision | 크기(바이트) | 라이선스 |
|---|---|---|---|---|
| 전사 F16 | `cohere-transcribe-2.0-F16.gguf` | `handy-computer/cohere-transcribe-2.0-gguf` `c5ee570b152bafdede71a08da15a10526d889209` | 4,343,263,616 | Apache-2.0 |
| 전사 Q8_0 | `cohere-transcribe-2.0-Q8_0.gguf` | 위와 같음 | 2,352,361,856 | Apache-2.0 |
| 화자 분리 BF16 | `Nemotron-3-Diarization.nemo` | `nvidia/Nemotron-3-Diarization` `52a432672732425e4c19765b9fec9b5810e6f4ba` | 198,676,480 | OpenMDW-1.1 |
| 빠른 전사, SM8650 용 (없어도 된다) | `cohere-transcribe-2.0-encoder-w8-sm8650.bin` | `kweiza/cohere-transcribe-2.0-encoder-w8-sm8650` `6995629d2fe087c3ec74d45fe4132e9ce9085965` | 2,332,126,281 | Apache-2.0 |
| 빠른 전사, SM8750 용 | `cohere-transcribe-2.0-encoder-w8-sm8750.bin` | `kweiza/cohere-transcribe-2.0-encoder-w8-sm8750` `737b6b016c895b330eb0a062f1fe8b0fd115e66b` | 2,319,948,873 | Apache-2.0 |
| 빠른 전사, SM8850 용 | `cohere-transcribe-2.0-encoder-w8-sm8850.bin` | `kweiza/cohere-transcribe-2.0-encoder-w8-sm8850` `1e3b0b76afb03f7c1c2e069b07505f0bf07d48c5` | 2,347,277,385 | Apache-2.0 |

저장소는 모두 공개라 로그인도 토큰도 약관 동의 단추도 없다(앞의 셋은 2026-12-29, 「빠른 전사」는 2026-12-30 에 Hugging Face API 의 `gated: false` 로 확인).

설치된 파일의 SHA-256:

| 파일 | SHA-256 |
|---|---|
| `cohere-transcribe-2.0-F16.gguf` | `f5a2c13d6c99ec4f86a9107c997b776bb025c934f4b517985b409b26e8bee3f2` |
| `cohere-transcribe-2.0-Q8_0.gguf` | `5541edf296d1c2eac72aa299d653ad750dc1161c8986e1a3df560c3f1507d9ca` |
| `nemotron3-diar-bf16.gguf` (기기에서 만듦, 198,540,544 바이트) | `724dfd7f502e04a36b1db55bf84c88b2e5f61bf17a035e646e09b131b967e421` |
| `cohere-transcribe-2.0-encoder-w8-sm8650.bin` (기기에서 16개로 나눔. 이어 붙인 것의 값) | `fbe20877d30fe2a9d9a4fadca45ffdbf5cc84ea0e7cfd81dfa9f2f9d708d9b78` |
| `cohere-transcribe-2.0-encoder-w8-sm8750.bin` (위와 같다) | `f2a936f422fa52eb6016b40fa213ebec4b792e391d489657ffbf64f21a507662` |
| `cohere-transcribe-2.0-encoder-w8-sm8850.bin` (위와 같다) | `cf2cb73fb527b0ebd922870715be6201e87c344f75b4e3e92f31c965b5020572` |

전사에는 **Q8_0 을 쓴다.** S24 Ultra 에서 잰 결과로 정했다([ACCURACY_REPORT.md](ACCURACY_REPORT.md) 「S24 Ultra 실측」).
F16 은 앱이 설치를 권하지 않고 열지도 않는다. GPU 에서는 메모리를 4.3GB 잡아 다른 앱이 무더기로 끝났고, CPU 에서는 약 13GB 가 든다.
전에 설치한 F16 은 화면에서 지울 수 있다. 이 둘은 `core/modelmanager/.../catalog/ModelCatalog.kt` 의
`DEFAULT_TRANSCRIPTION_MODEL` 과 `ModelId.isUsable` 이 정한다.

### 화자 분리 모델은 왜 기기에서 만드나

우리 엔진이 읽는 GGUF 는 공개된 곳이 없다. NVIDIA 저장소의 `Nemotron-3-Diarization.q8_0.gguf` 는 이름만 비슷할 뿐 구조가 달라 읽지 못한다.
우리가 만든 파일을 따로 올리는 대신, 앱이 공식 `.nemo` 를 받으면서 바로 GGUF 로 옮겨 적는다.

- 공식 가중치는 BF16 이고 `.nemo` 안에 압축 없이 들어 있다. 그래서 계산이 없다. 어느 바이트를 어디로 옮기는지 적은 조립법 359단계가 전부다(텐서 하나만 행과 열을 바꾼다).
- 결과는 `scripts/diar/convert_gguf.py` 가 만든, 정확도를 잰 그 GGUF 와 **바이트까지 같다**. 기기에서도 블록마다 그 해시로 확인한다.
- 중간 파일이 없어 저장공간을 두 배로 쓰지 않는다.
- 파일로 설치할 때는 공식 `.nemo` 와 변환해 둔 `nemotron3-diar-bf16.gguf` 를 모두 받는다.

### 빠른 전사

전사 모델의 encoder 를 휴대폰의 NPU 에서 돌게 바꾼 것이다. 칩마다 파일이 다르고, 앱은 `Build.SOC_MODEL` 이 같은 것 하나만 목록(`ModelCatalog.bundled`)에 넣는다. 맞는 것이 없는 기기에서는 안내에도 모델 관리에도 나오지 않는다. 어느 칩을 어디까지 확인했는지는 [NPU_DEVICES.md](NPU_DEVICES.md) 에 있다.
글을 적는 decoder 와, NPU 가 멈췄을 때의 대비책으로 전사 Q8_0 도 있어야 한다. S24 Ultra 에서 12분 녹음의 전사가 9~11분에서 2분 남짓으로 준다([PERFORMANCE_REPORT.md](PERFORMANCE_REPORT.md) 의 「NPU 로 전사」).

- 설치하면 따로 고르지 않아도 다음 전사부터 NPU 를 먼저 쓴다. CPU 로 돌던 전사는 끊기지 않으면 CPU 로 끝낸다. 멈췄다가 이어서 하면 남은 부분은 NPU 로 한다. 설정 > 고급 설정과 진단에서 CPU 를 골라 두었으면 그대로 CPU 로 한다. 13초가 안 되는 녹음과 NPU 가 멈춘 때에도 CPU 로 한다.
- 처음 쓸 때 NPU 가 맞는 답을 내는지 확인하고, 아니면 CPU 로 한다. 결과는 고급 설정과 진단의 「NPU 확인」에 나온다.
- 문맥 바이너리 8쌍(`part0_ctx.onnx`, `part0_ctx_qnn.bin` ...)을 정한 차례로 이어 붙인 파일이다. 앱은 설치하면서 다시 16개로 나눠 두고, 확인, 복구, 삭제, 저장공간은 다른 모델과 똑같이 다룬다. 차례와 해시는 `scripts/npu/context.lock.json` 에 있다.
- 받는 길은 다른 모델과 같다. 이어받기, 블록과 전체 해시, 연결 고르기, 파일로 설치가 모두 한 벌이다.
- 올린 것을 컴퓨터에서 받기: `python3 scripts/npu/pack_context.py SM8650 --fetch`. 직접 만들기: `python3 scripts/npu/pack_context.py SM8650`. 둘은 바이트까지 같다. 문맥 바이너리부터 만드는 법은 [native/npu/README.md](../native/npu/README.md).

## 앱에서 받기 (online 판)

모델이 없으면 앱을 켤 때 안내가 뜬다. 모델마다 하는 일과 크기, 합친 크기, 휴대폰에 남은 공간을 보고 「Wi-Fi로 받기」나 「모바일 데이터로 받기」를 누른다.
「나중에」로 닫으면 다음에 켤 때 다시 묻는다. 모델 없이 전사하려고 할 때, 설정 > 모델 관리에서 내려받기를 누를 때도 같은 안내가 뜬다.

「빠른 전사」가 도는 휴대폰에서는 이렇게 권한다. 다른 휴대폰의 안내에는 나오지 않는다.

| 휴대폰에 있는 것 | 켤 때 |
|---|---|
| 전사나 화자 분리 모델이 없다 | 함께 권한다. 체크를 풀면 빼고 받고, 합친 크기와 모자란 공간에서도 빠진다. 이것 때문에만 공간이 모자라면 처음부터 풀려 있다. 한 번 빼고 받았으면 다음부터는 체크가 풀린 채로 나온다 |
| 두 모델이 다 있고 「빠른 전사」만 없다 | 한 번만 권한다. 어떻게 닫든 다시 묻지 않는다. 설정 > 모델 관리에서는 언제든 받을 수 있다 |
| 「빠른 전사」까지 있다(파일로 설치한 것도 같다) | 권하지 않는다. 나중에 지워도 묻지 않는다 |
| 전사 장치를 CPU 로 골라 두었다 | 두 모델이 있으면 권하지 않는다. 없으면 체크가 풀린 채로 나온다 |

| 고른 것 | 받는 연결 |
|---|---|
| Wi-Fi로 받기 | 데이터 요금이 붙지 않는 Wi-Fi 와 유선. 휴대폰 핫스팟처럼 요금이 붙는 Wi-Fi 는 기다린다 |
| 모바일 데이터로 받기 | 어느 연결이든. Wi-Fi 에 연결되어 있으면 Wi-Fi 로 받는다 |

- 받는 동안에는 홈에 진행률이 보인다. 거기서 「받는 방법 바꾸기」를 누르면 받은 데서 이어 다른 연결로 받는다.
- 여러 모델은 하나씩 차례로 받는다. 「빠른 전사」는 맨 나중이다. 받던 중에 다른 모델을 맡기면 비켜 주고, 그것이 끝나면 받은 데서 이어 간다.
- 앱을 닫거나, 시스템이 앱을 끄거나, 휴대폰을 다시 켜도 이어진다. 시스템의 사용자 시작 데이터 전송(UIDT)에 맡긴다. 설정에서 「강제 종료」하면 멈춘다. 다시 열면 남은 크기로 안내하고, 받은 데서 이어 받는다.
- 연결이 끊기면 10초, 20초, 30초로 조금씩 늘려 쉬었다가 다시 받는다.
- 받기 전에 저장공간을 확인하고 파일 자리를 먼저 잡는다. 녹음할 자리로 512 MiB 는 남긴다. 모자라면 얼마를 더 비워야 하는지 알리고 받기 단추를 막는다.
- 8 MiB 블록마다 해시를 확인한다. 틀린 블록만 다시 받는다. 다 모이면 디스크에서 다시 읽어 전체 SHA-256 을 확인한 뒤에야 엔진에 경로를 내준다.
- 저장소(Hugging Face)에 보내는 것은 파일 주소와 받을 자리뿐이다. 기기 이름이 든 기본 User-Agent 대신 `malgyeol` 을 보낸다.

## 파일로 설치 (두 판 모두)

`offline` 판에는 인터넷 권한이 없다. 컴퓨터에서 받아 옮긴다. `online` 판에서도 할 수 있다.

```sh
# 컴퓨터에서 받고 SHA-256 을 확인한다
python3 scripts/asr/fetch_assets.py gguf-q8
scripts/diar/fetch_assets.sh model

# 휴대폰의 Download 폴더로 옮긴다 (USB 로 끌어다 놓아도 된다)
M=~/Developments/malgyeol/models
adb push $M/cohere-transcribe-2.0/gguf/cohere-transcribe-2.0-Q8_0.gguf /sdcard/Download/
adb push $M/nemotron-3-diarization/Nemotron-3-Diarization.nemo /sdcard/Download/

# 빠른 전사(NPU). 없어도 되고, 휴대폰의 칩에 맞는 것이어야 한다(adb shell getprop ro.soc.model)
python3 scripts/npu/pack_context.py SM8650 --fetch
adb push $M/npu/cohere-transcribe-2.0-encoder-w8-sm8650.bin /sdcard/Download/
```

그다음 앱에서 설정 > 모델 관리로 간다. `offline` 판은 「파일로 설치」를 누르고, `online` 판은 오른쪽 위 점 세 개 안의 「파일로 설치」를 누른다. 여러 개를 한꺼번에 골라도 되고, 어느 모델인지는 크기로 알아본다.
앱이 자기 저장소로 복사하므로 설치하는 동안에는 파일 크기의 두 배가 필요하다. 끝나면 Download 의 원본은 지워도 된다. 앱은 원본을 지우지 않는다.
일부가 깨진 파일이면 온전한 블록은 남긴다. 다시 받은 파일을 고르면 나머지만 채운다.

어느 판을 다른 판 위에 덮어 깔아도 설치한 모델은 그대로 쓴다. 두 판은 applicationId 와 서명이 같다.
받는 도중에 offline 판을 덮어 깔면 내려받기는 멈추고 받은 블록은 남는다. 파일을 고르면 나머지만 채운다.

## 확인, 복구, 업데이트, 삭제

| 하는 일 | 어떻게 되나 |
|---|---|
| 파일 확인 | 전체를 다시 읽는다. 깨진 블록이 있으면 모델을 거두고, 「깨진 부분 다시 받기」가 그 블록만 받는다 |
| 업데이트 | 앱이 고정한 revision 이 바뀌면 단추가 나온다. 새 판을 다 받아 확인할 때까지 옛 판을 쓰고, 그 뒤 옛 판을 지운다 |
| 받던 파일 지우기, 모델 삭제 | 한 번 더 묻고 지운다. 스스로 지우는 일은 업데이트 뒤의 옛 판뿐이고, 화면이 미리 알린다 |

## 놓이는 자리

`files/models/<모델>/<파일 SHA-256 앞 12글자>/`. 다른 앱은 읽을 수 없고 백업에서도 빠진다.

| 파일 | 뜻 |
|---|---|
| `<이름>.gguf` + `receipt.json` | 확인이 끝난 모델과 그 증서(revision, SHA-256, 크기, 시각) |
| `<이름>.gguf.part` + `.blocks` | 받는 중인 파일과, 맞은 블록의 기록 |
| `problem` | 멈춘 까닭 |

「빠른 전사」는 `<이름>.bin` 과 `<이름>.bin.part` 가 파일 16개가 든 폴더다.

증서가 있어도 파일의 크기나 고친 시각이 그때와 다르면 경로를 내주지 않는다.

## 고정한 판을 바꿀 때

1. `scripts/asr/assets.lock.json` 이나 `scripts/diar/assets.lock.json` 의 revision 과 SHA-256 을 바꾸고 받는다.
2. 화자 분리는 `scripts/diar/convert_gguf.py` 로 GGUF 를 만들고 정확도를 다시 잰다.
   「빠른 전사」는 칩마다 문맥 바이너리를 새로 만들어 정확도를 다시 재고 `python3 scripts/npu/pack_context.py <칩> --pin` 으로 묶는다. 해시가 `scripts/npu/context.lock.json` 에 적히고, 내용이 바뀌었으면 `revision` 이 비워진다. 나온 파일을 올리고 그 commit 을 `revision` 에 적는다. 비어 있는 칩은 앱의 목록에 들어가지 않는다.
3. 목록과 조립법을 새로 만든다. 결과가 2 의 GGUF 나 올린 파일과 바이트까지 같지 않으면 아무것도 쓰지 않는다.

```sh
~/Developments/malgyeol/third_party/venv-diar/bin/python scripts/models/make_catalog.py
./gradlew :core:modelmanager:testDebugUnitTest     # 목록이 lock 파일과 같은지도 본다
```

## 시험

```sh
./gradlew :core:modelmanager:testDebugUnitTest :feature:settings:testDebugUnitTest

# 임시 에뮬레이터에서 진짜 화자 분리 모델로: 앱이 죽음, 끊김, 뒤집힌 비트, 다른 크기, 모자란 공간, 멈춤, 삭제
scripts/android/verify_emulator.sh 37.0 --models
```

`scripts/models/test_server.py` 가 이 컴퓨터의 모델 파일을 저장소처럼 내주면서 고장을 낸다. debug 앱만 그 서버를 쓸 수 있고, 릴리스 앱에는 주소를 바꾸는 코드가 없다.

## 라이선스 고지

앱의 모델 관리 화면 아래에 출처, 고친 점, 라이선스 전문을 담았다. 전문은 앱 안에 있어 offline 판에서도 보인다.

| 모델 | 만든 곳 | 라이선스 | 고친 점 |
|---|---|---|---|
| Cohere Transcribe 2.0 | Cohere. GGUF 변환은 handy-computer | Apache-2.0 | 우리가 고친 것 없음 |
| 빠른 전사 | Cohere. 변환은 우리가 했다 | Apache-2.0 | encoder 만 떼어 가중치를 8비트로 줄이고 칩에 맞는 NPU 형식으로 컴파일 |
| Nemotron 3 Diarization | NVIDIA | OpenMDW-1.1 | 파일 형식만 GGUF 로. 값은 그대로. 학습용 머리 두 개는 옮기지 않음 |

전문의 출처: `https://www.apache.org/licenses/LICENSE-2.0.txt`, `https://github.com/OpenMDW/OpenMDW` `1.1/LICENSE.OpenMDW-1.1` (`b26b32b34ad2edcc29a7707abb68dcfb25a538c1`).
