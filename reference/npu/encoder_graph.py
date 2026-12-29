"""공식 encoder 를 Hexagon NPU 가 받는 고정 shape ONNX 그래프로 옮긴다.

셈은 transformers 의 CohereAsrV2Encoder 와 같고, NPU 에 맞게 모양만 바꾼다.

- 길이가 고정이라 짧은 음성은 뒤를 0 으로 채우고 mask 로 가린다. 공식 코드도 채운 자리를 합성곱마다 0 으로 만들고
  attention 에서 뺀다. 그래서 채운 길이가 결과를 바꾸지 않는다.
- BatchNorm 은 추론 때 채널마다의 곱과 더하기이므로 앞의 depthwise 합성곱에 합친다.
- attention 의 1/sqrt(d) 는 q_norm 의 가중치에 합친다.

그래프의 입력(모두 FP16)
  mel    [1, 1, F, 128]  채운 자리는 0
  mask2  [1, 1, F/2, 1], mask4 [1, 1, F/4, 1], mask [1, T, 1]  쓰는 자리가 1, 채운 자리가 0. T = F/8
출력은 block<i>(i번째 블록의 출력, [1, T, 1280])와 encoded(마지막 norm 뒤)다.
"""

from __future__ import annotations

from collections.abc import Mapping
from dataclasses import dataclass

import numpy as np
import onnx
from onnx import helper, numpy_helper

SUBSAMPLING = 8
MASKED_LOGIT = -30000.0  # FP16 안에서 softmax 가 0 이 되기에 넉넉하다
OPSET = 23


@dataclass(frozen=True)
class Shape:
    """고정 입력의 크기."""

    frames: int
    hidden: int
    heads: int
    mel_bins: int = 128

    @property
    def steps(self) -> int:
        return self.frames // SUBSAMPLING

    @property
    def head_dim(self) -> int:
        return self.hidden // self.heads

    def __post_init__(self) -> None:
        if self.frames % SUBSAMPLING:
            raise ValueError(f"frames 는 {SUBSAMPLING} 의 배수여야 한다: {self.frames}")


@dataclass(frozen=True)
class Precision:
    """선형 층 가중치의 표현. bits 가 16 이면 FP16, 8 이면 block 개마다 배율 하나를 둔 대칭 INT8."""

    bits: int = 16
    block: int = 32
    activation: type = np.float16  # np.float32 는 PC 에서 셈이 공식과 같은지 볼 때 쓴다


def quantize_blocks(weight: np.ndarray, block: int) -> tuple[np.ndarray, np.ndarray]:
    """[K, N] 가중치를 MatMulNBits 의 8비트 모양([N, K/block, block], 영점 128)과 배율로 바꾼다. GGUF 의 Q8_0 과 같은 셈이다."""
    inputs, outputs = weight.shape
    blocks = weight.T.reshape(outputs, inputs // block, block).astype(np.float32)
    scale = np.abs(blocks).max(-1) / 127.0
    inverse = np.divide(1.0, scale, out=np.zeros_like(scale), where=scale > 0)
    return (np.rint(blocks * inverse[..., None]) + 128).astype(np.uint8), scale


class GraphBuilder:
    def __init__(self, weights: Mapping[str, np.ndarray], shape: Shape, precision: Precision):
        self.weights, self.shape, self.precision = weights, shape, precision
        self.nodes: list[onnx.NodeProto] = []
        self.constants: dict[str, onnx.TensorProto] = {}

    # 기본 조각

    def op(self, kind: str, inputs: list[str], name: str, outputs: int = 1, domain: str = "", **attributes):
        names = [name] if outputs == 1 else [f"{name}.{i}" for i in range(outputs)]
        self.nodes.append(helper.make_node(kind, inputs, names, name=name, domain=domain, **attributes))
        return names[0] if outputs == 1 else names

    def constant(self, name: str, value: np.ndarray, dtype=None) -> str:
        """dtype 을 안 주면 활성의 형식을 따른다."""
        if name not in self.constants:
            array = np.asarray(value).astype(dtype or self.precision.activation)
            self.constants[name] = numpy_helper.from_array(np.ascontiguousarray(array).reshape(array.shape), name)
        return name

    def reshape(self, x: str, shape: list[int], name: str) -> str:
        return self.op("Reshape", [x, self.constant(f"{name}.shape", np.array(shape), np.int64)], name)

    def linear(self, x: str, name: str, weight: np.ndarray, bias: np.ndarray | None) -> str:
        """weight 는 torch 의 [출력, 입력]."""
        inputs, outputs = weight.shape[1], weight.shape[0]
        product = f"{name}.product" if bias is not None else name
        if self.precision.bits == 16:
            self.op("MatMul", [x, self.constant(f"{name}.weight", weight.T)], product)
        else:
            packed, scale = quantize_blocks(weight.T, self.precision.block)
            operands = [x, self.constant(f"{name}.weight", packed, np.uint8), self.constant(f"{name}.scale", scale)]
            self.op(
                "MatMulNBits", operands, product, domain="com.microsoft",
                K=inputs, N=outputs, bits=self.precision.bits, block_size=self.precision.block,
            )  # fmt: skip
        return product if bias is None else self.op("Add", [product, self.constant(f"{name}.bias", bias)], name)

    def module(self, x: str, path: str) -> str:
        return self.linear(x, path, self.weights[f"{path}.weight"], self.weights.get(f"{path}.bias"))

    def rms_norm(self, x: str, path: str, eps: float, gain: float = 1.0) -> str:
        scale = self.constant(f"{path}.weight", self.weights[f"{path}.weight"] * gain)
        return self.op("RMSNormalization", [x, scale], path, axis=-1, epsilon=eps)

    # encoder

    def subsample(self) -> str:
        path, x = "subsampler.layers", "mel"
        layers = [(0, 2, 1, "mask2"), (2, 2, 0, "mask4"), (3, 1, 1, "mask4"), (5, 2, 0, "mask8"), (6, 1, 1, "mask8")]
        self.reshape("mask", [1, 1, self.shape.steps, 1], "mask8")
        for index, stride, activate, mask in layers:
            weight = self.weights[f"{path}.{index}.weight"]
            name = f"{path}.{index}"
            kernel = weight.shape[2]
            pad = kernel // 2
            conv = self.op(
                "Conv",
                [x, self.constant(f"{name}.weight", weight), self.constant(f"{name}.bias", self.weights[f"{name}.bias"])],
                f"{name}.conv", kernel_shape=[kernel, kernel], strides=[stride, stride], pads=[pad] * 4,
                group=1 if index in (0, 3, 6) else weight.shape[0],
            )  # fmt: skip
            x = self.op("Mul", [conv, mask], f"{name}.masked")
            if activate:
                x = self.silu(x, f"{name}.act")
        x = self.op("Transpose", [x], "subsampler.steps", perm=[0, 2, 1, 3])
        x = self.reshape(x, [1, self.shape.steps, -1], "subsampler.flat")
        return self.module(x, "subsampler.linear")

    def silu(self, x: str, name: str) -> str:
        return self.op("Mul", [x, self.op("Sigmoid", [x], f"{name}.gate")], name)

    def feed_forward(self, x: str, path: str) -> str:
        gate = self.silu(self.module(x, f"{path}.gate_proj"), f"{path}.act")
        return self.module(self.op("Mul", [gate, self.module(x, f"{path}.up_proj")], f"{path}.gated"), f"{path}.down_proj")

    def rotate(self, x: str, name: str) -> str:
        half = self.shape.head_dim // 2
        sizes = self.constant("half", np.array([half, half]), np.int64)
        first, second = self.op("Split", [x, sizes], f"{name}.half", outputs=2, axis=-1)
        turned = self.op("Concat", [self.op("Neg", [second], f"{name}.neg"), first], f"{name}.turned", axis=-1)
        cos, sin = self.rotary_tables()
        return self.op(
            "Add", [self.op("Mul", [x, cos], f"{name}.cos"), self.op("Mul", [turned, sin], f"{name}.sin")], name
        )

    def rotary_tables(self) -> tuple[str, str]:
        dim = self.shape.head_dim
        frequency = 1.0 / 10000.0 ** (np.arange(0, dim, 2, dtype=np.float32) / dim)
        angle = np.arange(self.shape.steps, dtype=np.float32)[:, None] * frequency[None]
        angle = np.concatenate([angle, angle], -1)[None, None]
        return self.constant("rotary.cos", np.cos(angle)), self.constant("rotary.sin", np.sin(angle))

    def attention(self, x: str, path: str, eps: float) -> str:
        heads, dim, steps = self.shape.heads, self.shape.head_dim, self.shape.steps

        def split_heads(name: str, normalize: float | None) -> str:
            y = self.reshape(self.module(x, f"{path}.{name}_proj"), [1, steps, heads, dim], f"{path}.{name}.heads")
            if normalize is not None:
                y = self.rms_norm(y, f"{path}.{name}_norm", eps, normalize)
            return self.op("Transpose", [y], f"{path}.{name}", perm=[0, 2, 1, 3])

        query = self.rotate(split_heads("q", dim**-0.5), f"{path}.q.rotated")
        key = self.rotate(split_heads("k", 1.0), f"{path}.k.rotated")
        value = split_heads("v", None)
        logits = self.op("MatMul", [query, self.op("Transpose", [key], f"{path}.k.t", perm=[0, 1, 3, 2])], f"{path}.logits")
        logits = self.op("Add", [logits, "mask.attention"], f"{path}.masked")
        mixed = self.op("MatMul", [self.op("Softmax", [logits], f"{path}.weights", axis=-1), value], f"{path}.mixed")
        mixed = self.op("Transpose", [mixed], f"{path}.joined", perm=[0, 2, 1, 3])
        return self.module(self.reshape(mixed, [1, steps, self.shape.hidden], f"{path}.flat"), f"{path}.o_proj")

    def convolution(self, x: str, path: str) -> str:
        weights, steps, hidden = self.weights, self.shape.steps, self.shape.hidden
        wide = self.linear(
            x, f"{path}.pointwise_conv1", weights[f"{path}.pointwise_conv1.weight"][..., 0], weights[f"{path}.pointwise_conv1.bias"]
        )
        sizes = self.constant("channels", np.array([hidden, hidden]), np.int64)
        content, gate = self.op("Split", [wide, sizes], f"{path}.glu", outputs=2, axis=-1)
        gated = self.op("Mul", [content, self.op("Sigmoid", [gate], f"{path}.glu.gate")], f"{path}.gated")
        gated = self.op("Mul", [gated, "mask"], f"{path}.masked")

        gain = weights[f"{path}.norm.weight"] / np.sqrt(weights[f"{path}.norm.running_var"] + 1e-5)
        weight = weights[f"{path}.depthwise_conv.weight"] * gain[:, None, None]
        bias = (weights[f"{path}.depthwise_conv.bias"] - weights[f"{path}.norm.running_mean"]) * gain + weights[f"{path}.norm.bias"]
        kernel = weight.shape[2]
        y = self.reshape(self.op("Transpose", [gated], f"{path}.channels", perm=[0, 2, 1]), [1, hidden, 1, steps], f"{path}.image")
        y = self.op(
            "Conv",
            [y, self.constant(f"{path}.depthwise.weight", weight[:, :, None]), self.constant(f"{path}.depthwise.bias", bias)],
            f"{path}.depthwise", kernel_shape=[1, kernel], pads=[0, kernel // 2, 0, kernel // 2], group=hidden,
        )  # fmt: skip
        y = self.op("Transpose", [self.reshape(y, [1, hidden, steps], f"{path}.sequence")], f"{path}.back", perm=[0, 2, 1])
        return self.linear(
            self.silu(y, f"{path}.act"), f"{path}.pointwise_conv2",
            weights[f"{path}.pointwise_conv2.weight"][..., 0], weights[f"{path}.pointwise_conv2.bias"],
        )  # fmt: skip

    def block(self, x: str, index: int, eps: float) -> str:
        path = f"layers.{index}"
        half = self.constant("half_step", np.array(0.5))

        def residual(x: str, y: str, name: str) -> str:
            return self.op("Add", [x, y], name)

        y = self.feed_forward(self.rms_norm(x, f"{path}.norm_feed_forward1", eps), f"{path}.feed_forward1")
        x = residual(x, self.op("Mul", [y, half], f"{path}.half1"), f"{path}.after1")
        x = residual(x, self.attention(self.rms_norm(x, f"{path}.norm_self_att", eps), f"{path}.self_attn", eps), f"{path}.after2")
        x = residual(x, self.convolution(self.rms_norm(x, f"{path}.norm_conv", eps), f"{path}.conv"), f"{path}.after3")
        y = self.feed_forward(self.rms_norm(x, f"{path}.norm_feed_forward2", eps), f"{path}.feed_forward2")
        return residual(x, self.op("Mul", [y, half], f"{path}.half2"), f"block{index}")


def build_part(
    weights: Mapping[str, np.ndarray],
    shape: Shape,
    layers: range,
    total_layers: int,
    eps: float,
    precision: Precision = Precision(),
    taps: tuple[int, ...] = (),
) -> onnx.ModelProto:
    """layers 만 담은 그래프. 첫 층이 들어 있으면 subsampler 를, 끝 층이 들어 있으면 마지막 norm 을 함께 담는다."""
    graph = GraphBuilder(weights, shape, precision)
    steps, frames = shape.steps, shape.frames
    hidden = [1, steps, shape.hidden]
    inputs = {"mask": [1, steps, 1]}
    lowest = graph.constant("masked_logit", np.array(-MASKED_LOGIT))
    one = graph.constant("one", np.array(1.0))
    shifted = graph.op("Mul", [graph.op("Sub", ["mask", one], "mask.minus_one"), lowest], "mask.logit")
    graph.reshape(shifted, [1, 1, 1, steps], "mask.attention")
    if layers.start == 0:
        inputs |= {"mel": [1, 1, frames, shape.mel_bins], "mask2": [1, 1, frames // 2, 1], "mask4": [1, 1, frames // 4, 1]}
        x = graph.subsample()
    else:
        x = f"block{layers.start - 1}"
        inputs[x] = hidden
    for index in layers:
        x = graph.block(x, index, eps)
    outputs = [f"block{index}" for index in taps if index in layers]
    if layers.stop == total_layers:
        outputs.append(graph.rms_norm(x, "out_norm", eps))
        graph.nodes[-1].output[0] = outputs[-1] = "encoded"
    elif x not in outputs:
        outputs.append(x)
    element = helper.np_dtype_to_tensor_dtype(np.dtype(precision.activation))
    return helper.make_model(
        helper.make_graph(
            graph.nodes,
            f"encoder_{layers.start}_{layers.stop}",
            [helper.make_tensor_value_info(name, element, size) for name, size in inputs.items()],
            [helper.make_tensor_value_info(name, element, hidden) for name in outputs],
            list(graph.constants.values()),
        ),
        opset_imports=[helper.make_opsetid("", OPSET), helper.make_opsetid("com.microsoft", 1)],
        ir_version=11,
    )


def subsampled(length: int) -> int:
    """합성곱 한 번(kernel 3, stride 2, padding 1) 뒤의 길이."""
    return (length + 1) // 2


def pad_inputs(mel: np.ndarray, shape: Shape, dtype=np.float16) -> dict[str, np.ndarray]:
    """[프레임, 128] log-mel 을 그래프의 입력으로 바꾼다."""
    length = mel.shape[0]
    if length > shape.frames:
        raise ValueError(f"{length} 프레임은 고정 길이 {shape.frames} 보다 길다")
    padded = np.zeros((1, 1, shape.frames, shape.mel_bins), dtype)
    padded[0, 0, :length] = mel

    def mask(size: int, used: int, layout: tuple[int, ...]) -> np.ndarray:
        return (np.arange(size) < used).astype(dtype).reshape(layout)

    half = subsampled(length)
    quarter = subsampled(half)
    return {
        "mel": padded,
        "mask2": mask(shape.frames // 2, half, (1, 1, -1, 1)),
        "mask4": mask(shape.frames // 4, quarter, (1, 1, -1, 1)),
        "mask": mask(shape.steps, subsampled(quarter), (1, -1, 1)),
    }
