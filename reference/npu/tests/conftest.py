"""ONNX Runtime 의 공식 배포본은 사용 기록을 Microsoft 로 보내는 기능이 켜져 있다. 불러오기 전에 끈다."""

import os

os.environ["ORT_DISABLE_TELEMETRY"] = "1"
