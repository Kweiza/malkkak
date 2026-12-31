#!/usr/bin/env python3
"""FLEURS Korean 으로 여러 사람 대화를 합성한다. 소리와 정답(차례, 화자, 글)을 함께 쓴다.

    uv run python make_dialogs.py --split test --embeddings test.npz --transcripts test.jsonl --out <폴더>

화자는 fleurs_speakers 로 가른 묶음이다. 발화 하나는 한 번만 쓴다.
"""

from __future__ import annotations

import argparse
import json
from collections import defaultdict
from pathlib import Path

import numpy as np
import soundfile

from asr_bench import fleurs_audio, load_fleurs, load_run
from fleurs_dialogs import RATE, cut, plan, render
from fleurs_speakers import ambiguous_share, group_speakers, load_genders, other_gender, separation
from words import Word

THRESHOLD = 0.5  # 개발 묶음의 같은 성별 쌍에서 두 봉우리(0.25, 0.83) 사이의 골
SMALLEST = 5  # 발화가 이보다 적은 묶음은 쓰지 않는다
SEEDS = {"dev": 100, "test": 200}
CAST = (2, 3, 4)  # 대화마다 차례로 쓰는 사람 수


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--split", choices=SEEDS, required=True)
    parser.add_argument("--embeddings", type=Path, required=True)
    parser.add_argument("--transcripts", type=Path, required=True, help="발화 하나씩 돌린 전사(JSONL)")
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--dialogs", type=int, default=9)
    parser.add_argument("--minutes", type=float, default=4)
    args = parser.parse_args()
    if args.out.exists() and any(args.out.iterdir()):
        parser.error(f"{args.out} 가 비어 있지 않다. 옛 소리로 만든 전사와 확률이 새 소리에 섞이지 않게 빈 폴더를 준다")

    saved = np.load(args.embeddings)
    row = {name: i for i, name in enumerate(saved["names"])}
    utterances = [u for u in load_fleurs(args.split) if u.file in row]
    order = [row[u.file] for u in utterances]
    whole = saved["whole"][order]
    genders = load_genders(args.split)
    different = other_gender(utterances, genders)
    groups = group_speakers(whole, different, THRESHOLD)
    sizes = np.bincount(groups)
    own, between = separation(whole, groups, SMALLEST)
    print(f"{args.split}: 발화 {len(utterances)}, 묶음 크기 {sorted(sizes[1:].tolist(), reverse=True)}")
    print(f"두 봉우리 사이(0.45~0.6)에 든 쌍 {100 * ambiguous_share(whole, different, 0.45, 0.6):.1f}%, "
          f"제 묶음 중심과의 유사도 1% 지점 {own:.2f}, 다른 묶음 중심끼리 최대 {between:.2f}")

    heard = load_run(args.transcripts)
    material = defaultdict(list)
    for utterance, group in zip(utterances, groups):
        words = [Word(w.text, w.start_ms / 1000, w.end_ms / 1000) for w in heard[utterance.file].words]
        if words and sizes[group] >= SMALLEST:
            name = f"{genders[utterance.file][0]}{group:02d}"
            material[name] += cut(utterance.file, utterance.text, words, utterance.samples / RATE)

    rng = np.random.default_rng(SEEDS[args.split])
    (args.out / "audio").mkdir(parents=True, exist_ok=True)
    audio = lambda name: soundfile.read(fleurs_audio(by_file[name], args.split), dtype="float32")[0]
    by_file = {u.file: u for u in utterances}
    seconds = args.minutes * 60
    for number in range(args.dialogs):
        size = CAST[number % len(CAST)]
        spoken = {s: sum(c.end - c.begin for c in chunks) for s, chunks in material.items()}
        # 남은 말이 많은 사람일수록 자주 뽑는다. 가장 많은 둘만 되풀이하지 않으려고 추첨한다
        ready = sorted(s for s in spoken if spoken[s] >= seconds / size / 2)
        if len(ready) < size:
            print(f"말이 모자라 {number}개에서 멈춘다")
            break
        weight = np.array([spoken[s] for s in ready])
        cast = sorted(rng.choice(ready, size, replace=False, p=weight / weight.sum()).tolist())
        turns = plan({s: material[s] for s in cast}, rng, seconds)
        used = {turn.chunk for turn in turns}
        for speaker in cast:
            material[speaker] = [c for c in material[speaker] if c not in used]
        name = f"{args.split}-{number + 1:02d}-{size}spk"
        soundfile.write(args.out / "audio" / f"{name}.wav", render(turns, audio, rng), RATE, subtype="PCM_16")
        record = [{"speaker": t.speaker, "text": t.chunk.text, "start": t.start, "end": t.end, "file": t.chunk.file} for t in turns]
        (args.out / "audio" / f"{name}.json").write_text(json.dumps({"turns": record}, ensure_ascii=False, indent=1))
        length = max(t.end for t in turns)
        together = sum(max(0.0, a.end - b.start) for a, b in zip(turns, turns[1:]))
        print(f"{name}: {length / 60:.1f}분, 차례 {len(turns)}, 겹친 시간 {100 * together / length:.1f}%, 화자 {' '.join(cast)}")


if __name__ == "__main__":
    main()
