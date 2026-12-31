# native/npu

전사 encoder 를 Hexagon NPU(QNN HTP)에서 돌리는 라이브러리 `libmalgyeol_npu.so` 와 재는 도구다. 결과와 판단은
`docs/HARDWARE_ACCELERATION.md` 에 있다. 전사 엔진(`native/asr`)과는 그 헤더에 있는 `mg_asr_encoder` 하나로 만난다. 앱은 `native/jni/npu_jni.cpp` 로 부른다.

| 자리 | 하는 일 |
|---|---|
| `include/malgyeol_npu_encoder.h`, `src/encoder.cpp` | 엔진에 넘길 encoder. 부르는 차례는 헤더 앞머리에 있다 |
| `include/malgyeol_npu_check.h`, `src/check.cpp` | 처음 쓸 때 짧은 시험 입력으로 encoder 의 답을 공식 출력과 견준다. `mg_asr_encoder` 만 알아 다른 회사의 NPU 에도 쓸 수 있다 |
| `include/malgyeol_npu.h`, `src/npu.cpp` | 그 아래의 C ABI. 문맥 바이너리를 열고 돌린다. CPU 로 넘어가는 그래프는 열리지 않는다 |
| `src/relay.*` | 조각을 하나씩 올려 음성 조각들을 통과시키는 차례. encoder 와 재는 도구가 함께 쓴다 |
| `cli/` | encoder 만 재는 `mg-npu` |
| `probe-app/` | 일반 앱의 권한으로 같은 일을 하는 시험 앱 `app.malgyeol.npuprobe`. 화면은 APK 에 든 작은 그래프를, 전면 서비스는 adb 셸이 준 인자대로 encoder 를 돌린다 |
| `tests/` | NPU 를 흉내로 바꿔 PC 에서 도는 시험 |

## 만들기

```sh
python3 scripts/npu/fetch_assets.py          # QNN 라이브러리와 컴파일러를 고정한 판으로 받는다
scripts/npu/build_onnxruntime.sh             # ONNX Runtime 을 원격 측정을 뺀 채 소스에서 빌드한다
scripts/npu/build_image.sh                   # 문맥 바이너리를 만드는 x86-64 컨테이너
uv run --project reference/npu reference/npu/probe_graph.py ~/Developments/malgyeol/models/npu/probe
scripts/npu/compile_context.sh SM8650 ~/Developments/malgyeol/models/npu/probe probe
scripts/npu/build_encoder.sh SM8650 w8 --bits 8           # 공식 encoder 전체, 8비트 가중치 + FP16 연산, 8조각
scripts/npu/build_encoder.sh SM8750 w8-sm8750 --bits 8    # 다른 칩은 폴더를 따로 둔다. 자리는 context.lock.json 의 dest 다
scripts/npu/build_encoder.sh SM8650 fp16                  # 견줄 때만. FP16 8조각
scripts/npu/build_android.sh                 # 라이브러리, mg-npu, mg-asr, npuprobe.apk 를 native/npu/build/device 와 그 옆에
```

앱 빌드에는 늘 들어간다. `build-logic` 의 `malgyeol.npu.libraries` 가 `scripts/npu/libraries.lock.json` 의 SHA-256 을 확인하고 `-DMG_NPU_ORT` 를 준다.
ONNX Runtime 은 빌드마다 다른 폴더(`third_party/qnn/ort-<판>-<빌드>`)에 두고, 링크하고 실을 것은 같은 목록에서 고른다. 그래서 새로 만들어도 다른 작업 가지의 빌드가 멈추지 않는다.
ONNX Runtime 을 바꿀 때는 `build_onnxruntime.sh` 의 `revision` 을 올리고, 목록의 자리와 SHA-256 을 함께 고친다.
다른 라이브러리의 해시가 달라졌으면 그 목록을, 문맥 바이너리가 달라졌으면 `context.lock.json` 을 고치고 `scripts/models/make_catalog.py` 로 앱의 목록을 다시 만든다.

```sh
python3 scripts/npu/pack_context.py SM8650         # 앱에 파일로 설치할 「빠른 전사」 모델. 새로 컴파일했으면 --pin 을 붙인다
python3 scripts/npu/check_apk.py <APK>             # 다 만든 앱에 든 라이브러리가 고정한 것과 같은지, NDK 의 보호가 빠지지 않았는지, 이 컴퓨터의 경로가 남지 않았는지
```

## 시험과 실측

```sh
cmake -S native/npu -B native/npu/build/host -G Ninja && cmake --build native/npu/build/host
ctest --test-dir native/npu/build/host --output-on-failure

export ADB_SERIAL=<기기>
python3 scripts/npu/transcribe_on_device.py w8 <모델.gguf> <WAV 목록> <결과 폴더> -- --threads 6     # mel 부터 글까지
python3 scripts/npu/transcribe_on_device.py cpu <모델.gguf> <WAV 목록> <결과 폴더> -- --threads 6    # 견줄 CPU
python3 scripts/npu/run_on_device.py w8 <입력 폴더> <목록> <결과 폴더>                               # encoder 만
scripts/npu/evaluate.sh w8 <WAV 목록> <결과 폴더>                                                    # encoder 만 NPU, 나머지는 공식 코드로
```

재기 전에 시험 앱을 설치하고(`adb -s <기기> install native/npu/build/npuprobe.apk`) 다 재면 지운다. adb 셸에서 도는 프로그램은 화면이 꺼지면 폰과 함께
잠들기 때문에, 재는 동안 이 앱이 폰을 깨워 둔다. 실제 앱의 전사도 그렇게 한다. `run_on_device.py` 에 `--app` 을 주면 encoder 를 이 앱 안에서 돌린다.

QNN 라이브러리(`libQnn*.so`)는 앱에 넣은 채로만 배포할 수 있다. 저장소, 모델 묶음, 컨테이너 이미지로 내보내지 않는다.
