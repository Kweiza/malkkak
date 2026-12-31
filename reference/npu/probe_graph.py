#!/usr/bin/env python3
"""NPU 접근 시험에 쓰는 작은 FP16 그래프를 만든다. 가중치는 난수이고 모델과 관계없다.

  uv run --project reference/npu reference/npu/probe_graph.py <폴더>

probe.onnx 와 입력 x.f16, PC(CPU, FP32) 로 셈한 기대 출력 y.f32 를 쓴다.
"""

import sys
from pathlib import Path

import numpy as np
import onnx
from onnx import TensorProto, helper, numpy_helper

FRAMES, WIDTH = 64, 256


def build(rng: np.random.Generator) -> tuple[onnx.ModelProto, np.ndarray, np.ndarray]:
    first = rng.normal(0, WIDTH**-0.5, (WIDTH, 2 * WIDTH)).astype(np.float32)
    second = rng.normal(0, WIDTH**-0.5, (2 * WIDTH, WIDTH)).astype(np.float32)
    nodes = [
        helper.make_node("MatMul", ["x", "first"], ["wide"]),
        helper.make_node("Sigmoid", ["wide"], ["gate"]),
        helper.make_node("Mul", ["wide", "gate"], ["silu"]),
        helper.make_node("MatMul", ["silu", "second"], ["back"]),
        helper.make_node("Softmax", ["back"], ["weights"], axis=-1),
        helper.make_node("Add", ["weights", "x"], ["y"]),
    ]
    shape = [1, FRAMES, WIDTH]
    graph = helper.make_graph(
        nodes,
        "probe",
        [helper.make_tensor_value_info("x", TensorProto.FLOAT16, shape)],
        [helper.make_tensor_value_info("y", TensorProto.FLOAT16, shape)],
        [numpy_helper.from_array(w.astype(np.float16), n) for n, w in (("first", first), ("second", second))],
    )
    model = helper.make_model(graph, opset_imports=[helper.make_opsetid("", 21)], ir_version=10)
    onnx.checker.check_model(model)

    x = rng.normal(0, 1, shape).astype(np.float16)
    wide = x.astype(np.float32) @ first.astype(np.float16).astype(np.float32)
    back = wide / (1 + np.exp(-wide)) @ second.astype(np.float16).astype(np.float32)
    weights = np.exp(back - back.max(-1, keepdims=True))
    return model, x, weights / weights.sum(-1, keepdims=True) + x


if __name__ == "__main__":
    out = Path(sys.argv[1])
    out.mkdir(parents=True, exist_ok=True)
    model, x, y = build(np.random.default_rng(0))
    onnx.save(model, out / "probe.onnx")
    x.tofile(out / "x.f16")
    y.astype(np.float32).tofile(out / "y.f32")
