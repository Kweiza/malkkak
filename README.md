# 말깍

녹음, 한국어 전사, 화자 분리를 모두 휴대폰 안에서 하는 Android 앱입니다. 소리와 글은 기기를 떠나지 않습니다.

녹음을 글로 옮기고 누가 말했는지 나눕니다. 틀린 글과 화자를 고치고 모든 녹음에서 말을 찾을 수 있습니다. 글과 자막으로 내보냅니다.

| 무엇 | 어디 |
|---|---|
| 쓰는 법 | [docs/USER_GUIDE.md](docs/USER_GUIDE.md) |
| 모델 설치 | [docs/MODEL_SETUP.md](docs/MODEL_SETUP.md) |
| 알려진 문제와 한계 | [docs/KNOWN_ISSUES.md](docs/KNOWN_ISSUES.md) |
| 정확도와 속도 | [docs/ACCURACY_REPORT.md](docs/ACCURACY_REPORT.md), [docs/PERFORMANCE_REPORT.md](docs/PERFORMANCE_REPORT.md) |
| 구조와 설계 까닭 | [ARCHITECTURE.md](ARCHITECTURE.md), 화면은 [DESIGN.md](DESIGN.md) |
| 요구사항과 진행 상황 | [docs/SPEC.md](docs/SPEC.md), [PROGRESS.md](PROGRESS.md) |

## 준비물

- JDK 17 이상(확인은 21 로 했습니다), Android SDK. 필요한 플랫폼(API 37.2)은 Gradle 이 스스로 받습니다.
- NDK 27.1.12297006, SDK 의 CMake 3.22.1, `glslc`(셰이더 컴파일러, `brew install shaderc`)
- 고정한 외부 소스: `scripts/asr/fetch_assets.py`, `scripts/diar/fetch_assets.sh` 가 `~/Developments/malgyeol/third_party` 에 받습니다. 다른 자리면 `MALGYEOL_HOME` 으로 알립니다.
- Android 14(API 34) 이상, arm64-v8a 기기

```sh
export JAVA_HOME=$(/usr/libexec/java_home -v 21)
export ANDROID_HOME=$HOME/Library/Android/sdk
```

## 두 가지 판

| 판 | 인터넷 권한 | 쓰임 |
|---|---|---|
| `online` | 있음 | 평소에 쓰는 판. 켰을 때 모델이 없으면 크기를 보여 주고 Wi-Fi 와 모바일 데이터 가운데 골라 받게 합니다. 인터넷은 모델을 받을 때만 씁니다 |
| `offline` | manifest 에 아예 없음 | 인터넷을 아예 쓸 수 없어야 할 때 쓰는 판. 모델은 컴퓨터에서 옮긴 파일로 설치합니다 |

두 판은 applicationId(`app.malgyeol`)와 서명이 같아 서로 덮어 깔 수 있고, 녹음과 모델은 그대로 남습니다.
debug 빌드는 `app.malgyeol.debug` 로 따로 깔립니다. 시험이 진짜 녹음을 건드리지 못하게 하려는 것입니다.
`malgyeol` 은 앱의 처음 이름입니다. 바꾸면 깔린 앱을 덮어 깔 수 없어 applicationId, 패키지, 열쇠의 이름은 그대로 둡니다.

```sh
./gradlew :app:assembleOnlineRelease     # app/build/outputs/apk/online/release/
./gradlew :app:assembleOfflineRelease
python3 scripts/npu/check_apk.py <APK>   # 남에게 주기 전에. 라이브러리, 보호 옵션, 이 컴퓨터의 경로를 본다
```

### 서명

릴리스 앱은 전용 열쇠로만 서명합니다. 열쇠가 없으면 디버그 열쇠로 대신하지 않고 빌드가 맨 앞에서 멈춥니다. debug 빌드에는 열쇠가 필요 없습니다.

| 무엇 | 자리 |
|---|---|
| 열쇠 파일 | `~/Developments/.private-dev/malgyeol/signing/malgyeol-release.p12` (`-Pmalgyeol.signing.dir=...` 로 바꿀 수 있음) |
| 비밀번호 | macOS 로그인 키체인의 `malgyeol-release-signing` 항목 |

처음 한 번만 `scripts/android/create_release_key.sh` 로 만듭니다. 이미 있으면 바꾸지 않습니다.
**열쇠와 비밀번호를 모두 백업해 두세요.** 잃으면 깔린 앱을 업데이트할 수 없고, 지우고 다시 깔면 녹음도 지워집니다.
디버그 열쇠로 서명한 예전 `app.malgyeol` 위에도 덮어 깔 수 없습니다.

### 배포하기

나눠 주는 것은 `online` 릴리스 하나입니다. 번호가 커져야 Android 가 새 판 위에 옛 판을 덮어 까는 것을 막습니다. 옛 판은 새 DB 를 열지 못해 켜자마자 꺼지고, 그때 지우고 다시 깔면 녹음까지 사라집니다.

1. `app/build.gradle.kts` 의 `versionCode` 가 `app/last-release.properties` 에 적힌 앞 배포본보다 커야 합니다. 크지 않으면 릴리스 빌드가 맨 앞에서 멈춥니다. `versionName` 도 정합니다.
2. `./gradlew :app:assembleOnlineRelease` 로 만들고 `python3 scripts/npu/check_apk.py <APK>` 로 확인합니다.
3. 앞 배포본이 깔린 폰에 덮어 깔아 녹음이 남는지 봅니다.
4. 그 번호를 `app/last-release.properties` 에 적고 `versionCode` 를 하나 올려 함께 커밋합니다. 이것을 먼저 해야 뒤에 만든 앱이 배포본과 같은 번호를 갖지 않습니다.
5. 확인한 그 파일을 나눠 줍니다.

## 설치와 시험

```sh
# PC 에서 도는 시험 전부
./gradlew testDebugUnitTest testOfflineDebugUnitTest testOnlineDebugUnitTest test lint

# 빌드, 설치, 실행 확인을 한 번에. 마이크를 켜지 않습니다.
scripts/android/verify_device.sh -s <serial>

# 에뮬레이터를 새로 만들어 녹음, 강제 종료, 복구, 재생까지 확인하고 끕니다.
scripts/android/verify_emulator.sh            # Android 17
scripts/android/verify_emulator.sh 34         # Android 14

# 같은 에뮬레이터에서 켤 때의 안내와 모델 설치를 확인합니다. 이 컴퓨터의 시험 서버에서 받습니다.
scripts/android/verify_emulator.sh 37.0 --models
```

두 엔진과 화자 배정을 앱과 같은 모양으로 묶어 PC 에서 만들고, 실제 모델로 견줍니다.

```sh
cmake -S native -B native/build/host -G Ninja -DCMAKE_BUILD_TYPE=Release && cmake --build native/build/host
ctest --test-dir native/build/host --output-on-failure

# 에뮬레이터에 깔린 디버그 앱으로 끝까지 처리해 PC 결과와 견줍니다. --kill 은 네 번 죽이고 이어서도 해 봅니다.
uv run scripts/android/verify_pipeline.py -s <serial> --kill a.wav b.wav
```

- `verify_device.sh` 는 설치된 앱을 지우지 않습니다. 배터리가 30% 아래이거나 Thermal Status 가 3 이상이면 시작하지 않습니다.
- 진짜 폰에서 녹음 시험까지 하려면 `ALLOW_DEVICE_MICROPHONE=1` 을 앞에 붙이고 `--record` 를 줍니다. debug 앱만 쓰고 그 앱의 자료는 비웁니다.

## 녹음이 놓이는 곳

앱 전용 저장소의 `files/recordings/<녹음 id>/audio.wav` 입니다. 16비트 모노 PCM WAV 이고, 다른 앱은 읽을 수 없습니다.
클라우드 백업과 기기 옮기기에서도 빠집니다. **앱을 지우면 녹음과 글도 사라집니다.** 남길 것은 먼저 내보내세요. 북마크와 메모는 내보낼 때 「북마크와 메모」를 켜야 글에 들어갑니다(전사한 글이 없는 녹음은 켜진 채로 열립니다).

## 그림과 아이콘

```sh
scripts/android/fetch_icons.sh    # Material Symbols (Apache-2.0), 커밋 고정
scripts/android/make_icon.sh      # 앱 아이콘. icon-factory 가 app/art/launcher.json 으로 그립니다
```
