#!/usr/bin/env python3
"""GGUF 가중치 검사.

  official model.safetensors BF16.gguf
      GGUF 의 가중치가 공식 체크포인트의 값과 비트까지 같은가. 이름이 달라 값으로 찾는다.
  same A.gguf B.gguf
      두 파일의 텐서가 바이트까지 같은가
  fp16 BF16.gguf F16.gguf
      BF16 -> FP16 변환에서 Inf/NaN, 넘침(|w| > 65504), 0 으로 사라짐,
      비정규수(|w| < 2^-14)로 자릿수를 잃은 값, 가장 큰 오차를 센다.

uv run --project reference/asr python scripts/asr/check_gguf.py fp16 a-BF16.gguf a-F16.gguf
"""

from __future__ import annotations

import hashlib
import json
import struct
import sys

import numpy as np
from gguf import GGMLQuantizationType, GGUFReader

FP16_MAX = 65504.0
FP16_MIN_NORMAL = 2.0**-14


def tensors(path: str) -> dict:
    return {tensor.name: tensor for tensor in GGUFReader(path).tensors}


def bf16_to_float32(tensor) -> np.ndarray:
    raw = np.frombuffer(tensor.data.tobytes(), dtype=np.uint16)
    return (raw.astype(np.uint32) << 16).view(np.float32)


def official(path_safetensors: str, path_gguf: str) -> int:
    def digest(bf16: np.ndarray) -> tuple[int, bytes]:
        return bf16.size, hashlib.sha256(bf16.tobytes()).digest()

    raw = np.memmap(path_safetensors, dtype=np.uint8, mode="r")
    (header_bytes,) = struct.unpack("<Q", raw[:8].tobytes())
    header = json.loads(raw[8 : 8 + header_bytes].tobytes())
    known, unused = {}, set()
    for name, info in header.items():
        if name == "__metadata__" or info["dtype"] != "BF16":
            continue
        begin, end = (8 + header_bytes + offset for offset in info["data_offsets"])
        known.setdefault(digest(np.frombuffer(raw[begin:end].tobytes(), dtype=np.uint16)), []).append(name)
        unused.add(name)

    unknown, matched = [], 0
    for name, tensor in tensors(path_gguf).items():
        if tensor.tensor_type == GGMLQuantizationType.BF16:
            bf16 = np.frombuffer(tensor.data.tobytes(), dtype=np.uint16)
        else:  # F32 로 넓혀 둔 텐서. 아래 16비트가 0 이어야 BF16 에서 온 값이다.
            wide = np.frombuffer(tensor.data.tobytes(), dtype=np.uint32)
            bf16 = (wide >> 16).astype(np.uint16) if not (wide & 0xFFFF).any() else wide.astype(np.uint16)[:0]
        names = known.get(digest(bf16), [])
        if names:
            matched += 1
            unused.difference_update(names)
        else:
            unknown.append(name)
    print(f"공식 가중치와 비트까지 같은 텐서: {matched}개")
    print(f"공식 체크포인트에서 못 찾은 GGUF 텐서: {unknown}")
    print(f"GGUF 에 없는 공식 텐서: {len(unused)}개 {sorted(unused)[:6]}")
    return 0 if set(unknown) <= {"frontend.mel_filterbank", "frontend.window"} else 1


def same(path_a: str, path_b: str) -> int:
    a, b = tensors(path_a), tensors(path_b)
    if a.keys() != b.keys():
        print(f"텐서 이름이 다르다: {sorted(a.keys() ^ b.keys())[:5]}")
        return 1
    different = [
        name
        for name in a
        if a[name].tensor_type != b[name].tensor_type or not np.array_equal(a[name].data, b[name].data)
    ]
    print(f"텐서 {len(a)}개 가운데 다른 것 {len(different)}개 {different[:5]}")
    return 1 if different else 0


def fp16(path_bf16: str, path_f16: str) -> int:
    source, converted = tensors(path_bf16), tensors(path_f16)
    totals = dict.fromkeys(["값", "Inf/NaN(원본)", "넘침", "Inf/NaN(변환)", "0 으로 사라짐", "비정규수"], 0)
    kept_f32, worst_abs, worst_rel, largest = 0, (0.0, ""), (0.0, ""), (0.0, "")
    for name, tensor in source.items():
        other = converted[name]
        if tensor.tensor_type != GGMLQuantizationType.BF16:
            kept_f32 += 1
            if other.tensor_type != tensor.tensor_type or not np.array_equal(tensor.data, other.data):
                print(f"BF16 이 아닌 텐서가 달라졌다: {name}")
                return 1
            continue
        if other.tensor_type != GGMLQuantizationType.F16:
            print(f"F16 이 아니다: {name} {other.tensor_type.name}")
            return 1
        want = bf16_to_float32(tensor)
        got = np.frombuffer(other.data.tobytes(), dtype=np.float16).astype(np.float32)
        if not np.array_equal(got, want.astype(np.float16).astype(np.float32)):
            print(f"가장 가까운 FP16 값이 아니다: {name}")
            return 1
        magnitude = np.abs(want)
        totals["값"] += want.size
        totals["Inf/NaN(원본)"] += int(np.count_nonzero(~np.isfinite(want)))
        totals["넘침"] += int(np.count_nonzero(magnitude > FP16_MAX))
        totals["Inf/NaN(변환)"] += int(np.count_nonzero(~np.isfinite(got)))
        totals["0 으로 사라짐"] += int(np.count_nonzero((want != 0) & (got == 0)))
        totals["비정규수"] += int(np.count_nonzero((magnitude > 0) & (magnitude < FP16_MIN_NORMAL)))
        error = np.abs(want - got)
        worst_abs = max(worst_abs, (float(error.max()), name))
        normal = magnitude >= FP16_MIN_NORMAL
        if normal.any():
            worst_rel = max(worst_rel, (float((error[normal] / magnitude[normal]).max()), name))
        largest = max(largest, (float(magnitude.max()), name))
    for label, count in totals.items():
        print(f"{label}: {count:,} ({count / totals['값']:.4%})")
    print(f"F32 로 남긴 텐서: {kept_f32}개")
    print(f"가장 큰 |w|: {largest[0]:.4f} ({largest[1]})")
    print(f"가장 큰 절대 오차: {worst_abs[0]:.3e} ({worst_abs[1]})")
    print(f"정규수 범위의 가장 큰 상대 오차: {worst_rel[0]:.3e}")
    bad = totals["넘침"] + totals["Inf/NaN(변환)"] + totals["Inf/NaN(원본)"]
    print("통과" if bad == 0 else "실패")
    return 0 if bad == 0 else 1


if __name__ == "__main__":
    commands = {"official": official, "same": same, "fp16": fp16}
    if len(sys.argv) != 4 or sys.argv[1] not in commands:
        sys.exit(__doc__)
    sys.exit(commands[sys.argv[1]](sys.argv[2], sys.argv[3]))
