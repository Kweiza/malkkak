#!/usr/bin/env python3
"""컨테이너 안에서 돈다. ONNX 를 칩 하나에서 도는 문맥 바이너리로 바꾼다. compile_context.sh 가 부른다.

  python compile_context.py <칩> <입력.onnx> <출력_ctx.onnx> [EP 옵션=값 ...]

QNN 이 받지 못하는 연산이 하나라도 있으면 실패한다(session.disable_cpu_ep_fallback).
"""

import json
import resource
import sys
import time
from pathlib import Path

import onnxruntime as ort
import onnxruntime_qnn

LOCK = Path(__file__).with_name("context.lock.json")
EP = "QNNExecutionProvider"


def main() -> None:
    name, source, target, *extra = sys.argv[1:]
    chips = json.loads(LOCK.read_text())["chips"]
    if name not in chips:
        sys.exit(f"모르는 칩: {name}. 아는 것은 {', '.join(chips)}")
    options = {
        "backend_path": onnxruntime_qnn.get_qnn_htp_path(),
        "soc_model": str(chips[name]["soc_model"]),
        "htp_arch": str(chips[name]["htp_arch"]),
        "vtcm_mb": "8",
        "htp_graph_finalization_optimization_mode": "3",
        "enable_htp_prepare_only": "1",
        **dict(pair.split("=", 1) for pair in extra),
    }
    ort.register_execution_provider_library(EP, onnxruntime_qnn.get_library_path())
    devices = [device for device in ort.get_ep_devices() if device.ep_name == EP][:1]
    if not devices:
        sys.exit("QNN EP 장치가 없다")
    session = ort.SessionOptions()
    session.add_session_config_entry("session.disable_cpu_ep_fallback", "1")
    session.add_session_config_entry("ep.context_enable", "1")
    session.add_session_config_entry("ep.context_embed_mode", "0")
    session.add_session_config_entry("ep.context_file_path", target)
    session.add_provider_for_devices(devices, options)
    started = time.monotonic()
    ort.InferenceSession(source, sess_options=session)
    peak = resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / 1024
    print(f"문맥 바이너리를 만들었다: {time.monotonic() - started:.0f}초, 최고 RSS {peak:.0f} MB")


if __name__ == "__main__":
    main()
