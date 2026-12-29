# 구조

요구사항은 [docs/SPEC.md](docs/SPEC.md) 가 정본입니다. 이 문서는 지금 있는 것이 어떻게 생겼고 왜 그렇게 했는지, 다음 작업이 어디에 붙는지를 적습니다.

## 모듈

SPEC 12 의 이름을 따르되 내용이 있는 것만 만들었습니다.

| 모듈 | 하는 일 | 아는 것 |
|---|---|---|
| `:app` | 두 판, 서명, 화면 길 잇기, 앱 시작 때 복구 | 전부 |
| `:app:e2e` | 설치된 앱을 밖에서 눌러 보는 시험 | 없음(별도 프로세스) |
| `:core:common` | 녹음 파일의 자리와 녹음할 자리로 남길 공간, 서비스의 시작 요청 세기, 오류 메시지를 뺀 로그 글, 시계 글, 코루틴 이름표, 글 견주기·찾기·용어 바꾸기 규칙(`text`). 순수 JVM | 없음 |
| `:core:audio` | WAV 읽기·쓰기·고치기, 녹음 엔진, 마이크 고르기, 파형, 표본율 변환, `Recorder` 인터페이스 | common |
| `:core:inference` | 엔진, 화자 배정, 확인된 모델의 인터페이스와 실패 종류. 순수 JVM | 없음 |
| `:core:engine` | 위 인터페이스의 네이티브 구현. 추론 프로세스, AIDL, JNI | inference |
| `:core:database` | Room 표와 마이그레이션, 저장소, 처리 대기열, 전사 고치기와 되돌리기, 용어 사전, 지우기 | common, inference |
| `:core:processing` | 녹음 하나를 끝까지 처리하는 순서, 쉬기와 이어 하기, 처리 서비스와 알림 | common, audio, database, inference, ui |
| `:core:modelmanager` | 고정한 모델 목록, 내려받기와 파일 설치, 확인과 복구, 확인된 모델의 경로 | common |
| `:core:importer` | 다른 앱의 소리와 영상을 풀어 녹음으로 들이기, 가져오기 서비스와 알림, 공유 메뉴의 입구 | common, audio, database, ui |
| `:core:export` | 전사 결과를 TXT, SRT, VTT, JSON, Markdown 글로 만드는 순수 함수. 자기 입력 모델만 안다. 순수 JVM | 없음 |
| `:core:ui` | 색, 파형 그리기, 공용 대화상자와 단추, 아이콘, 앱이 보이는지, 오래 걸리는 서비스의 종류와 하루 한도(`ForegroundWork`) | common |
| `:feature:recording` | 녹음 서비스, 알림, 복구, 녹음 화면 | common, audio, database, ui |
| `:feature:home` | 목록, 폴더, 찾기, 파일 가져오기 단추와 가져오는 파일의 칸 | common, audio, database, importer, inference, ui |
| `:feature:transcript` | 재생 서비스, 녹음 하나의 화면(처리 상태, 전사 보기와 고치기), 용어 사전 화면 | common, audio, database, inference, processing, ui |
| `:feature:export` | 내보내기 화면, 고른 자리에 저장하기(화면을 떠나도 끝까지)와 공유하기 | common, database, export, importer, ui |
| `:feature:settings` | 소리 처리와 전사 장치 설정, 모델 관리 화면과 첫 실행 안내, 설치를 돌리는 시스템 작업과 알림, 앱 정보 | common, audio, inference, modelmanager, processing, ui |

feature 끼리는 서로 모릅니다. 녹음 상태가 필요하면 `:core:audio` 의 `Recorder` 만 봅니다.
빌드 규칙은 `build-logic/` 의 플러그인(`malgyeol.android.*`, `malgyeol.kotlin.library`, `malgyeol.compose`, `malgyeol.hilt`)에 모아 두어 모듈의 빌드 파일은 이름과 의존만 적습니다.

`native/` 에는 C++ 엔진 셋(`asr`, `diar`, `align`)과, 그것을 앱용으로 묶는 `native/CMakeLists.txt` 와 `native/jni` 가 있습니다.

SPEC 12 의 `inference:*` 는 `:core:engine` 하나입니다. 두 엔진이 ggml 한 벌을 나눠 써야 해서 라이브러리가 하나이기 때문입니다. `domain:*`, `benchmark` 는 아직 없습니다.

## 녹음

### 파일

녹음 하나가 폴더 하나입니다. `files/recordings/<id>/audio.wav` 가 원본이고, `waveform.bin` 은 지워도 다시 만들 수 있는 캐시입니다.

- 16비트 모노 PCM WAV. 48kHz 를 먼저 쓰고 안 되면 44.1, 16kHz 순서로 내려갑니다. 실제 값은 DB 에 남습니다.
- 머리는 80바이트이고 처음부터 `JUNK` 자리를 비워 둡니다. 4GB 를 넘으면 그 자리를 `ds64` 로 바꿔 RF64 가 됩니다. 소리를 옮겨 쓰지 않습니다.
- 녹음하는 동안 머리의 길이는 믿지 않습니다. 길이는 언제나 **파일 크기**에서 구합니다. 정상 종료와 복구가 같은 함수(`sealWav`)로 머리를 채웁니다.

압축 형식 대신 PCM 을 고른 까닭: 어디서 끊겨도 앞부분이 그대로 읽히고, 전사 엔진에 손실 없이 넣을 수 있습니다. 값은 한 시간에 약 346MB 입니다.

### 흐름

```
AudioRecord ─읽기 스레드─▶ 블록 풀(10초) ─쓰기 스레드─▶ audio.wav
                                              ├▶ 입력 레벨, 파형 (화면)
                                              └▶ 2초마다 fsync, 남은 공간 확인
```

- 읽기와 쓰기를 나눈 까닭은 저장소가 잠깐 멈춰도 마이크에서 읽는 일을 멈추지 않기 위해서입니다. AudioRecord 자체 버퍼 4초와 블록 풀 10초가 버팁니다.
- **시간축은 디스크에 쓴 표본 수**입니다. 북마크, 메모, 빈 곳이 모두 이 시간을 씁니다. 재생 위치와 어긋날 수 없습니다.
- 소리가 비는 일은 모두 `recording_gaps` 에 까닭과 함께 남습니다: 일시정지, 통화 등으로 시스템이 막음, 장치를 잃음, 버퍼 넘침. AudioRecord 는 넘침을 알려 주지 않으므로 `DropDetector` 가 시계와 표본 수를 견줍니다.
- 통화나 다른 앱이 마이크를 가져가면 시스템이 무음을 줍니다. 그동안은 쓰지 않고 「끼어들기」로 표시했다가 돌아오면 저절로 잇습니다.
- 녹음은 microphone 형식의 포그라운드 서비스에 삽니다. 화면, 알림, 목록은 모두 `Recorder` 하나를 봅니다.
- 노이즈 제거와 자동 음량은 기본으로 끕니다. 입력은 `VOICE_RECOGNITION` 이고, 기기가 제공하는 NS, AGC, AEC 를 명시적으로 끈 뒤 실제 결과를 `capture_profile` 에 적습니다. 설정에서 켤 수 있습니다.

### 저장 공간

비상 여유 64MB 는 끝까지 쓰지 않습니다. 머리와 DB 를 마무리할 자리입니다. 60초를 담지 못하면 시작하지 않고, 10분이 안 남으면 알리고, 여유에 닿으면 저장하고 멈춥니다.

### 죽었을 때

1. DB 행을 `RECORDING` 상태로 먼저 넣고, 파일을 만들고, 마이크를 엽니다. 행에는 이번 프로세스의 표식(`capture_session`)이 있습니다.
2. 다음에 앱이 뜨면 `RecordingRecovery` 가 다른 표식이 남긴 `RECORDING` 행과, 행 없이 파일만 있는 녹음을 찾습니다.
3. 남은 바이트를 표본 경계에 맞추고 머리를 채운 뒤 `SAVED` 로 바꿉니다. 한 표본도 없고 북마크도 없으면 지웁니다.

앱만 죽으면 이미 쓴 것은 모두 남습니다. 전원이 끊기면 마지막 fsync 뒤 최대 2초쯤을 잃을 수 있습니다(설계값, 실기기 미검증).

지울 때는 폴더 이름을 `<id>.deleted` 로 바꾸고, 행을 지우고, 파일을 지웁니다. 중간에 죽어도 지운 녹음이 되살아나지 않습니다.

## 가져오기

```
공유 메뉴 ─▶ ShareReceiverActivity ─┐
파일 고르기(SAF) ─▶ 홈 ─────────────┴▶ ImportService ─▶ ImportQueue ─▶ RecordingImporter
                                                                    │ MediaExtractor, MediaCodec
     files/imports/<실행>/<id>/audio.wav  ◀─ 모노로 섞고 빈 시간 채우기 ─┘
                     └─ 다 되면 폴더째 옮김 ─▶ files/recordings/<id>/
```

- 가져온 소리는 **이 앱의 녹음과 같은 꼴**(16비트 모노 WAV)이 됩니다. 재생, 처리, 지우기가 녹음과 가져온 것을 가리지 않습니다. 표본율은 원래 것을 지키고, 48kHz 를 넘을 때만 48kHz 로 낮춥니다. 다채널은 ITU 계수로 섞고 저음 채널은 뺍니다.
- 몇만 표본씩 풀어 바로 파일에 씁니다. 한 시간짜리도 메모리에 다 올리지 않습니다.
- 한 번에 하나씩 합니다. 줄은 메모리에만 있습니다. 다른 앱이 건넨 읽기 권한은 앱이 죽으면 사라져서 이어 할 수 없기 때문입니다. 대신 끝내지 못한 파일의 이름을 다음 실행 때 알립니다.
- 읽기 권한은 받은 화면의 수명과 같습니다. 그 화면은 바로 닫히므로 `ClipData` 로 서비스에 다시 넘깁니다. 권한이 없는 주소를 넘기려 하면 시스템이 예외를 던지므로, 그 파일만 못 읽는 것으로 끝나게 하나씩 나눠 보냅니다.
- 가져오기와 처리의 서비스는 `StartRequests` 로 끝낼 때를 정합니다. 받은 시작 요청을 모두 처리했을 때만 멈추고, 그 사이 새 요청이 오면 시스템이 멈추기를 거절하므로 그 요청이 `onStartCommand` 에 닿을 때까지 **기다렸다가** 다시 합니다. 처음에는 기다리지 않고 되물어서, 바쁜 기기에서 메인 스레드를 놓지 않아 앱이 응답 없음으로 죽었습니다.
- 서비스 종류는 Android 15 부터 `mediaProcessing`, 14 에서는 `dataSync` 입니다(14 에는 앞의 것이 없습니다).

### 원본도 둘지

받은 파일이 해독한 WAV 의 **절반 이하일 때만** 같은 폴더에 `original.<확장자>` 로 그대로 둡니다. 한 시간 기준으로 WAV 는 346MB(48kHz), 128kbps M4A 는 58MB, 256kbps 는 115MB 입니다. 휴대폰 녹음은 원본을 함께 두어도 1.2~1.3배이고, 내보낼 때 받은 그대로(스테레오, 원래 압축) 돌려줄 수 있습니다. 영상과 무손실 파일은 몇 배로 커지는데 말소리로는 WAV 보다 나을 것이 없어 두지 않습니다. 원본을 둘 공간이 모자라면 WAV 만 두고 가져오기는 성공입니다.

공간은 쓰면서 셉니다. 풀린 크기를 미리 알 수 없어서입니다(파일에 적힌 길이가 틀리기도 합니다). 녹음할 자리로 512MB 를 남기고, 거기에 닿으면 멈추고 치웁니다.

### 시간축

전사 시각이 원본 파일의 시각과 같아야 그 영상의 자막으로 쓸 수 있습니다.

- 영상에서 소리가 늦게 시작하거나 도중에 끊긴 곳은 무음으로 채웁니다(`Timeline`). 바로 앞 조각에서 뛰었고 처음부터 센 자리로도 모자랄 때만 빈 곳으로 봅니다. 한쪽만 보면 OGG 나 시계가 느린 기기의 파일에서 말 사이에 무음이 낍니다. 한 번에 채우는 무음은 한 시간까지입니다. 시각이 엉터리로 적힌 작은 파일이 저장공간을 다 채우지 못하게 합니다.
- 파일에 적힌 길이는 믿지 않습니다. 소리가 끝날 때까지 풉니다. 적힌 것보다 길이의 1%(최소 2초, 최대 10초) 넘게 짧거나, 건네던 앱이 도중에 끊었으면(파이프가 오류로 닫히거나 알려 준 크기보다 적게 옴) 잘린 파일로 봅니다. 화면과 알림에 알리고, 못 보고 지나가도 남도록 녹음에 `SOURCE_CUT` 빈 곳을 적습니다. 길이가 틀리면 추출기가 셈한 끝 무음(`encoder-padding`)도 틀려 소리가 통째로 밀리므로(확인한 예에서 192ms) 있을 수 없는 값은 버립니다.
- 해독기의 입력 버퍼보다 큰 조각은 G.711 에서 나옵니다. 나눠 넣습니다.

### 죽었을 때

`files/imports/` 아래의 것은 아직 녹음이 아닙니다. 폴더 이름이 이번 실행의 표식이라, 다음에 켤 때 다른 표식의 폴더를 모두 지웁니다. 다 풀린 뒤에 행을 넣고, 폴더를 옮기고, 행을 `SAVED` 로 바꿉니다. 그 사이에 죽으면 녹음의 복구가 이어서 마무리합니다.

## 내보내기

`:core:export` 는 `ExportDocument` 를 받아 글을 돌려주는 순수 함수 `render` 하나입니다. DB 를 모릅니다. 파일로 쓰고 공유하는 일은 `:feature:export` 의 `ExportWriter` 가 합니다.

- 화자가 불확실하면 **모든 형식**에서 그렇다고 적습니다. 발화의 화자가 맞아도 몇 단어가 불확실하면 「일부 불확실」로 가릅니다. 나누지 않은 녹음에는 화자 자리를 만들지 않습니다.
- 자막은 한 줄 40칸(한글은 두 칸), 두 줄, 7초를 넘지 않게 단어 시각에서 끊습니다. SRT 는 겹치는 자막을 다루지 못하는 재생기가 많아 차례로 세우고, VTT 는 함께 말한 시각을 그대로 둡니다. SRT 는 CRLF 와 쉼표, VTT 는 LF 와 점을 쓰고 `&`, `<`, `>` 를 바꿔 적습니다.
- 문서 하나에는 한 판만 담습니다. 고친 글을 고르면 고친 글과 화자, 나눈 줄이 나가고 지운 줄은 모든 형식에서 빠집니다. 원문을 고르면 글과 화자와 줄이 모두 고치기 전 것이고, 지운 줄도 있습니다. 화자에게 붙인 이름은 두 판에 다 쓰입니다. 두 판이 같으면 고르는 칸을 보이지 않습니다.
- 글의 시각은 결과 화면과 같은 토막(`TranscriptLine.spans`)에서 옵니다. 새로 쓴 말의 시각은 지어내지 않습니다. 자막에서 시각을 모르는 말은 앞말의 자막에 붙고(줄의 첫머리면 뒷말에), 바꿔 쓴 덩어리는 나누지 않고 덩어리의 시각을 통째로 씁니다. 시각을 아는 토막이 하나도 없는 줄은 줄의 처음과 끝을 씁니다. 그래서 길게 고쳐 쓴 말은 두 줄이나 7초를 넘을 수 있습니다.
- JSON 은 `format_version` 2 입니다. 단어(`words`) 대신 토막(`spans`)을 담고, 시각을 모르는 토막에는 `start_ms` 와 `end_ms` 가 없습니다. 바꿔 쓰거나 끼워 넣은 토막에는 `is_edited` 가 붙습니다.
- 소리는 받은 원본이 있으면 그것을, 없으면 WAV 를 내보냅니다.
- 나가는 길은 사용자가 고른 자리(`CREATE_DOCUMENT`)와 공유 창 둘뿐입니다. 공유하는 소리는 복사하지 않고 읽기 권한만 줍니다. 공유하는 글은 `cache/exports/` 에 만들고, 받는 앱이 다 읽었는지 알 길이 없어 한 시간이 지난 것을 다음에 공유하거나 앱을 켤 때 지웁니다.
- 저장은 화면이 아니라 앱의 수명에서 돕니다(`ExportSaver`). 쓰기 전에 파일 이름을 적어 두고 끝나면 지웁니다. 다음에 켰을 때 남아 있으면 그 파일은 잘렸을 수 있다고 알립니다.
- 전사 결과는 `StoredTranscripts` 가 DB 의 것을 옮겨 담습니다. 전사가 끝까지 가지 않은 녹음은 소리만 고를 수 있습니다. 앞부분만 있는 글을 전체처럼 내보내지 않기 위해서입니다. 전사하지 못한 구간은 빠뜨리지 않고 그렇다고 적습니다.

## DB

Room 3 에 SQLite 를 앱에 넣어(`BundledSQLiteDriver`) 씁니다. 기기마다 다른 SQLite 를 만나지 않고, PC 시험도 같은 SQLite 로 돕니다. 스키마는 `core/database/schemas/` 에 커밋합니다. 지금 버전은 2 입니다.

| 표 | 담는 것 |
|---|---|
| `folders` | 폴더 |
| `recordings` | 녹음. 상태, 길이, 입력 조건 |
| `markers` | 북마크와 메모 |
| `recording_gaps` | 녹음이 빈 곳과 까닭 |
| `processing_runs` | 처리 단계 하나. 녹음마다 전사와 화자 분리 두 행. 대기열이자 진행 상태이고, 이어서 할 표본 자리, 요청한 장치와 **끝난 뒤에 안 실제 장치**, 모델과 설정, 쉬는 까닭, 실패 종류를 담습니다 |
| `engine_states` | 화자 분리 엔진만 아는 상태(약 2MB). 끝나면 지웁니다 |
| `transcript_pieces` | 전사 엔진이 받아 적은 구간. 모델이 낸 글, 전사하지 못한 구간인지(`is_failed`). 이어 붙이면 소리를 빈틈없이 덮습니다 |
| `words` | **모델이 낸 그대로의 단어**와 시각. 고치지 않습니다. 시각을 못 맞춘 구간은 단어가 없고 글은 `transcript_pieces` 에 남습니다 |
| `speaker_activity` | 화자 분리 모델의 프레임별 확률 원본 |
| `speakers` | 녹음 안의 화자. 이름, 합치기. 모델이 찾지 못해 사람이 만든 화자는 `slot` 이 비어 있습니다 |
| `word_speakers` | 단어마다 정한 화자, 확신 정도, 불확실, 겹침, 함께 말한 사람 |
| `utterances` | 화면에 보이는 발화. `speaker_id` 는 배정기가 정한 화자이고 고치지 않습니다. 모르면 비워 둡니다. **사람이 고친 것은 `edited_text`, `edited_speaker_id` 에만** 있습니다. 나눈 줄은 `split_from` 이 원래 줄을 가리키는 새 행이고, 원래 줄은 그대로 남습니다 |
| `edits` | 고치기 한 번. 종류와 시각, 되돌렸는지 |
| `utterance_edits`, `speaker_edits` | 그 고치기가 바꾼 줄과 화자마다 앞뒤 값 |
| `dictionary_terms`, `dictionary_aliases` | 용어 사전. 바른 말과, 그 말로 바꿀 적힌 말. 모든 녹음에 쓰거나 폴더 하나에만 씁니다 |

원문은 `words` 와 `transcript_pieces` 에서 만들고 따로 저장하지 않습니다. 그래서 원본과 교정본이 섞일 수 없습니다.

버전 1 에서 올라올 때는 표를 다시 만들어 옮겨 담고, 자료를 지우는 이동(`fallbackToDestructiveMigration`)은 쓰지 않습니다. 이동 코드가 없는 버전을 만나면 지우지 않고 열기에 실패합니다.

## 전사 고치기

읽는 길은 `TranscriptRepository.observe(녹음, TranscriptVersion)` 하나입니다. 화면도 내보내기도 이것을 씁니다. `ORIGINAL` 은 고친 글과 화자, 나눈 줄, 합친 화자를 모두 빼고, 사용자가 붙인 화자 이름만 남깁니다. 고치는 길은 `TranscriptEditor` 하나이고, 고치기마다 바뀐 칸의 앞뒤 값을 같은 트랜잭션에서 적습니다.

### 고친 글의 시각

단어 시각은 엔진이 잰 것만 씁니다. 고친 뒤에 새로 셈하지 않습니다(`TranscriptLine.spans`).

| 고친 곳 | 시각 |
|---|---|
| 그대로 남은 단어 | 엔진이 잰 그대로 |
| 바꾼 단어들 | 한 덩어리로 묶어, 바뀌기 전 단어들의 처음부터 끝까지. 덩어리 안을 나누지 않습니다 |
| 끼워 넣은 말 | 없음. 강조하지 않고, 누르면 바로 앞 말의 자리부터 듣습니다 |
| 시각을 맞추지 못한 구간 | 줄의 처음과 끝만 |

줄을 나눌 때도 단어 사이에서만 나눕니다. 바꾼 덩어리 한가운데나, 나눌 자리의 시각을 모르는 곳에서는 나눌 수 없다고 알립니다.

### 화자

- 번호(「화자 2」)는 `speakers` 의 차례입니다. 다른 화자를 합치거나 떼도 바뀌지 않습니다.
- 합치기는 `merged_into` 만 채웁니다. 단어와 줄의 화자는 그대로라 언제든 뗄 수 있습니다. 합친 두 사람이 함께 말한 자리는 겹친 말로 보이지 않습니다.
- 나누기는 고른 줄을 새 화자에게 옮기는 것입니다. 소리를 다시 듣고 가르지 않습니다.
- 사람이 줄의 화자를 정하면 그 줄은 확정으로 봅니다. 모델이 정한 것은 근거가 약하면 「추정」으로, 없으면 「화자 모름」으로 보입니다.

### 되돌리기

고치기마다 따로 되돌릴 수 있고 순서를 지키지 않아도 됩니다. **그 고치기가 바꾼 칸이 아직 그 값일 때만** 앞의 값으로 돌립니다. 뒤에 다시 고친 칸은 건드리지 않고, 일부만 되돌렸으면 그렇다고 알립니다. 되돌린 기록도 지우지 않고 표시만 합니다.

### 용어 사전

- 받아 적은 **뒤에** 교정본의 글만 바꿉니다. 엔진은 단어 목록을 받지 못하므로 받아 적는 정확도에는 영향이 없고, 화면에도 그렇게 적었습니다.
- 저절로 바꾸지 않습니다. 바꿀 곳을 앞뒤 글과 함께 보여 주고 사용자가 고른 곳만 바꿉니다. 바꾼 것은 기록에 「용어 사전」으로 남고 한꺼번에 되돌릴 수 있습니다.
- 단어의 처음에서만 찾고 뒤에는 조사만 허락합니다. 뒤에 다른 글자가 붙은 곳은 보여 주되 골라 두지 않습니다.
- CSV 와 JSON 으로 주고받습니다.

### 긴 결과를 그리는 법

- 화면에 줄 것은 `TranscriptPage` 로 미리 셈합니다. 이 셈과 찾기는 화면 스레드에서 하지 않습니다.
- 한 사람이 오래 말한 줄은 단어 40~80개마다 목록의 칸을 나눕니다. 줄 하나가 화면 수십 장 길이여도 보이는 만큼만 그립니다.
- 재생 자리는 전사와 다른 흐름으로 오고, 바뀌면 강조하는 칸의 그리기만 다시 합니다.
- 재생을 따라 스크롤하다가 사용자가 직접 밀면 멈추고, 「지금 듣는 곳으로」를 누르면 다시 따라갑니다.

## 처리

녹음 하나를 처리하는 순서는 `RecordingProcessor` 한 곳에 있습니다.

```
audio.wav ─표본율 변환─▶ speech16k.wav ─┬▶ 전사(조각마다 저장) ─▶ 모델 내림
 (48kHz)                (임시, 16kHz)   └▶ 화자 분리(조각마다 저장) ─▶ 모델 내림 ─▶ 화자 배정 ─▶ 저장, 임시 파일 지움
```

- **상태는 DB 에만 있습니다.** 처리기는 줄 선 첫 단계를 꺼내 돌릴 뿐입니다. 취소는 행을 `CANCELLED` 로 바꾸는 것이고, 처리기가 그 행을 보다가 엔진을 멈춥니다. 앱이 죽으면 다음에 앱을 열 때 `RUNNING` 으로 남은 행을 다시 줄 세웁니다. 한 조각도 못 끝내고 세 번 죽으면 저절로 잇지 않고 사용자에게 맡깁니다.
- 조각의 결과와 다음 자리는 **한 트랜잭션**에 들어갑니다. 어디서 죽어도 결과가 겹치거나 빠지지 않습니다.
- 이어서 하려면 모델 파일의 SHA-256, 정밀도, 런타임, 설정이 앞부분과 같아야 합니다. 다르면 섞어 붙이지 않고 처음부터 다시 합니다.
- 조각 사이에서 Thermal Status 가 3(SEVERE) 이상이거나 녹음 중이면 쉬었다 잇습니다. 엔진은 저장이 끝났다는 답을 받아야 다음 조각을 시작하므로, 쉬는 동안 연산하지 않습니다.
- 시각을 못 맞춘 글은 화자를 붙일 근거가 없습니다. 지어내지 않고 「화자 모름」으로 남깁니다.
- 모델이 같은 말을 되풀이하다 한도에 걸리면 전사 엔진이 그 조각을 토막으로 나눠 다시 풉니다. 토막마다 한 구간으로 저장하고, 끝내 못 푼 토막은 「전사하지 못했어요」로 자리를 남깁니다. 되풀이된 글은 저장하지 않습니다. 이어서 할 자리는 토막이 아니라 조각의 끝입니다.

### 표본율 변환

`Resampler` 는 Kaiser 창 sinc 다위상 필터입니다(통과대역 7.3kHz, 저지대역 8kHz 부터 100dB). 지연이 없어 0번 표본이 녹음의 0초이고, 넣는 조각의 크기가 달라도 결과가 같습니다. 원본을 몇만 표본씩 읽어 바로 파일에 쓰므로 녹음 길이와 메모리가 상관없습니다. 임시 파일은 한 시간에 약 230MB 이고, 만들기 전에 남은 공간을 봅니다.

### 추론 프로세스

모델은 `:engine` 프로세스에서만 엽니다. 메모리가 모자라 그 프로세스가 죽어도 녹음, 화면, DB 는 본체에 있어 그대로입니다. 본체는 시스템이 적어 둔 종료 까닭을 읽어 메모리 탓인지 가려 `error_code` 에 적고, 저장된 자리부터 이어서 할 수 있게 합니다.

- 두 프로세스는 AIDL 로 말합니다. 결과를 넘기는 콜백이 동기라서, 본체가 저장하고 답해야 엔진이 다음 조각으로 갑니다. 화자 분리 상태처럼 큰 것은 `SharedMemory` 로 넘깁니다.
- 모델은 모으는 동안만 메모리에 있습니다. 앞 엔진이 내려간 것을 확인한 뒤에 다음 엔진을 엽니다.
- `Placement` 는 전사가 끝난 뒤 `mg_asr_stats` 에서 읽은 실제 장치입니다. 요청한 장치를 대신 적지 않습니다. 화자 분리 엔진에는 CPU 말고 길이 없습니다.

`libmalgyeol_engine.so`(전사, 화자 분리, ggml 한 벌)는 추론 프로세스에서만, `libmalgyeol_attribution.so`(화자 배정)는 본체에서 엽니다. 둘 다 `JNI_OnLoad` 하나만 내보내고 16KB 로 정렬합니다.

### 처리 서비스

`ProcessingService` 의 종류는 `mediaProcessing` 입니다. 소리 파일을 다른 꼴로 바꾸는 오래 걸리는 일에 쓰라고 만든 종류이고, 24시간에 6시간까지 돌며, 앱을 앞에 띄우면 다시 채워집니다([서비스 종류](https://developer.android.com/develop/background-work/services/fgs/service-types), [시간 제한](https://developer.android.com/develop/background-work/services/fgs/timeout), 2026-12-29 확인). 다 쓰면 저장한 자리에서 멈추고 알립니다. 이 종류가 없던 Android 14 에서는 `dataSync` 로 돕니다.
`ServiceCompat.startForeground` 는 쓰지 않습니다. Android 14 에 있던 종류만 넘기고 `mediaProcessing` 을 지워, 시스템이 「종류 없음」으로 보고 앱을 죽입니다(에뮬레이터 API 37 에서 확인).

### 모델과 장치 고르기

처리기는 `VerifiedModels` 가 내준 파일만 엽니다. 구현은 `:app` 의 `InstalledVerifiedModels` 이고 아래 「모델」의 `InstalledModels` 를 그대로 옮깁니다. 처리기와 모델 관리는 서로 모릅니다. 엔진이 열지 못하면 `reportUnusable` 이 `verify` 를 불러 파일을 다시 확인하게 합니다. 쓸 모델은 `available` 의 맨 앞 하나이고, 열기에 실패했다고 다른 모델로 이어 하지 않습니다.

전사 장치는 설정 > 전사와 화자 분리 > 연산 장치(`ProcessingSettings`)로 고릅니다. 기본은 CPU 이고 스레드는 6개(코어가 더 적으면 코어 수)입니다. S24 Ultra 에서 잰 결과입니다([ACCURACY_REPORT.md](docs/ACCURACY_REPORT.md) 「S24 Ultra 실측」). GPU 는 보이지만 고를 수 없습니다. F16 은 메모리 때문에 버티지 못했고, Q8_0 의 Vulkan 은 CPU 보다 느려 엔진이 막아 두었습니다. GPU 에서 쓸 모델이 생기면 `USABLE_TRANSCRIPTION_DEVICES` 에 더합니다. 엔진이 장치를 거절하면 실패로 보여 주고 CPU 로 몰래 바꾸지 않습니다. 하던 전사는 설정을 바꿔도 시작한 장치에서 마칩니다. 화자 분리는 CPU 뿐입니다.

## 모델

쓰는 법, 파일과 해시는 [docs/MODEL_SETUP.md](docs/MODEL_SETUP.md) 에 있습니다. 여기는 구조와 까닭만 적습니다.

```kotlin
interface InstalledModels {
    fun available(task: ModelTask): Flow<List<InstalledModel>>   // 기본 모델이 맨 앞
    suspend fun find(id: ModelId): InstalledModel?               // 열기 직전에 부른다
    fun verify(id: ModelId)                                      // 엔진이 열지 못했을 때
}
```

`InstalledModel` 은 이 모듈만 만들 수 있고, 전체 SHA-256 을 확인하고 증서를 쓴 뒤에만 만듭니다. 확인하지 않은 파일의 경로는 형(type)으로도 밖에 나가지 않습니다.

```
ByteSource ─ HttpByteSource ─────┐
           ─ FileByteSource ─────┤ (.nemo 면 RebuiltByteSource 로 감쌈)
                                 ▼
ModelInstaller: 빠진 블록 읽기 → 블록 해시 → .part 에 쓰기 → 다시 읽어 전체 SHA-256 → 증서
                                 ▲
ModelManager.run ◀─ ModelInstallService(JobService) ◀─ InstallJobs ◀─ ModelManager.download / installFiles
```

- 네트워크와 고른 파일이 같은 길을 지납니다. 다른 것은 `ByteSource` 뿐이라 이어받기, 복구, 확인이 한 벌입니다.
- 화자 분리 모델은 공식 `.nemo` 의 바이트를 옮겨 만듭니다. `RebuiltByteSource` 가 결과 파일의 아무 구간이나 내줄 수 있어, 깨진 블록 하나만 다시 만드는 일도 같은 길로 됩니다.
- 디스크와 시스템의 작업 목록이 상태의 원본입니다. 앱이 다시 뜨면 `ModelManager` 가 그 둘만 보고 상태를 되살립니다.
- 설치는 JobScheduler 에 맡깁니다. 내려받기는 사용자 시작 데이터 전송, 파일 설치는 빠른 작업입니다. WorkManager 는 offline 판에도 `ACCESS_NETWORK_STATE` 등을 끼워 넣어 쓰지 않았습니다.
- 모델 저장소의 주소(`ModelOrigin`)는 앱 모듈이 줍니다. debug 만 시험 서버로 바꿀 수 있고, 그 코드는 릴리스에 들어가지 않습니다.
- 기본 전사 모델은 `DEFAULT_TRANSCRIPTION_MODEL` 한 줄이고 Q8_0 입니다. 이 폰에서 돌릴 길이 없는 F16 은 `ModelId.isUsable` 이 거짓이라, 화면은 까닭과 지울 길만 보여 주고 `available` 은 내주지 않습니다.

## 개인정보

- `offline` 판의 합쳐진 manifest 에 `INTERNET` 이 없음을 `MergedManifestTest` 가 확인합니다. 이 시험은 허용한 권한 목록과 통째로 견주므로, 라이브러리가 새 권한을 끼워 넣어도 걸립니다.
- `online` 판이 스스로 나가는 곳은 모델 저장소(Hugging Face) 하나이고, 사용자가 내려받기를 눌렀을 때만입니다. 파일 주소와 받을 자리만 보내고, 기기 이름이 든 기본 User-Agent 는 보내지 않습니다.
- 자동 백업과 기기 옮기기에서 앱 자료를 모두 뺍니다.
- 녹음은 이 앱의 녹음 단추를 눌러야만 시작됩니다. 단추가 만드는 한 번짜리 `RecordingRequests` 가 없으면 녹음 화면은 그냥 닫힙니다. 다른 앱이 화면 주소를 담아 여는 것은 Navigation 2.10.2 도 걸러 주지만, 마이크를 켜는 일을 라이브러리의 판정에 맡기지 않습니다.
- 녹음하는 동안 다른 앱이 같은 소리를 함께 받지 못하게 `setPrivacySensitive(true)` 를 줍니다.
- 재생 세션에는 이 앱과 시스템만 붙을 수 있고, 밖에서는 녹음 id 만 받습니다. 파일 자리는 서비스 안에서만 풉니다.
- 녹음 내용, 제목, 메모, 파일 이름을 로그에 적지 않습니다. 예외의 메시지에는 경로와 파일 이름이 들어 있을 수 있어 `withoutMessage()`(종류와 자리만)로 적습니다. `Log` 에 예외를 그대로 넘기거나, `println`, `printStackTrace` 를 쓰거나, 네이티브 코드가 글을 로그로 보내면 `LogRulesTest` 가 빌드를 멈춥니다.

## 도구 버전

2026-12-29 에 Google Maven 과 Maven Central 의 메타데이터, 공식 문서로 확인한 안정판입니다. 전체는 `gradle/libs.versions.toml` 에 있습니다.

| 도구 | 판 | 확인한 곳 |
|---|---|---|
| Gradle | 9.9.4 (SHA-256 고정) | services.gradle.org |
| Android Gradle Plugin | 9.5.3 | developer.android.com/build/releases/about-agp |
| Kotlin, KSP | 2.5.0, 2.3.16 | Maven Central |
| compileSdk, targetSdk, minSdk | 37.2, 37, 34 | Compose 가 37.1 이상을 요구 |
| Compose BOM | 2026.12.00 | Google Maven |
| Room | 3.0.3 | developer.android.com/jetpack/androidx/releases/room3 |
| Media3 | 1.11.2 | Google Maven |
| Hilt | 2.61 | Maven Central |

알아 둘 것:

- Hilt 2.61 은 Kotlin 2.5 메타데이터를 그대로는 읽지 못해 `HiltConventionPlugin` 이 `kotlin-metadata-jvm` 을 Kotlin 판에 맞춥니다. Hilt 가 따라오면 지웁니다.
- `org.gradle.vfs.watch=false` 입니다. 이 맥에서 파일 감시가 바뀐 소스를 놓쳐 낡은 결과가 나온 적이 있습니다.

## 시험

| 무엇 | 어디 |
|---|---|
| 끊긴 WAV 고치기, 4GB 넘는 파일, 머리가 깨진 파일 | `core/audio` `WavRepairTest` |
| 표본이 빠지거나 겹치지 않음, 일시정지, 끼어들기, 장치 유실, 공간 부족 | `core/audio` `CaptureEngineTest` |
| 표와 관계, 지우기 | `core/database` `DatabaseTest` |
| 버전 1 의 자료가 그대로 올라옴, 올라온 표와 새로 만든 표가 같음 | `core/database` `MigrationTest` |
| 고치기, 화자 합치기와 나누기, 되돌리기, 원문이 그대로임 | `core/database` `TranscriptEditorTest` |
| 고친 글의 시각, 줄 나누기 | `core/database` `LineSpansTest` |
| 용어 찾기와 조사, 사전 주고받기 | `core/common` `TermRulesTest`, `core/database` `DictionaryTest` |
| 재생 자리 찾기, 검색, 칸 나누기, 단어 3만 개 | `feature/transcript` `TranscriptPageTest` |
| 화자 색의 대비(밝은 화면, 어두운 화면) | `core/ui` `SpeakerColorsTest` |
| 이어서 하기 트랜잭션, 대기열, 원본과 교정본 분리, 화자 표시 | `core/database` `ProcessingRepositoryTest` |
| 표본율 변환을 soxr 및 이론값과 견주기, 조각 크기 무관 | `core/audio` `ResamplerTest` |
| 어느 조각에서 죽어도 결과가 같음, 취소, 발열, 모델이 바뀔 때 | `core/processing` `RecordingProcessorTest` |
| 네이티브 오류 코드와 종료 까닭을 실패 종류로 옮기기 | `core/engine` `FailureCodesTest` |
| 죽은 녹음 찾기와 등록 | `feature/recording` `RecordingRecoveryTest` |
| 끊김, 뒤집힌 비트, 다른 크기, 공간 부족, 쓰지 못하는 저장소, 앱이 죽음, 손상 복구, 업데이트, 파일 설치 | `core/modelmanager` `DownloadTest`, `LocalInstallTest` |
| 모델 목록이 고정한 revision, 해시와 같음. `.nemo` 에서 만든 GGUF 가 PC 의 것과 같음 | `core/modelmanager` `CatalogTest` |
| 채널 섞기, 표본 형식, 빈 시간 채우기, 못 믿을 길이 | `core/importer` `DecodeRulesTest` |
| 모르는 물건이 담긴 공유, 꼬리표를 뺀 소리의 크기, 잘렸는지의 판정 | `core/importer` `HostileInputTest` |
| 원본 보관 규칙, 제목과 확장자, 시각. 줄의 차례, 취소, 실패, 죽은 뒤 치우기 | `core/importer` `ImportRulesTest`, `ImportQueueTest` |
| 형식마다 기준 출력과 한 글자도 다르지 않음(`UPDATE_GOLDEN=1` 로 다시 만듦) | `core/export` `GoldenTest` |
| 자막의 줄 길이, 겹침, 1시간 넘는 시각, 특수 문자, 불확실한 화자 | `core/export` `SubtitleTest`, `SpeakerTest`, `MarkdownTest` |
| 공유 주소의 권한, 임시 파일 치우기, 쓰지 못할 때, 쓰다가 앱이 꺼졌을 때 | `feature/export` `ExportWriterTest`, `ExportSaverTest` |
| 두 판을 섞지 않음, 지운 줄 빼기, 화면의 토막을 그대로 옮기기 | `feature/export` `StoredTranscriptsTest` |
| 결과 화면에서 고치기와 되돌리기, 화자 이름과 합치기와 나누기, 용어 사전, 찾기, 낱말 눌러 듣기, 고친 뒤 내보낸 내용, 버전 1 의 DB 올리기 | `app/e2e` `TranscriptFlowTest` (`verify_device.sh --transcript`, 에뮬레이터) |
| 형식 34개를 공유로 넣고 길이와 소리의 자리를 ffmpeg 과 견주기, 한 시간짜리의 시간과 메모리, 망가뜨린 파일 | `scripts/android/verify_import.py` (에뮬레이터) |
| 여러 파일 공유, 파일 고르기, 취소, 강제 종료, 공간 부족, 권한 없는 파일, 끊긴 파일, 녹음 중에 온 파일 | `app/e2e` `ImportFlowTest` (`verify_import.py --flow`) |
| 로그에 예외 메시지나 글을 넘기는 코드가 없음 | `app` `LogRulesTest` |
| 서비스가 요청을 빠뜨리지 않고 헛돌지 않게 끝남 | `core/common` `StartRequestsTest` |
| 두 판의 권한, 백업 규칙, 밖에 열어 둔 화면 | `app` `MergedManifestTest` |
| 시스템에 맡긴 작업이 앱보다 오래 남을 때(다시 뜸, 다른 판으로 바뀜), 상태마다 보일 단추 | `feature/settings` `ModelInstallJobsTest`, `ModelActionsTest` |
| 진짜 화자 분리 모델을 받고, 죽이고, 고장 내고, 지우기 | `app/e2e` `ModelInstallTest` (에뮬레이터와 시험 서버) |
| 녹음, 강제 종료, 복구, 재생, 알림 조작, 화면 끔, 다른 앱이 녹음 화면을 열 때 | `app/e2e` (기기나 에뮬레이터) |
| 실제 모델로 녹음 하나를 끝까지 처리해 PC 결과와 견주기, 죽이고 이어 하기 | `scripts/android/verify_pipeline.py` (에뮬레이터) |

e2e 시험은 앱을 죽여도 살아 있도록 별도 앱으로 돕니다. debug 앱과 릴리스(R8) 앱을 같은 시험으로 볼 수 있습니다(`-e targetPackage`).
전사가 끝난 녹음이 있어야 하는 시험은 엔진을 돌리지 않고 `TranscriptSeed.kt` 로 심습니다. 커밋해 둔 스키마로 그 버전의 DB 를 `run-as` 와 `sqlite3` 로 만들기 때문에, 앱에는 시험용 코드가 없고 debug 앱과 에뮬레이터에서만 됩니다.
바쁜 컴퓨터의 에뮬레이터는 마이크 표본을 실제 시간보다 적게 줍니다. 부하 평균 100~270 인 맥(12코어)에서 45.3초 동안 32.8초분만 왔습니다. 앱은 그중 44.4초를 `read()` 안에서 표본을 기다리며 보냈고, 모자란 시간은 `OVERRUN` 빈 곳으로 남겼습니다. 그래서 녹음 길이 시험은 실기기에서는 손실이 없는지를, 에뮬레이터에서는 모자란 만큼을 밝혔는지를 봅니다.
lint 는 릴리스 빌드와 한 명령에 넣지 않습니다. 생성 코드를 다시 쓰는 사이에 lint 가 읽어 실패한 적이 있습니다.

## 아직 확인하지 못한 것

| 무엇 | 상태 |
|---|---|
| 앱에서 실제 모델로 처리하기 | 에뮬레이터(Android 14, 17)의 Q8_0 CPU 만 확인. 실기기 미검증 |
| 앱에서 GPU(Vulkan) 전사 | 빌드만 확인, 실행 미검증 |
| 폰에서 걸리는 시간, 메모리, 발열 | 미검증 |
| 16KB 페이지 기기 | 정렬만 확인, 실행 미검증 |
| 실제 마이크로 녹음한 소리의 질, 기기가 NS·AGC 를 정말 끄는지 | 미검증 |
| Bluetooth 마이크 고르기, 도중에 연결이 끊길 때 | 단위 시험 통과, 실기기 미검증 |
| 전화가 올 때 끼어들기 | 단위 시험 통과, 실기기 미검증 |
| 몇 시간짜리 녹음, 4GB 를 넘는 녹음 | 파일 형식만 단위 시험 통과, 실기기 미검증 |
| 전원이 끊겼을 때 잃는 길이 | 미검증 |
| 긴 전사를 밀 때의 매끄러움, 실제 소리와 강조가 맞는지 | 에뮬레이터에서 화면 스레드 시간과 자리만 확인, 실기기 미검증 |
| 배터리 소모, One UI 의 배터리 최적화가 녹음을 끊는지 | 미검증 |
| Samsung 음성 녹음 앱의 공유 단추로 가져오기, 삼성 해독기로 풀기 | 같은 꼴의 파일로 에뮬레이터만 확인, 실기기 미검증 |
| 받는 앱(메신저, 자막 재생기)이 내보낸 파일을 여는지 | 미검증. 자막은 ffprobe 로만 읽어 봄 |
