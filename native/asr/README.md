# 전사 엔진

Cohere Transcribe 2.0(2B)을 기기 안에서 돌리는 C++17 라이브러리다. 추론은 [transcribe.cpp](https://github.com/handy-computer/transcribe.cpp)
0.6.0(commit `fcdf11ce3937`)이 하고, 이 폴더는 그 위에 작은 C ABI(`include/malgyeol_asr.h`)를 얹는다.
PC 명령줄 도구 `mg-asr` 와 Android JNI 가 같은 라이브러리를 쓴다. JNI 는 아직 없다.

정확도는 [`docs/ACCURACY_REPORT.md`](../../docs/ACCURACY_REPORT.md)에 있다. S24 Ultra 에서 잰 속도와 메모리도 거기 있다.

## 빌드와 실행

```sh
python3 scripts/asr/fetch_assets.py          # 모델 · 소스 · 평가 자료를 고정한 판으로 받고 SHA-256 확인

cmake -S native/asr -B native/asr/build/host -G Ninja && cmake --build native/asr/build/host
native/asr/build/host/mg-asr --model <모델.gguf> --backend metal 녹음.wav      # JSON 한 줄

scripts/asr/build_android.sh vulkan          # arm64-v8a, CPU + Vulkan. 정렬과 기호까지 검사
scripts/asr/build_android.sh cpu
ADB_SERIAL=<기기> scripts/asr/run_on_device.py vulkan <모델.gguf> <WAV 목록> <결과 폴더>
ADB_SERIAL=<기기> scripts/asr/device_session.sh <결과 폴더>   # 실기기 실측 전체. 끊기면 그대로 다시 돌린다
python3 scripts/asr/heat.py <결과 폴더> --every 60            # 뜨거워지며 느려지는 정도
```

입력은 16 kHz WAV 다. 샘플레이트 변환은 하지 않고 `MG_ASR_UNSUPPORTED_AUDIO` 로 거절한다.

## 시험

```sh
export MG_ASR_TEST_MODEL=<모델.gguf> MG_ASR_TEST_WAV=<20초 넘는 16 kHz WAV> MG_ASR_TEST_BACKEND=metal
ctest --test-dir native/asr/build/host --output-on-failure
cd bench/asr && uv run pytest
```

바쁜 컴퓨터에서 `cpu` 로 돌릴 때는 `MG_ASR_TEST_THREADS=4` 처럼 스레드를 줄인다. 코어보다 많으면 서로 기다리느라 몇 배 느려진다.

- `pcm_source`, `c_abi`: 모델 없이 돈다. WAV 읽기, 잘못된 인자, 닫힌 손잡이.
- `model`: 조각이 빈틈없이 이어지는지, 취소와 이어하기가 처음부터 돌린 것과 같은지, 겹쳐 부르면 `BUSY` 인지.
  환경변수가 없으면 건너뛴다.
- `redo`: 출력 한도에 걸린 조각을 나눠 다시 푸는 길. 한도를 28 토큰으로 줄여 따로 빌드한 엔진으로, 다시 풀린 토막과
  끝내 못 푼 토막이 약속대로 나오는지 본다. 환경변수는 `model` 과 같다.
- `bench/asr/tests`: 지표 계산, 공식 저장소가 준 한국어 기대 결과(verbatim, clean)와 글이 같은지, 그리고 실제로
  되풀이하는 AMI 세 구간(`test_repeat.py`). AMI 녹음은 `scripts/diar/fetch_assets.sh ami` 로 받는다.

## 부르는 쪽이 알아야 할 것

- **미리 자르지 않는다.** 런타임이 공식 규칙으로 나눈다. 조각마다 `on_piece` 가 불린다. 진행률과 체크포인트는
  여기서 얻고, 다시 시작할 때는 마지막 `end_sample` 을 `start_sample` 로 준다.
- **전사 못 한 구간이 나올 수 있다.** 모델은 가끔 같은 말을 되풀이하다 출력 한도(512 토큰)에 걸린다. 공식 추론도
  그렇다. 엔진은 그런 조각만 무음 자리에서 17.5초, 8.75초, 4.375초로 줄여 가며 다시 푼다.
  - 다시 푼 조각은 `parts` 가 NULL 이 아니다. 처음 글은 `first_text`, 나눠 푼 토막은 `parts` 에 있다.
  - `parts[i].word_count` 는 그 토막에서 온 단어 수다. 글이 있는데 0 이면 그 토막만 시각을 못 맞춘 것이다.
  - 끝내 못 푼 토막은 `parts[i].failed` 이고 `truncated` 와 `MG_ASR_TRUNCATED` 가 선다. 그 구간의 글은 조각의 글과
    단어에 안 들어가므로 화면에는 `begin_sample ~ end_sample` 을 「전사 못 함」으로 보인다.
  - 조각의 경계와 `on_piece` 가 불리는 차례는 다시 풀어도 같다. 이어하기 자리는 토막이 아니라 조각의 `end_sample` 이다.
- **취소**는 파일을 푸는 동안, 디코더 토큰 사이, 조각 사이에서 듣는다. encoder 가 도는 동안에는 기다린다. 하다 만
  조각의 글은 버리므로 결과의 글은 늘 끝난 조각을 이은 것이다.
- **CPU 스레드**: `n_threads` 0 은 쓸 수 있는 코어를 8개까지 모두 쓴다. S24 Ultra 에서는 느린 코어 둘을 뺀 6 이 짧은 녹음에서 가장 빨랐다.
- **메모리**: 파일은 float32 임시 파일로 풀어 매핑한다(1시간에 약 230 MB, `scratch_dir`). 만들자마자 이름을 지우므로
  앱이 죽어도 남지 않는다. Android 에서는 `scratch_dir` 를 꼭 준다.
- **backend 를 몰래 바꾸지 않는다.** 고른 것을 못 쓰면 실패한다. `mg_asr_stats` 의 노드 수와 행렬곱 비율은 스케줄러가
  실제로 배치한 장치를 읽은 것이다.
- **전사문은 로그 콜백에 넘기지 않는다.**

## 정밀도와 backend

| | F16 (4.34 GB) | Q8_0 (2.35 GB) |
|---|---|---|
| CPU | 못 쓴다. ggml 이 F32 로 올려 약 13 GB 를 쓴다 | 쓴다 |
| Vulkan | 글은 PC 와 같다. 다만 S24 Ultra 에서 메모리가 모자라 죽은 적이 있다 | 엔진이 `MG_ASR_UNSAFE_PRECISION` 으로 거절한다 |
| Metal (PC 검증용) | 쓴다 | 쓴다 |

Vulkan 의 양자화 모델은 Adreno 750 에서 틀린 답을 낸다는 보고([llama.cpp #29165](https://github.com/ggml-org/llama.cpp/pull/29165))가
있어 막았다. S24 Ultra 에서 막은 것을 풀고(`build_android.sh vulkan-unsafe`) 재 보니 5발화의 글과 단어 시각은 PC 와 모두 같았다.
패치 0002 가 막아 준 것으로 보이지만 확인하지는 않았다. 그래도 속도가 0.49배로 F16 GPU 의 절반도 안 되고 같은 파일을 쓰는 CPU 보다도
느려서 계속 막아 둔다. 양자화 행렬곱의 fp16 셰이더가 몇 배 느리다는 보고(#35603)와 맞는 결과다.

GPU 는 모델 전체를 비울 수 없는 메모리에 올린다. F16 은 S24 Ultra 에서 4.3 GB 를 잡아 다른 앱을 여럿 끝냈고, 두 번째 적재에서는 커널 OOM 으로
엔진이 죽었다. CPU 의 Q8_0 은 모델 파일을 매핑해 쓰므로 모자라면 시스템이 비웠다가 다시 읽을 수 있다. 앱은 이 차이를 보고 고른다.

단어 시각을 내는 CTC 헤드와 경계 헤드는 어느 파일에서나 F32 다. 공식 모델을 재 보면 CTC 헤드의 값이
FP16 최댓값의 126%까지 커지므로 이 헤드는 F16 으로 바꾸면 안 된다.

## 패치

`cmake/TranscribeCpp.cmake` 가 고정한 commit 을 빌드 폴더에 따로 풀고 아래를 차례로 적용한다. 공용 체크아웃은 고치지 않는다.

| 파일 | 까닭 |
|---|---|
| `0001-piece-callback-and-placement` | 조각이 끝날 때마다 알림, 중간부터 이어하기, 실제 연산 배치 읽기 |
| `0002-vulkan-avoid-8bit-vectors` | Adreno 컴파일러가 8비트 벡터 셰이더를 틀리게 만든다(llama.cpp #30821). Android 에서만 켠다 |
| `0003-vulkan-qualcomm-submit-cap` | 한 번에 너무 많이 제출하면 드라이버가 장치를 잃는다(#35596) |
| `0004-vulkan-qualcomm-large-head-rows` | 행이 많은 출력 헤드의 행렬곱(#34727) |
| `0005-redo-truncated-pieces` | 출력 한도에 걸린 조각만 더 짧게 나눠 다시 풀기. 0001 위에 얹는다 |

CPU 는 `armv8.2-a+dotprod+fp16` 으로 짓는다. i8mm 은 일부러 뺐다(켜면 ggml 이 tinyBLAS 를 빼 더 느려진다, transcribe.cpp #194).
S24 Ultra 에서 두 판의 속도를 견준 적은 없다.
