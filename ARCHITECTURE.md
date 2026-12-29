# 구조

요구사항은 [docs/SPEC.md](docs/SPEC.md) 가 정본입니다. 이 문서는 지금 있는 것이 어떻게 생겼고 왜 그렇게 했는지, 다음 작업이 어디에 붙는지를 적습니다.

## 모듈

SPEC 12 의 이름을 따르되 내용이 있는 것만 만들었습니다.

| 모듈 | 하는 일 | 아는 것 |
|---|---|---|
| `:app` | 두 판, 서명, 화면 길 잇기, 앱 시작 때 복구 | 전부 |
| `:app:e2e` | 설치된 앱을 밖에서 눌러 보는 시험 | 없음(별도 프로세스) |
| `:core:common` | 녹음 파일의 자리, 시계 글, 코루틴 이름표. 순수 JVM | 없음 |
| `:core:audio` | WAV 읽기·쓰기·고치기, 녹음 엔진, 마이크 고르기, 파형, `Recorder` 인터페이스 | common |
| `:core:database` | Room 표, 저장소, 지우기 | common |
| `:core:inference` | 전사·화자 분리 엔진이 지킬 인터페이스. 순수 JVM | 없음 |
| `:core:modelmanager` | 고정한 모델 목록, 내려받기와 파일 설치, 확인과 복구, 확인된 모델의 경로 | common |
| `:core:ui` | 색, 파형 그리기, 공용 대화상자와 단추, 아이콘 | common |
| `:feature:recording` | 녹음 서비스, 알림, 복구, 녹음 화면 | common, audio, database, ui |
| `:feature:home` | 목록, 폴더, 찾기 | common, audio, database, inference, ui |
| `:feature:transcript` | 재생 서비스, 녹음 하나의 화면 | common, audio, database, inference, ui |
| `:feature:settings` | 소리 처리 설정, 모델 관리 화면과 첫 실행 안내, 설치를 돌리는 시스템 작업과 알림, 앱 정보 | common, audio, inference, modelmanager, ui |

feature 끼리는 서로 모릅니다. 녹음 상태가 필요하면 `:core:audio` 의 `Recorder` 만 봅니다.
빌드 규칙은 `build-logic/` 의 플러그인(`malgyeol.android.*`, `malgyeol.kotlin.library`, `malgyeol.compose`, `malgyeol.hilt`)에 모아 두어 모듈의 빌드 파일은 이름과 의존만 적습니다.

SPEC 12 에 있으나 아직 없는 모듈: `inference:*`, `domain:*`, `benchmark`. 해당 기능을 만들 때 넣습니다.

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

## DB

Room 3 에 SQLite 를 앱에 넣어(`BundledSQLiteDriver`) 씁니다. 기기마다 다른 SQLite 를 만나지 않고, PC 시험도 같은 SQLite 로 돕니다. 스키마는 `core/database/schemas/` 에 커밋합니다.

| 표 | 담는 것 |
|---|---|
| `folders` | 폴더 |
| `recordings` | 녹음. 상태, 길이, 입력 조건 |
| `markers` | 북마크와 메모 |
| `recording_gaps` | 녹음이 빈 곳과 까닭 |
| `processing_runs` | 처리 한 번. 전사와 화자 분리가 따로 한 행씩. 모델 revision, 정밀도, 실제로 돈 장치 |
| `processing_checkpoints` | 이어서 할 자리. 처리마다 하나 |
| `words` | **모델이 낸 그대로의 단어**. 시각, 시각의 출처, 신뢰도. 고치지 않습니다 |
| `speaker_activity` | 화자 분리 모델의 프레임별 확률 원본 |
| `speakers` | 녹음 안의 화자. 이름, 합치기 |
| `word_speakers` | 단어마다 화자별로 쌓인 확률 |
| `utterances` | 화면에 보이는 발화. **사람이 고친 글은 여기에만** 있습니다. 화자가 불확실하면 비워 둡니다 |
| `utterance_edits` | 고친 기록. 사람이 고쳤는지 용어 사전이 고쳤는지 |

원문은 `words` 를 이어 붙여 만들고 따로 저장하지 않습니다. 그래서 원본과 교정본이 섞일 수 없습니다.
전사 표는 비어 있습니다. 엔진이 없는 동안 여기에 무엇도 넣지 않습니다.

## 엔진이 붙는 자리

`:core:inference` 의 인터페이스만 지키면 화면과 DB 는 바뀌지 않습니다.

```kotlin
interface TranscriptionEngine : Closeable {
    val identity: EngineIdentity          // 모델 revision, 정밀도, 런타임, 실제로 돈 장치
    fun transcribe(audio: AudioInput, request: TranscriptionRequest, resumeFrom: ResumePoint?)
        : Flow<ChunkResult<List<RecognizedWord>>>
}

interface DiarizationEngine : Closeable {
    val identity: EngineIdentity
    fun diarize(audio: AudioInput, resumeFrom: ResumePoint?): Flow<ChunkResult<SpeakerActivity>>
}
```

- 둘 다 같은 `AudioInput`(16kHz 모노 float32, 0번 표본이 녹음의 0초)만 받습니다. 무음을 잘라 붙인 소리를 넣으면 두 시간축이 어긋나므로 금지합니다.
- 조각이 끝날 때마다 결과와 이어서 할 자리를 함께 내고, 받는 쪽은 둘을 **한 트랜잭션**에 넣습니다(`TranscriptDao.commitWords`, `commitSpeakerActivity`). 어디서 죽어도 결과가 겹치거나 빠지지 않습니다.
- `ResumePoint.engineState` 는 엔진만 아는 바이트입니다. 화자 분리의 화자 캐시가 여기 들어갑니다.
- `EngineIdentity.measuredDevice` 는 실제로 확인한 장치입니다. 확인하지 못했으면 `null` 이고, 요청한 장치를 대신 적지 않습니다.
- `EngineProvider` 의 상태는 `NotIncluded`, `ModelMissing`, `Ready` 입니다. 지금은 `NotIncludedEngineProvider` 가 `app/.../AppModule.kt` 에서 묶여 있고, 화면은 이 상태를 보고 「전사 준비 중」이라고 씁니다.

엔진은 모델 경로를 `:core:modelmanager` 의 `InstalledModels` 에서만 얻습니다. 아래 「모델」을 보세요.

### 두 C 헤더와 견준 결과 (2026-12-29)

`native/asr/include/malgyeol_asr.h` 와 `native/diar/include/malgyeol_diar.h` 를 읽고 견줬습니다. 아직 이어 붙여 돌려 본 것은 아닙니다.

그대로 맞는 것: 시각 단위(ms, 10ms 프레임), 이어서 할 자리(전사는 `end_sample`, 화자 분리는 `mg_diar_state_save` 의 바이트를 `engineState` 에 담음), 취소하면 하던 조각을 버림, 화자 번호가 녹음 내내 같음, 프레임 우선 확률 배열.

JNI 가 메워야 하는 것:

| 헤더 | Kotlin 쪽 | 할 일 |
|---|---|---|
| 전사는 16kHz PCM 전체를 가리키는 포인터를 받는다 | `AudioInput` 은 구간씩 읽는다 | 16kHz float32 임시 파일에 풀어 매핑한다(한 시간 약 230MB). 저장 공간 확인이 필요하다 |
| 전사 재개는 표본 단위 | `processedMillis` 는 ms | `end_sample` 을 `engineState` 에 그대로 담는다. ms 에서 되돌려 계산하지 않는다 |
| 화자 분리는 PCM 을 밀어 넣고 확률을 꺼낸다 | `Flow` 로 조각을 낸다 | 넣고, 꺼내고, 상태를 저장한 뒤 한 조각으로 낸다 |

인터페이스나 DB 를 고쳐야 하는 것:

| 어긋난 점 | 고칠 곳 |
|---|---|
| 시각을 못 맞춘 조각은 글만 오고 단어가 없다 | 버리지 않으려면 `INTERPOLATED` 로 나눠 담거나 조각 글을 담을 자리를 만든다 |
| 조각이 출력 한도에 걸렸다는 표시(`truncated`)를 담을 곳이 없다 | `ChunkResult` 와 `processing_runs` |
| 연산이 실제로 돈 장치는 전사가 끝난 뒤 `mg_asr_stats` 로만 안다 | `measuredDevice` 를 여는 때가 아니라 끝난 뒤에 채운다. 그 전에는 `null` |
| 화자 분리 상태는 설정(preset)도 같아야 되살아난다 | `EngineStamp` 에 설정 이름을 더한다 |
| 전사 방식(말한 그대로, 군말 빼기)을 고를 자리가 없다 | `TranscriptionRequest`. 없으면 헤더 기본값인 「말한 그대로」 |
| 헤더에 `contextTerms`(용어 힌트)를 받는 자리가 없다 | 엔진이 지원하기 전까지 쓰지 않는다. 화면에도 내지 않는다 |
| 오류 코드를 나르는 예외가 정해져 있지 않다 | `:core:inference` 에 오류 종류를 정해 `processing_runs.error_code` 와 잇는다 |
| 화자 분리 헤더에는 장치를 고르는 자리가 없다(CPU) | `EngineOption` 을 CPU 하나만 낸다 |

엔진을 붙일 때 할 일:

1. JNI 구현 모듈에서 두 인터페이스를 구현하고 `AppModule` 의 묶음을 바꿉니다.
2. `AudioInput` 구현(48kHz WAV 를 16kHz 로 낮춰 읽기)을 만듭니다. `:core:audio` 의 `WavReader` 위에 얹습니다. 아직 없습니다.
3. 처리를 돌릴 포그라운드 서비스와 대기열을 만듭니다. `processing_runs` 가 대기열의 원본입니다.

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
`EngineProvider` 를 만들 때 `available(task)` 가 비었으면 `ModelMissing`, 아니면 모델마다 `EngineOption` 하나를 내면 됩니다.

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
- 기본 전사 모델은 `DEFAULT_TRANSCRIPTION_MODEL` 한 줄입니다. 지금은 `null`(아직 안 정함)이고, 화면도 그렇게 말합니다.

## 개인정보

- `offline` 판의 합쳐진 manifest 에 `INTERNET` 이 없음을 `MergedManifestTest` 가 확인합니다. 이 시험은 허용한 권한 목록과 통째로 견주므로, 라이브러리가 새 권한을 끼워 넣어도 걸립니다.
- `online` 판이 스스로 나가는 곳은 모델 저장소(Hugging Face) 하나이고, 사용자가 내려받기를 눌렀을 때만입니다. 파일 주소와 받을 자리만 보내고, 기기 이름이 든 기본 User-Agent 는 보내지 않습니다.
- 자동 백업과 기기 옮기기에서 앱 자료를 모두 뺍니다.
- 녹음은 이 앱의 녹음 단추를 눌러야만 시작됩니다. 단추가 만드는 한 번짜리 `RecordingRequests` 가 없으면 녹음 화면은 그냥 닫힙니다. 다른 앱이 화면 주소를 담아 여는 것은 Navigation 2.10.2 도 걸러 주지만, 마이크를 켜는 일을 라이브러리의 판정에 맡기지 않습니다.
- 녹음하는 동안 다른 앱이 같은 소리를 함께 받지 못하게 `setPrivacySensitive(true)` 를 줍니다.
- 재생 세션에는 이 앱과 시스템만 붙을 수 있고, 밖에서는 녹음 id 만 받습니다. 파일 자리는 서비스 안에서만 풉니다.
- 녹음 내용, 제목, 메모를 로그에 적지 않습니다.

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
| 표와 관계, 이어서 하기 트랜잭션, 원본과 교정본 분리 | `core/database` `DatabaseTest` |
| 죽은 녹음 찾기와 등록 | `feature/recording` `RecordingRecoveryTest` |
| 끊김, 뒤집힌 비트, 다른 크기, 공간 부족, 쓰지 못하는 저장소, 앱이 죽음, 손상 복구, 업데이트, 파일 설치 | `core/modelmanager` `DownloadTest`, `LocalInstallTest` |
| 모델 목록이 고정한 revision, 해시와 같음. `.nemo` 에서 만든 GGUF 가 PC 의 것과 같음 | `core/modelmanager` `CatalogTest` |
| 두 판의 권한, 백업 규칙 | `app` `MergedManifestTest` |
| 시스템에 맡긴 작업이 앱보다 오래 남을 때(다시 뜸, 다른 판으로 바뀜), 상태마다 보일 단추 | `feature/settings` `ModelInstallJobsTest`, `ModelActionsTest` |
| 진짜 화자 분리 모델을 받고, 죽이고, 고장 내고, 지우기 | `app/e2e` `ModelInstallTest` (에뮬레이터와 시험 서버) |
| 녹음, 강제 종료, 복구, 재생, 알림 조작, 화면 끔, 다른 앱이 녹음 화면을 열 때 | `app/e2e` (기기나 에뮬레이터) |

e2e 시험은 앱을 죽여도 살아 있도록 별도 앱으로 돕니다. debug 앱과 릴리스(R8) 앱을 같은 시험으로 볼 수 있습니다(`-e targetPackage`).
바쁜 컴퓨터의 에뮬레이터는 마이크 표본을 실제 시간보다 적게 줍니다. 부하 평균 100~270 인 맥(12코어)에서 45.3초 동안 32.8초분만 왔습니다. 앱은 그중 44.4초를 `read()` 안에서 표본을 기다리며 보냈고, 모자란 시간은 `OVERRUN` 빈 곳으로 남겼습니다. 그래서 녹음 길이 시험은 실기기에서는 손실이 없는지를, 에뮬레이터에서는 모자란 만큼을 밝혔는지를 봅니다.
lint 는 릴리스 빌드와 한 명령에 넣지 않습니다. 생성 코드를 다시 쓰는 사이에 lint 가 읽어 실패한 적이 있습니다.

## 아직 확인하지 못한 것

| 무엇 | 상태 |
|---|---|
| 실제 마이크로 녹음한 소리의 질, 기기가 NS·AGC 를 정말 끄는지 | 미검증 |
| Bluetooth 마이크 고르기, 도중에 연결이 끊길 때 | 단위 시험 통과, 실기기 미검증 |
| 전화가 올 때 끼어들기 | 단위 시험 통과, 실기기 미검증 |
| 몇 시간짜리 녹음, 4GB 를 넘는 녹음 | 파일 형식만 단위 시험 통과, 실기기 미검증 |
| 전원이 끊겼을 때 잃는 길이 | 미검증 |
| 배터리 소모, One UI 의 배터리 최적화가 녹음을 끊는지 | 미검증 |
