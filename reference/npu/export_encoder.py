#!/usr/bin/env python3
"""공식 encoder 를 고정 shape ONNX 조각으로 내보낸다.

  uv run --project reference/npu reference/npu/export_encoder.py <폴더> --splits 12,24,36 [--bits 8] [--only 0]

<폴더>/part<k>.onnx 와 part<k>.data(가중치)를 쓴다. 단어 시각에 쓰는 층의 출력(block8, block24)도 꺼낸다.
"""

from __future__ import annotations

import argparse
from pathlib import Path

import onnx

from encoder_graph import Precision, Shape, build_part
from official import FULL_FRAMES, load_model


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("out", type=Path)
    parser.add_argument("--frames", type=int, default=FULL_FRAMES)
    parser.add_argument("--splits", default="12,24,36", help="조각이 바뀌는 층")
    parser.add_argument("--bits", type=int, default=16, choices=[4, 8, 16])
    parser.add_argument("--block", type=int, default=32)
    parser.add_argument("--only", type=int, action="append", help="이 조각만 만든다")
    args = parser.parse_args()

    model = load_model()
    config, heads = model.config.encoder_config, model.config.alignment_head_config
    layers = config.num_hidden_layers
    weights = {name: value.numpy() for name, value in model.model.encoder.state_dict().items()}
    edges = [0, *(int(edge) for edge in args.splits.split(",") if edge), layers]
    shape = Shape(args.frames, config.hidden_size, config.num_attention_heads, config.num_mel_bins)
    args.out.mkdir(parents=True, exist_ok=True)
    for index, (start, stop) in enumerate(zip(edges, edges[1:])):
        if args.only and index not in args.only:
            continue
        part = build_part(
            weights, shape, range(start, stop), layers, config.rms_norm_eps, Precision(args.bits, args.block),
            taps=(heads.word_timestamp_layer, heads.word_boundary_layer),
        )  # fmt: skip
        path = args.out / f"part{index}.onnx"
        path.with_suffix(".data").unlink(missing_ok=True)
        onnx.save(part, path, save_as_external_data=True, location=f"part{index}.data", size_threshold=1024)
        size = path.with_suffix(".data").stat().st_size
        print(f"{path}: 블록 {start}~{stop - 1}, 노드 {len(part.graph.node)}개, 가중치 {size / 1e6:.0f} MB")


if __name__ == "__main__":
    main()
