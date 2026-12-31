# QNN 문맥 바이너리를 만드는 x86-64 Linux 환경. scripts/npu/build_image.sh 가 만든다.
# QNN 호스트 라이브러리는 onnxruntime-qnn wheel 에 들어 있다. 이 이미지는 이 컴퓨터 안에서만 쓴다.
FROM python:3.12-slim@sha256:df5f432ededef71dda688441d1e57f631b2427541ac6cce5cf65da41745d3f76
# ONNX Runtime 의 공식 배포본은 사용 기록을 Microsoft 로 보내는 기능이 켜져 있다.
ENV ORT_DISABLE_TELEMETRY=1
RUN apt-get update -q && apt-get install -yq --no-install-recommends libatomic1 && rm -rf /var/lib/apt/lists/*
RUN pip install --no-cache-dir -q onnxruntime==1.30.0 onnx==1.24.0 numpy==2.6.0
COPY onnxruntime_qnn-*.whl /tmp/
RUN pip install --no-cache-dir -q /tmp/onnxruntime_qnn-*.whl && rm /tmp/*.whl
