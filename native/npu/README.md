# native/npu

Hexagon NPU(QNN HTP)에서 고정 shape 그래프를 돌리는 작은 라이브러리와 시험 도구다. 결과와 판단은
`docs/HARDWARE_ACCELERATION.md` 에 있다. 전사 엔진(`native/asr`)과 앱에는 아직 잇지 않았다.

| 자리 | 하는 일 |
|---|---|
| `include/malgyeol_npu.h`, `src/npu.cpp` | C ABI. 문맥 바이너리를 열고 돌린다. CPU 로 넘어가는 그래프는 열리지 않는다 |
| `cli/chain.*` | encoder 조각을 하나씩 올려 음성 조각마다 돌리고 시간과 메모리를 적는다 |
| `cli/main.cpp` | adb 셸에서 쓰는 `mg-npu` |
| `probe-app/` | 일반 앱의 권한으로 같은 일을 하는 시험 앱 `app.malgyeol.npuprobe`. 화면은 APK 에 든 작은 그래프를, 전면 서비스는 adb 셸이 준 인자대로 encoder 를 돌린다 |

```sh
python3 scripts/npu/fetch_assets.py          # QNN, ONNX Runtime 을 고정한 판으로 받는다
scripts/npu/build_image.sh                   # 문맥 바이너리를 만드는 x86-64 컨테이너
uv run --project reference/npu reference/npu/probe_graph.py ~/Developments/malgyeol/models/npu/probe
scripts/npu/compile_context.sh ~/Developments/malgyeol/models/npu/probe probe
scripts/npu/build_android.sh                 # mg-npu 와 npuprobe.apk
scripts/npu/build_encoder.sh fp16            # 공식 encoder 전체, FP16 8조각
scripts/npu/build_encoder.sh w8 --bits 8     # 8비트 가중치 + FP16 활성
ADB_SERIAL=<기기> scripts/npu/evaluate.sh w8 <WAV 목록> <결과 폴더> --option htp_performance_mode=balanced
```

시험 앱 안에서 재려면 `adb -s <기기> install native/npu/build/npuprobe.apk` 뒤 `scripts/npu/run_on_device.py` 에 `--app` 을 준다. 다 쓰면 지운다.

QNN 라이브러리(`libQnn*.so`)는 앱에 넣은 채로만 배포할 수 있다. 저장소, 모델 묶음, 컨테이너 이미지로 내보내지 않는다.
