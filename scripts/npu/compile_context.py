#!/usr/bin/env python3
"""컨테이너 안에서 돈다. ONNX 를 SM8650(HTP v75) 용 문맥 바이너리로 바꾼다. compile_context.sh 가 부른다.

  python compile_context.py <입력.onnx> <출력_ctx.onnx> [EP 옵션=값 ...]

QNN 이 받지 못하는 연산이 하나라도 있으면 실패한다(session.disable_cpu_ep_fallback).
"""

import resource
import sys
import time

import onnxruntime as ort
import onnxruntime_qnn

SM8650 = {"soc_model": "57", "htp_arch": "75"}
EP = "QNNExecutionProvider"


def main() -> None:
    source, target, *extra = sys.argv[1:]
    options = {
        "backend_path": onnxruntime_qnn.get_qnn_htp_path(),
        **SM8650,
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
