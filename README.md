# 말결 (가칭)

녹음, 한국어 전사, 화자 분리를 모두 휴대폰 안에서 하는 Android 앱입니다. 소리와 글은 기기를 떠나지 않습니다.

지금 되는 것은 **녹음과 다시 듣기**입니다. 전사와 화자 분리는 엔진이 아직 앱에 붙지 않아, 앱도 「전사 준비 중」이라고 보여 줍니다.
요구사항은 [docs/SPEC.md](docs/SPEC.md), 구조와 설계 까닭은 [ARCHITECTURE.md](ARCHITECTURE.md), 진행 상황은 [PROGRESS.md](PROGRESS.md) 에 있습니다.

## 준비물

- JDK 17 이상(확인은 21 로 했습니다), Android SDK. 필요한 플랫폼(API 37.2)은 Gradle 이 스스로 받습니다.
- Android 14(API 34) 이상, arm64-v8a 기기

```sh
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
export ANDROID_HOME=$HOME/Library/Android/sdk
```

## 두 가지 판

| 판 | 인터넷 권한 | 쓰임 |
|---|---|---|
| `offline` | manifest 에 아예 없음 | 평소에 쓰는 판 |
| `online` | 있음 | 앞으로 모델을 앱에서 내려받을 판. 내려받기는 아직 없습니다 |

두 판은 applicationId(`app.malgyeol`)와 서명이 같아 서로 덮어 깔 수 있고, 녹음은 그대로 남습니다.
debug 빌드는 `app.malgyeol.debug` 로 따로 깔립니다. 시험이 진짜 녹음을 건드리지 못하게 하려는 것입니다.

```sh
./gradlew :app:assembleOfflineRelease    # app/build/outputs/apk/offline/release/
./gradlew :app:assembleOnlineRelease
```

### 서명

`~/.gradle/gradle.properties` 에 아래 네 줄이 있으면 그 열쇠로, 없으면 이 컴퓨터의 디버그 열쇠로 서명합니다.
디버그 열쇠로 깐 앱은 나중에 다른 열쇠의 앱으로 덮어 깔 수 없습니다. 지우고 다시 깔면 녹음도 지워집니다. **오래 쓸 녹음을 담기 전에 열쇠부터 정하세요.**

```properties
MALGYEOL_KEYSTORE_PATH=...
MALGYEOL_KEYSTORE_PASSWORD=...
MALGYEOL_KEY_ALIAS=...
MALGYEOL_KEY_PASSWORD=...
```

## 설치와 시험

```sh
# PC 에서 도는 시험 전부
./gradlew testDebugUnitTest testOfflineDebugUnitTest testOnlineDebugUnitTest test lint

# 빌드, 설치, 실행 확인을 한 번에. 마이크를 켜지 않습니다.
scripts/android/verify_device.sh -s <serial>

# 에뮬레이터를 새로 만들어 녹음, 강제 종료, 복구, 재생까지 확인하고 끕니다.
scripts/android/verify_emulator.sh            # Android 17
scripts/android/verify_emulator.sh 34         # Android 14
```

- `verify_device.sh` 는 설치된 앱을 지우지 않습니다. 배터리가 30% 아래이거나 Thermal Status 가 3 이상이면 시작하지 않습니다.
- 진짜 폰에서 녹음 시험까지 하려면 `ALLOW_DEVICE_MICROPHONE=1` 을 앞에 붙이고 `--record` 를 줍니다. debug 앱만 쓰고 그 앱의 자료는 비웁니다.

## 녹음이 놓이는 곳

앱 전용 저장소의 `files/recordings/<녹음 id>/audio.wav` 입니다. 16비트 모노 PCM WAV 이고, 다른 앱은 읽을 수 없습니다.
클라우드 백업과 기기 옮기기에서도 빠집니다. 아직 내보내기가 없으므로 **앱을 지우면 녹음도 사라집니다.**

## 그림과 아이콘

```sh
scripts/android/fetch_icons.sh    # Material Symbols (Apache-2.0), 커밋 고정
scripts/android/make_icon.sh      # 앱 아이콘. icon-factory 가 app/art/launcher.json 으로 그립니다
```
