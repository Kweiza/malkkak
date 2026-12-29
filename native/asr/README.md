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

NPU encoder 와 함께 돌리는 것은 `native/npu/README.md` 에 있다(`mg-asr --npu <폴더> --npu-lib <폴더>`).

입력은 16 kHz WAV 다. 샘플레이트 변환은 하지 않고 `MG_ASR_UNSUPPORTED_AUDIO` 로 거절한다.

## 시험

```sh
export MG_ASR_TEST_MODEL=<모델.gguf> MG_ASR_TEST_WAV=<20초 넘는 16 kHz WAV> MG_ASR_TEST_BACKEND=metal
ctest --test-dir native/asr/build/host --output-on-failure
# 읽은 음성이 메모리에 쌓이지 않는지는 Linux 에서만 본다. 폰과 같은 갈래다
docker run --rm -v "$PWD/native/asr:/asr:ro" gcc:14 sh -c 'cd /asr && g++ -std=c++17 -Isrc tests/test_pcm_source.cpp src/pcm_source.cpp -o /tmp/t && /tmp/t'
cd bench/asr && uv run pytest
```

이름이 `rehear` 로 시작하는 시험은 녹음이 따로 있어야 한다. `scripts/asr/evaluate_rehear.sh sets` 가 만드는
`datasets/asr-runs/rehear/tune-faint.wav` 를 `MG_ASR_TEST_QUIET_WAV` 로 준다. 앞 70초만 쓴다.

바쁜 컴퓨터에서 `cpu` 로 돌릴 때는 `MG_ASR_TEST_THREADS=4` 처럼 스레드를 줄인다. 코어보다 많으면 서로 기다리느라 몇 배 느려진다.

- `pcm_source`, `word_list`, `missed`, `host_batches`, `c_abi`: 모델 없이 돈다. WAV 읽기, 단어를 고르는 규칙, 다시 들을 곳을 고르고 되찾은 말을
  끼우는 규칙, 밖의 encoder 에 무엇을 언제 묶어 보내는지, 잘못된 인자와 한도, 닫힌 손잡이.
- `model`: 조각이 빈틈없이 이어지는지, 취소와 이어하기가 처음부터 돌린 것과 같은지, 겹쳐 부르면 `BUSY` 인지.
  자주 쓰는 단어로 바뀐 자리를 모두 되돌리면 등록하지 않은 글이 되는지도 본다. 환경변수가 없으면 건너뛴다.
- `redo`: 출력 한도에 걸린 조각을 나눠 다시 푸는 길. 한도를 28 토큰으로 줄여 따로 빌드한 엔진으로, 다시 풀린 토막과
  끝내 못 푼 토막이 약속대로 나오는지, 토막 안에서도 단어가 바뀌고 되돌려지는지 본다. 환경변수는 `model` 과 같다.
- `host_encoder`: encoder 를 밖에서 받는 길. 같은 GGUF 의 CPU encoder 를 밖의 것인 척 끼워, 한 번에 넘기는 조각 수가 몇이든
  결과가 비트까지 같은지, 다시 푸는 토막도 거치는지, 쉬기, 취소, 실패한 자리부터 CPU 로 잇기가 되는지 본다. 환경변수는 `model` 과 같다.
- `rehear`, `rehear_redone`: 빠진 말 다시 듣기. 되찾은 말을 빼면 끈 결과와 글, 단어, 시각이 같은지, 이어하기, 취소, 자주 쓰는 단어, 밖의
  encoder 와 함께 되는지 본다. 뒤의 것은 한도를 56 토큰으로 줄여, 나눠 다시 푼 토막 안에서도 되는지 본다.
- `rehear_host`, `rehear_host_redone`: 그것을 밖의 encoder 에서 할 때. 다시 들을 구간이 다음 묶음에 얹혀 가는지(부르는 수), 그래도 모델의 encoder 를 쓴
  엔진과 비트까지 같은지, 구간을 기다리던 조각이 실패와 취소에서 끝난 것으로 나오지 않는지, 거기서 이어 하면 처음부터 한 것과 같은지 본다.
- `bench/asr/tests`: 지표 계산, 공식 저장소가 준 한국어 기대 결과(verbatim, clean)와 글이 같은지, 그리고 실제로
  되풀이하는 AMI 세 구간(`test_repeat.py`). AMI 녹음은 `scripts/diar/fetch_assets.sh ami` 로 받는다. 사람 음성에서 이름이 바뀌고
  되돌려지는지는 `test_word_list.py` 가 본다(`scripts/asr/fetch_assets.py fleurs-ko-train-dev`).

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
- **취소**는 float32 파일을 훑는 동안, 디코더 토큰 사이, 조각 사이에서 듣는다. encoder 가 도는 동안에는 기다린다. 하다 만
  조각의 글은 버리므로 결과의 글은 늘 끝난 조각을 이은 것이다.
- **CPU 스레드**: `n_threads` 0 은 쓸 수 있는 코어를 8개까지 모두 쓴다. S24 Ultra 에서는 느린 코어 둘을 뺀 6 이 짧은 녹음에서 가장 빨랐다.
- **메모리**: 음성은 조각마다 그 자리만 파일에서 읽는다(패치 0009). 통째로 풀어 두지 않고 임시 파일도 만들지 않는다.
  그러니 전사하는 동안 그 파일의 내용을 바꾸거나 줄이면 안 된다. 이름을 지우는 것은 괜찮다. 읽다 실패하면
  `MG_ASR_IO_ERROR` 이고, `on_piece` 로 준 조각까지는 쓸 수 있다. 다시 들을 구간을 기다리던 조각은 주지 않은 것이다. 나눌 자리를
  찾느라 맨 먼저 조각마다 끝 5초를 훑으므로, 거기서 실패하면 준 조각이 하나도 없다.
- **backend 를 몰래 바꾸지 않는다.** 고른 것을 못 쓰면 실패한다. `mg_asr_stats` 의 노드 수와 행렬곱 비율은 스케줄러가
  실제로 배치한 장치를 읽은 것이다. 조각마다도 준다(`mg_asr_piece` 의 `nodes_*`). 끝까지 가지 못해도 받은 조각이 어디서 돌았는지 안다.
- **전사문은 로그 콜백에 넘기지 않는다.**

## 자주 쓰는 단어

`mg_asr_params.word_list` 에 단어를 넣으면 그 말이 나온 자리를 등록한 꼴로 적는다. 모델은 문맥 단어를 받지 않으므로
(공식 모델 카드) 모델도 디코딩도 그대로 두고, 조각을 다 받아 적은 뒤에 한 번 더 본다.

1. 받아 적은 글과 단어를 소리로 바꿔, 비슷하게 들리는 자리를 찾는다(`src/sound.cpp`, `src/word_list.cpp`).
2. 그 자리에 단어를 넣은 글을 같은 음성에서 모델이 다시 채점한다(패치 0006). 원래 글과의 점수 차이를 얻는다.
3. 차이가 정해 둔 여유 안이면 바꾼다. 여유(자연로그)는 한글로 들은 로마자 단어가 소리까지 똑같으면 20, 소리는 똑같아도
   남남일 수 있으면(짧은 말, 한글끼리, 더 띄어 적힌 말) 12, 비슷하기만 하면 10 아래에서 소리가 먼 만큼 깎는다.

부르는 쪽이 알아야 할 것:

- **읽는 법(별칭)을 함께 받는다.** 로마자 단어는 별칭이 없으면 철자로 소리를 어림하는데, 한국어로 말한 영어 용어는 별칭이
  있을 때 훨씬 잘 맞는다. 대문자 약어(GPU)는 글자 이름으로 읽으므로 별칭이 없어도 된다.
- **바뀐 자리는 모두 `changes` 로 나온다.** 원래 말, 시각, 점수 차이가 있다. 되돌릴 때는 조각의 `text[text_begin, text_end)` 자리에
  `original` 을 놓는다. 원래 말은 단어를 등록하지 않았을 때 나왔을 말과 같다. 시각을 못 맞춘 조각과 띄어 쓰지 않는
  일본어 · 중국어 글에서는 `first_word` 가 -1 이고 시각이 없다. 되돌리는 길은 같다.
- **설정에 지문을 적어 둔다.** `mg_asr_word_list_fingerprint` 는 단어, 별칭, 고르는 규칙이 같으면 같다. 이어하기 전에 견주어
  다르면 처음부터 다시 한다. 빈 목록의 지문은 빈 글이고, 결과는 기능이 없을 때와 같다. 등록한 차례는 지문에 안 들어가니
  `list_index` 를 저장해 두고 나중에 풀지 않는다. 바뀐 자리를 받을 때 단어를 함께 적어 둔다.
- **한도**: 단어 1,000개, 단어마다 별칭 8개, 하나에 UTF-8 120바이트(한글 40자). 소리가 둘은 있어야 한다. 저장하기 전에
  `mg_asr_list_word_valid` 로 확인한다. 한글은 완성형(NFC)으로 넘긴다.
- **못 하는 것**: 어절의 처음부터만 맞춘다(「신제품피그마」 의 뒤쪽은 못 찾는다). 모델이 아예 빠뜨렸거나 소리가 크게 다르게 적은 말은
  못 고친다. 소리 넷보다 짧은 말(「이은」)은 똑같은 소리만 본다. 두 낱말로 띄어 적힌 말을 붙이는 것은 소리 아홉 이상일 때만
  한다. 영어로 적힌 말의 활용(event, events)은 건드리지 않는다.
- **취소**는 단어를 찾는 동안에는 듣지 않는다. 조각마다 단어 1,000개에 수십 ms, 별칭까지 모두 채우면 1초 가까이 걸린다(맥).
- **소리가 비슷한 다른 말을 바꿀 수 있다.** 「test」 를 등록하면 「태스크」 가 바뀐 적이 있다. 화면은 바뀐 자리를 보여 주고 되돌릴 수 있게 한다.

## 빠진 말 다시 듣기

한 조각(35초)에 크기가 많이 다른 목소리가 있으면 모델이 작은 목소리를 통째로 건너뛰는 일이 있다. `mg_asr_params.rehear_missed`
(명령줄은 `--rehear`)를 켜면 그런 곳을 찾아 같은 모델로 따로 다시 듣는다(패치 0008). 기본은 꺼짐이다. 얼마나 되찾고 얼마나 틀리는지는
[`docs/ACCURACY_REPORT.md`](../../docs/ACCURACY_REPORT.md) 「빠진 말 다시 듣기」에 있다.

1. 조각을 다 받아 적은 뒤 단어가 3초 이상 없는 구간을 찾는다.
2. 그 구간에서 CTC 헤드가 서로 다른 라벨을 초당 둘 이상 내고, 라벨이 있는 프레임이 95% 이하면 말이 있다고 본다. 쉬는 곳에서는 거의 비고,
   고른 잡음에서는 같은 것만 되풀이하거나 빈 프레임이 없다. 이 헤드는 단어 시각을 내려고 조각마다 이미 돌므로 더 드는 계산이 없다. 라벨은
   거칠어서 글로 쓰지 않는다.
3. 그 구간을 앞뒤 0.3초를 붙여 따로 듣는다. 17.5초보다 길면 공식 규칙으로 나눈다. 구간 안에서 나온 말만 그 자리에 끼우고, 되찾은 말의 시각은
   앞뒤 말을 넘지 않는다.

부르는 쪽이 알아야 할 것:

- **되찾은 말은 모두 `recovered` 로 나온다.** 그것을 빼면 끈 결과와 글, 단어, 시각이 같다. 작게 들린 말이라 다른 말보다 자주 틀리므로
  화면은 되찾은 말임을 보인다.
- **자주 쓰는 단어와 함께 켜도 된다.** 빈 구간은 바꾸기 전 글로 찾고, 빈 구간을 넘어가는 바꾸기는 하지 않는다. 그래서 바뀐 곳을 모두 되돌리면
  등록하지 않은 때의 글이 나온다.
- **이어하기는 앞서와 같은 값으로 한다.** 다시 듣는 구간은 조각을 벗어나지 않으므로 이어 해도 처음부터 한 것과 같다.
- **더 드는 시간**은 조각의 `reheard_count` 와 `reheard_samples` 로 안다. CPU 에서는 길이만큼 든다.
- **밖의 encoder(NPU)에서는 다음 묶음에 얹어 보낸다.** NPU encoder 는 부를 때마다 모델 조각을 갈아 끼우느라 8 ~ 10초가 들어, 다시 들을 구간마다
  따로 부르면 전체가 크게 느려진다. 그래서 `on_piece` 가 다르게 온다.
  - 다시 들을 구간이 돌아올 때까지 그 조각과 뒤 조각의 `on_piece` 를 미뤘다가 차례대로 몰아서 부른다. 묶음 8 이면 많게는 열일곱 조각을 푸는 동안,
    마지막 묶음이 떠난 뒤에는 끝까지 오지 않을 수 있다. 온 것은 늘 끝난 조각이라 그대로 저장하고 그 `end_sample` 부터 이어 하면 된다.
  - 그 사이의 진행률과 쉬기는 `on_step` 으로 한다. 조각 하나를 풀 때마다 온다.
  - 그 전에 취소하거나 encoder 가 실패하면 미뤄 둔 조각은 버린다. 이어 하면 다시 푼다.
- **못 하는 것**: 3초보다 짧게 빠진 말, 다른 사람의 말과 겹쳐서 빠진 말, 따로 들어도 모델이 못 알아듣는 말.
- 단어 시각을 못 맞춘 조각은 어디가 비었는지 몰라 건너뛴다.

## encoder 를 밖에서 받기

`mg_asr_open_with_encoder` 는 encoder 를 부르는 쪽이 준 함수로 돌린다. 쓰는 곳은 NPU(`native/npu`)다. mel, 음성 나누기, decoder, 단어 시각,
다시 풀기는 이 엔진이 CPU 에서 그대로 하고, 파일에서 decoder 와 시각 헤드의 가중치만 올린다(Q8_0 에서 2.2 GB 가 아니라 0.24 GB).

- **묶음**: 엔진이 음성 조각을 `batch` 개까지 모아 한 번에 넘긴다. decoder 가 앞 묶음을 푸는 동안 다음 묶음을 다른 스레드에서 미리 돌린다.
  앞서 도는 것은 하나뿐이고 `encode` 를 겹쳐 부르지 않는다. 빠진 말을 다시 들으면(`rehear_missed`) 그 구간을 다음 묶음에 얹어, 한 번에 `batch` 의
  두 배까지 넘긴다. 녹음의 조각을 다 보낸 뒤에는 encoder 가 비는 대로 남은 구간만 넘긴다.
- **쉬기**: `on_step`(또는 `on_piece`) 안에서 돌아가지 않으면 된다. 돌던 묶음까지만 끝나고 새 묶음은 시작하지 않는다.
- **취소**: `encode` 에 넘어온 `should_stop` 이 참이 된다. 그것을 자주 물어야 취소가 빠르다.
- **실패**: 다른 장치로 바꾸지 않는다. 끝난 조각까지의 결과와 함께 `MG_ASR_ENCODER_FAILED` 를 돌려준다. 이어 가려면 부르는 쪽이
  `mg_asr_open` 으로 CPU 엔진을 열어 마지막 `end_sample` 부터 전사한다. 명령줄의 `--npu-or-cpu` 가 그 보기다.
- **기록**: `mg_asr_result_encoder` 가 장치 이름, 묶음과 조각의 수, encoder 시간, CPU 로 넘어간 연산 수, 실패한 까닭을 준다. `mg_asr_stats` 의
  `encode_ms` 는 여기에 CPU 에서 도는 몫(decoder 로 넘기는 투영과 시각 헤드)을 더한 것이다. 둘 다 decoder 와 겹쳐 돈 시간이라 `decode_ms` 와 더하면
  전체보다 길다.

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
| `0004-vulkan-qualcomm-large-head-rows` | 헤드가 큰 어텐션을 한 번에 여러 행 돌리면 장치를 잃는다(#34727) |
| `0005-redo-truncated-pieces` | 출력 한도에 걸린 조각만 더 짧게 나눠 다시 풀기. 0001 위에 얹는다 |
| `0006-score-alternatives` | 받아 적은 글의 다른 표기를 같은 음성에서 채점해 나은 것으로 바꾸기. 0001, 0005 위에 얹는다 |
| `0007-host-encoder` | encoder 의 결과를 밖에서 받기, encoder 를 뺀 가중치만 올리기, 묶음을 미리 돌리기. 0001, 0005, 0006 위에 얹는다 |
| `0008-rehear-missed` | 글이 비었는데 말소리가 있는 구간을 다시 듣고 끼우기. 0001, 0005, 0006, 0007 위에 얹는다 |
| `0009-read-audio-as-needed` | 음성을 통째로 받지 않고 조각마다 그 자리를 달라고 하기. 0001, 0005, 0006, 0007, 0008 위에 얹는다 |

CPU 는 `armv8.2-a+dotprod+fp16` 으로 짓는다. i8mm 은 일부러 뺐다(켜면 ggml 이 tinyBLAS 를 빼 더 느려진다, transcribe.cpp #194).
S24 Ultra 에서 두 판의 속도를 견준 적은 없다.
