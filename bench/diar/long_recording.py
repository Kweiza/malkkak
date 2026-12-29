#!/usr/bin/env python3
"""긴 녹음에서 화자 번호가 끝까지 같은 사람을 가리키는지 본다.

  long_recording.py --probs DIR --rttm DIR [--minutes 30] [--window 300]

녹음 전체에서 정한 짝(정답 화자 - 출력 채널) 하나로 창마다 맞춰 보고, 그 창에서만 따로 정한
가장 좋은 짝과 견준다. 화자 번호가 도중에 바뀌거나 초기화되면 두 값이 벌어진다.
"""
import argparse
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import numpy as np
from der import FRAME_SECONDS, load_rttm
from scipy.optimize import linear_sum_assignment


def reference_frames(segments, frames):
    speakers = sorted({s for _, _, s in segments})
    out = np.zeros((frames, len(speakers)), bool)
    for a, b, s in segments:
        out[round(a / FRAME_SECONDS) : round(b / FRAME_SECONDS), speakers.index(s)] = True
    return out


def matched(ref, hyp, pairs):
    return sum(int((ref[:, i] & hyp[:, j]).sum()) for i, j in pairs)


def best_pairs(ref, hyp):
    shared = ref.astype(np.float32).T @ hyp.astype(np.float32)
    return list(zip(*linear_sum_assignment(-shared)))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--probs", required=True)
    ap.add_argument("--rttm", required=True)
    ap.add_argument("--minutes", type=float, default=30)
    ap.add_argument("--window", type=float, default=300)
    args = ap.parse_args()

    print("| 녹음 | 분 | 창 수 | 전체 짝으로 맞은 시간 | 창마다 다시 짝지은 시간 | 차이 | 최대 메모리 MiB |")
    print("|---|---:|---:|---:|---:|---:|---:|")
    checked = 0
    for f in sorted(os.listdir(args.probs)):
        if not f.endswith(".json"):
            continue
        with open(os.path.join(args.probs, f)) as h:
            run = json.load(h)
        name = f[: -len(".json")]
        if run["audio_seconds"] < args.minutes * 60:
            continue
        hyp = np.fromfile(os.path.join(args.probs, name + ".f32"), np.float32).reshape(-1, 8) > 0.5
        ref = reference_frames(load_rttm(os.path.join(args.rttm, name.split(".")[0] + ".rttm")), len(hyp))
        whole = best_pairs(ref, hyp)
        step = round(args.window / FRAME_SECONDS)
        kept = rematched = 0
        windows = range(0, len(hyp), step)
        for at in windows:
            r, h = ref[at : at + step], hyp[at : at + step]
            kept += matched(r, h, whole)
            rematched += matched(r, h, best_pairs(r, h))
        checked += 1
        print(f"| {name.split('.')[0]} | {run['audio_seconds'] / 60:.1f} | {len(windows)} "
              f"| {kept * FRAME_SECONDS:.1f} s | {rematched * FRAME_SECONDS:.1f} s "
              f"| {100 * (rematched - kept) / max(rematched, 1):.2f} % | {run['peak_rss_mib']:.0f} |")
    if not checked:
        raise SystemExit(f"{args.minutes} 분이 넘는 녹음이 없다")


if __name__ == "__main__":
    main()
