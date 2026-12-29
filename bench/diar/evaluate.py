#!/usr/bin/env python3
"""공식 추론과 네이티브 추론을 견준다: 프레임 확률 차이와 DER(겹친 말 포함, collar 0 초).

  evaluate.py --reference DIR --native DIR [--rttm DIR] [--json out.json]

이름이 같은 <이름>.npy(공식)와 <이름>.f32(네이티브)를 짝짓는다. RTTM 은 이름의 첫 점 앞부분으로 찾는다.
한쪽에만 있는 파일이 있으면 표본이 달라지므로 멈춘다(--partial 이면 겹치는 것만).
"""
import argparse
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import numpy as np
from der import Score, load_rttm, score, segments_from_probs

THRESHOLD = 0.5


def names(folder, suffix):
    return {f[: -len(suffix)] for f in os.listdir(folder) if f.endswith(suffix)}


def compare(reference, native):
    if reference.shape != native.shape:
        raise SystemExit(f"프레임 수가 다르다: 공식 {reference.shape}, 네이티브 {native.shape}")
    diff = np.abs(reference - native)
    return {
        "frames": int(reference.shape[0]),
        "max_diff": float(diff.max()),
        "mean_diff": float(diff.mean()),
        "over_0.01": int((diff > 0.01).sum()),
        "decision_flips": int(((reference > THRESHOLD) != (native > THRESHOLD)).sum()),
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--reference", required=True)
    ap.add_argument("--native", required=True)
    ap.add_argument("--rttm")
    ap.add_argument("--json")
    ap.add_argument("--partial", action="store_true")
    args = ap.parse_args()

    ref_names = {n for n in names(args.reference, ".npy") if not n.endswith(".mel")}
    nat_names = names(args.native, ".json")  # .json 은 추론이 끝까지 간 뒤에만 생긴다
    if ref_names != nat_names and not args.partial:
        raise SystemExit(f"짝이 안 맞는다: {sorted(ref_names ^ nat_names)}")
    common = sorted(ref_names & nat_names)
    if not common:
        raise SystemExit("견줄 파일이 없다")

    rows, ref_total, nat_total = [], Score(), Score()
    weighted, weights = 0.0, set()
    for name in common:
        reference = np.load(os.path.join(args.reference, name + ".npy"))
        native = np.fromfile(os.path.join(args.native, name + ".f32"), np.float32)
        native = native.reshape(-1, reference.shape[1])
        with open(os.path.join(args.native, name + ".json")) as f:
            run = json.load(f)
        with open(os.path.join(args.reference, name + ".json")) as f:
            if json.load(f)["preset"] != run["preset"]:
                raise SystemExit(f"{name}: 공식과 네이티브의 스트리밍 설정이 다르다")
        weights.add(run["weight_type"])
        row = {"name": name, "minutes": run["audio_seconds"] / 60, **compare(reference, native)}
        row["peak_rss_mib"] = run["peak_rss_mib"]
        weighted += row["mean_diff"] * row["frames"]
        if args.rttm:
            truth = load_rttm(os.path.join(args.rttm, name.split(".")[0] + ".rttm"))
            a = score(truth, segments_from_probs(reference), run["audio_seconds"])
            b = score(truth, segments_from_probs(native), run["audio_seconds"])
            ref_total, nat_total = ref_total + a, nat_total + b
            row["reference"], row["native"] = a.rates(), b.rates()
            row["speakers"] = [a.ref_speakers, a.hyp_speakers, b.hyp_speakers]
        rows.append(row)

    head = "| 녹음 | 분 | 최대 차이 | 평균 차이 | 판정 바뀜 |"
    rule = "|---|---:|---:|---:|---:|"
    if args.rttm:
        head += " 공식 DER | 네이티브 DER | 화자 수(정답/공식/네이티브) |"
        rule += "---:|---:|---:|"
    print(head + "\n" + rule)
    for r in rows:
        line = (f"| {r['name'].split('.')[0]} | {r['minutes']:.1f} | {r['max_diff']:.2e} "
                f"| {r['mean_diff']:.2e} | {r['decision_flips']} |")
        if args.rttm:
            line += (f" {r['reference']['der']:.3f} | {r['native']['der']:.3f} "
                     f"| {'/'.join(map(str, r['speakers']))} |")
        print(line)
    frames = sum(r["frames"] for r in rows)
    summary = {
        "weight_type": "/".join(sorted(weights)),
        "files": len(rows),
        "hours": sum(r["minutes"] for r in rows) / 60,
        "max_diff": max(r["max_diff"] for r in rows),
        "mean_diff": weighted / frames,
        "decision_flips": sum(r["decision_flips"] for r in rows),
        "decisions": frames * 8,
        "peak_rss_mib": max(r["peak_rss_mib"] for r in rows),
    }
    if args.rttm:
        summary["reference"], summary["native"] = ref_total.rates(), nat_total.rates()
        summary["der_increase"] = summary["native"]["der"] - summary["reference"]["der"]
    print(json.dumps(summary, indent=1))
    if args.json:
        with open(args.json, "w") as f:
            json.dump({"summary": summary, "rows": rows}, f, ensure_ascii=False, indent=1)


if __name__ == "__main__":
    main()
