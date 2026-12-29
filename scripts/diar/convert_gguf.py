#!/usr/bin/env python3
"""공식 .nemo 체크포인트를 native/diar 엔진용 GGUF 로 바꾼다.

  convert_gguf.py --nemo X.nemo --out Y.gguf [--type bf16|f32|q8_0]

공식 체크포인트의 값은 모두 bfloat16 이다. 그래서 bf16 저장은 손실이 없고, 엔진은 읽을 때
FP32 로 펼쳐 FP32 로 계산한다. q8_0 은 인코더의 큰 행렬만 양자화한다(정확도는 따로 잰다).
멜 창과 필터도 NeMo 가 실제로 쓰는 값(체크포인트에 든 bf16 값)을 그대로 옮긴다.
"""
import argparse
import hashlib
import io
import tarfile

import gguf
import numpy as np
import torch
import yaml

ARCH = "malgyeol-nemotron3-diar"
REVISION = "52a432672732425e4c19765b9fec9b5810e6f4ba"
NEMO_SHA256 = "867c53f552998f772e5b5e5c082962ae85ee7ca5669c2bc17d7f615133d4e96d"


def read_nemo(path):
    digest = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 20), b""):
            digest.update(block)
    if digest.hexdigest() != NEMO_SHA256:
        raise SystemExit(f"SHA-256 이 다르다: {digest.hexdigest()}")
    cfg = weights = None
    with tarfile.open(path) as tar:
        for member in tar.getmembers():
            if member.name.endswith("model_config.yaml"):
                cfg = yaml.safe_load(tar.extractfile(member).read())
            elif member.name.endswith("model_weights.ckpt"):
                buf = io.BytesIO(tar.extractfile(member).read())
                weights = torch.load(buf, map_location="cpu", weights_only=True)
    if cfg is None or weights is None:
        raise SystemExit("model_config.yaml 또는 model_weights.ckpt 가 없다")
    return cfg, weights


def check_config(cfg):
    """엔진이 가정하는 구조와 다르면 조용히 넘어가지 않고 멈춘다."""
    enc, sm, pp = cfg["encoder"], cfg["sortformer_modules"], cfg["preprocessor"]
    expected = [
        (enc["self_attention_model"], "rope"),
        (enc["subsampling"], "feature_stacking"),
        (enc["pre_block_norm"], True),
        (enc["qkv_bias"], False),
        (enc["qk_norm"], False),
        (enc["attn_mode"], "full"),
        (enc["xscaling"], False),
        (cfg["high_resolution"], True),
        (cfg["output_subsampling_factor"], 1),
        (sm["use_learnable_sil_emb"], True),
        (pp["normalize"], "NA"),
        (pp["window"], "hann"),
        (pp["frame_splicing"], 1),
    ]
    for got, want in expected:
        if got != want:
            raise SystemExit(f"지원하지 않는 설정: {got!r} (기대 {want!r})")


def tensor_map(n_layers):
    """(GGUF 이름, NeMo 이름, 양자화해도 되는가)"""
    yield "mel.window", "preprocessor.featurizer.window", False
    yield "mel.filterbank", "preprocessor.featurizer.fb", False
    yield "embed.weight", "encoder.pre_encode.proj.weight", True
    for leaf in ("weight", "bias"):
        yield f"embed_norm.{leaf}", f"encoder.embed_norm.{leaf}", False
        yield f"final_norm.{leaf}", f"encoder.final_norm.{leaf}", False
        yield f"head.proj.{leaf}", f"sortformer_modules.encoder_proj.{leaf}", False
        yield f"head.upsample.{leaf}", f"sortformer_modules.subpixel_upsample.{leaf}", False
        yield f"head.dense.{leaf}", f"sortformer_modules.first_hidden_to_hidden.{leaf}", False
        yield f"head.out.{leaf}", f"sortformer_modules.single_hidden_to_spks.{leaf}", False
    yield "silence_embedding", "sortformer_modules.learnable_sil_emb", False
    for i in range(n_layers):
        src = f"encoder.layers.{i}"
        yield f"blk.{i}.qkv.weight", f"{src}.attn.w_qkv.weight", True
        for leaf in ("weight", "bias"):
            matrix = leaf == "weight"
            yield f"blk.{i}.norm1.{leaf}", f"{src}.norm1.{leaf}", False
            yield f"blk.{i}.attn_out.{leaf}", f"{src}.attn.out_proj.{leaf}", matrix
            yield f"blk.{i}.norm2.{leaf}", f"{src}.norm2.{leaf}", False
            yield f"blk.{i}.ffn_up.{leaf}", f"{src}.ffn.net.0.{leaf}", matrix
            yield f"blk.{i}.ffn_down.{leaf}", f"{src}.ffn.net.3.{leaf}", matrix


# 추론에 쓰지 않는 학습용 머리
UNUSED = ("sortformer_modules.hidden_to_spks.", "sortformer_modules.activity_head.")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--nemo", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--type", default="bf16", choices=["bf16", "f32", "q8_0"])
    args = ap.parse_args()

    cfg, weights = read_nemo(args.nemo)
    check_config(cfg)
    enc, sm, pp = cfg["encoder"], cfg["sortformer_modules"], cfg["preprocessor"]

    w = gguf.GGUFWriter(args.out, ARCH)
    w.add_string("general.name", "Nemotron-3-Diarization")
    w.add_string("general.license", "openmdw-1.1")
    w.add_string(f"{ARCH}.source.repo", "nvidia/Nemotron-3-Diarization")
    w.add_string(f"{ARCH}.source.revision", REVISION)
    w.add_string(f"{ARCH}.source.nemo_sha256", NEMO_SHA256)
    w.add_string(f"{ARCH}.weight_type", args.type)
    ints = {
        "sample_rate": pp["sample_rate"],
        "n_fft": pp["n_fft"],
        "win_length": round(pp["window_size"] * pp["sample_rate"]),
        "hop_length": round(pp["window_stride"] * pp["sample_rate"]),
        "n_mels": pp["features"],
        "n_layers": enc["n_layers"],
        "n_heads": enc["n_heads"],
        "d_model": enc["d_model"],
        "d_ff": round(enc["d_model"] * enc["ff_expansion"]),
        "d_head": sm["tf_d_model"],
        "subsampling": enc["subsampling_factor"],
        "max_positions": enc["pos_emb_max_len"],
        "n_speakers": sm["num_spks"],
        "cache.silence_frames_per_speaker": sm["spkcache_sil_frames_per_spk"],
    }
    floats = {
        "rope_base": enc.get("rope_base", 10000.0),
        "preemphasis": pp.get("preemph", 0.97),
        "log_guard": 2.0**-24,
        "norm_eps": 1e-5,
        "cache.score_threshold": sm["pred_score_threshold"],
        "cache.latest_boost": sm["scores_boost_latest"],
        "cache.strong_boost_rate": sm["strong_boost_rate"],
        "cache.weak_boost_rate": sm["weak_boost_rate"],
        "cache.min_positive_rate": sm["min_pos_scores_rate"],
    }
    for key, value in ints.items():
        w.add_uint32(f"{ARCH}.{key}", int(value))
    for key, value in floats.items():
        w.add_float32(f"{ARCH}.{key}", float(value))

    used = set()
    for name, src, matrix in tensor_map(enc["n_layers"]):
        t = weights[src]
        used.add(src)
        if t.dtype != torch.bfloat16:
            raise SystemExit(f"{src}: bf16 이 아니다 ({t.dtype})")
        a = t.float().numpy()
        if name == "mel.filterbank":
            a = a[0]
        elif name == "head.upsample.weight":
            # Conv1d(192 -> 1536, k=3) 을 [x(t-1) | x(t) | x(t+1)] 에 대한 행렬곱으로 편다.
            a = np.ascontiguousarray(a.transpose(0, 2, 1)).reshape(a.shape[0], -1)
        kind = gguf.GGMLQuantizationType.F32
        if args.type == "bf16":
            kind = gguf.GGMLQuantizationType.BF16
        elif args.type == "q8_0" and matrix:
            kind = gguf.GGMLQuantizationType.Q8_0
        data = gguf.quants.quantize(a, kind) if kind != gguf.GGMLQuantizationType.F32 else a
        if args.type == "bf16":
            back = gguf.quants.dequantize(data, kind)
            if not np.array_equal(back, a):
                raise SystemExit(f"{name}: bf16 저장이 무손실이 아니다")
        w.add_tensor(name, data, raw_dtype=kind)

    left = [k for k in weights if k not in used and not k.startswith(UNUSED)]
    if left:
        raise SystemExit(f"옮기지 않은 텐서: {left}")
    w.write_header_to_file()
    w.write_kv_data_to_file()
    w.write_tensors_to_file()
    w.close()
    print(f"{args.out}: {len(used)} tensors, {args.type}")


if __name__ == "__main__":
    main()
