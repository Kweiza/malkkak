"""그래프가 transformers 의 encoder 와 같은 셈인지 작은 난수 모델로 본다."""

import numpy as np
import onnxruntime as ort
import pytest
import torch
from transformers.models.cohere_asr_v2 import CohereAsrV2EncoderConfig
from transformers.models.cohere_asr_v2.modeling_cohere_asr_v2 import CohereAsrV2Encoder

from encoder_graph import Precision, Shape, build_part, pad_inputs, quantize_blocks

LAYERS, EPS = 4, 2.44140625e-10
SHAPE = Shape(frames=160, hidden=64, heads=4)


@pytest.fixture(scope="module")
def encoder():
    torch.manual_seed(0)
    config = CohereAsrV2EncoderConfig(
        hidden_size=64, num_hidden_layers=LAYERS, num_attention_heads=4, num_key_value_heads=4, intermediate_size=96,
        hidden_act="silu", attention_bias=False, mlp_bias=True, rms_norm_eps=EPS, conv_kernel_size=9,
        subsampling_factor=8, subsampling_conv_channels=16, subsampling_conv_kernel_size=3, subsampling_conv_stride=2,
        num_mel_bins=128,
    )  # fmt: skip
    model = CohereAsrV2Encoder(config).eval()
    with torch.no_grad():  # 추론에서 쓰는 통계가 기본값(0, 1)이면 합치기를 시험하지 못한다
        for layer in model.layers:
            layer.conv.norm.running_mean.normal_(0, 0.1)
            layer.conv.norm.running_var.uniform_(0.5, 2)
            layer.conv.norm.weight.uniform_(0.5, 2)
    return model


EXACT = Precision(activation=np.float32)


def run_parts(encoder, mel, parts, precision=EXACT, taps=()):
    weights = {name: value.float().numpy() for name, value in encoder.state_dict().items()}
    tensors = pad_inputs(mel, SHAPE, precision.activation)
    for layers in parts:
        model = build_part(weights, SHAPE, layers, LAYERS, EPS, precision, taps)
        session = ort.InferenceSession(model.SerializeToString(), providers=["CPUExecutionProvider"])
        feeds = {item.name: tensors[item.name] for item in session.get_inputs()}
        tensors |= dict(zip([item.name for item in session.get_outputs()], session.run(None, feeds)))
    return tensors


def official(encoder, mel):
    features = torch.from_numpy(mel)[None]
    with torch.no_grad():
        out = encoder(features, attention_mask=torch.ones(1, len(mel), dtype=torch.long), output_hidden_states=True)
    return out.last_hidden_state[0].numpy(), [state[0].numpy() for state in out.hidden_states]


@pytest.mark.parametrize("length", [160, 153, 97, 9])
def test_padding_and_splitting_do_not_change_the_result(encoder, length):
    mel = np.random.default_rng(length).normal(0, 1, (length, 128)).astype(np.float16).astype(np.float32)
    want, states = official(encoder, mel)
    got = run_parts(encoder, mel, [range(0, 2), range(2, 4)], taps=(0, 2))
    used = len(want)
    assert got["mask"].sum() == used
    np.testing.assert_allclose(got["encoded"][0, :used], want, atol=1e-3)
    for index in (0, 1, 2):
        np.testing.assert_allclose(got[f"block{index}"][0, :used], states[index + 1], atol=1e-3)


def test_eight_bit_weights_stay_close(encoder):
    mel = np.random.default_rng(1).normal(0, 1, (120, 128)).astype(np.float32)
    want, _ = official(encoder, mel)
    got = run_parts(encoder, mel, [range(0, 4)], Precision(bits=8, activation=np.float32))["encoded"][0, : len(want)]
    assert 0 < np.abs(got - want).max() < 0.1


def test_half_precision_graph_runs(encoder):
    mel = np.random.default_rng(3).normal(0, 1, (120, 128)).astype(np.float32)
    want, _ = official(encoder, mel)
    got = run_parts(encoder, mel, [range(0, 4)], Precision())["encoded"]
    assert got.dtype == np.float16
    np.testing.assert_allclose(got[0, : len(want)], want, atol=0.05)


def test_quantize_blocks_rounds_each_block_by_its_own_scale():
    weight = np.random.default_rng(2).normal(0, 1, (64, 3)).astype(np.float32)
    weight[:32, 1] *= 100
    weight[32:, 2] = 0
    packed, scale = quantize_blocks(weight, 32)
    back = ((packed.astype(np.float32) - 128) * scale[..., None]).reshape(3, 64).T
    assert np.abs(back - weight).max(0) == pytest.approx(np.zeros(3), abs=float(scale.max()) / 2 + 1e-6)
    assert np.abs(back[32:, 1] - weight[32:, 1]).max() <= scale[1, 1] / 2 + 1e-6
    assert (back[32:, 2] == 0).all()


def test_too_long_input_is_refused():
    with pytest.raises(ValueError):
        pad_inputs(np.zeros((161, 128)), SHAPE)
