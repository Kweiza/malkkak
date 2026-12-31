#!/usr/bin/env python3
"""두 엔진의 결과를 native/align 으로 합쳐 통합 정확도를 잰다.

    uv run python evaluate.py ami --split dev --seconds 900        # 값을 고를 때
    uv run python evaluate.py ami --split test --probs <폴더>       # 마지막에 한 번
    uv run python evaluate.py dialogs --folder <합성 대화 폴더>

세 가지를 견준다.
  실제        전사 엔진의 단어 + 화자 분리 엔진의 확률을 앱과 같은 코드로 합친 결과
  정답 구간   전사 엔진의 단어 + 정답 화자 구간. 화자 분리가 완벽할 때의 결과라 배정만의 오류가 남는다
  문맥 없이   실제와 같은 입력에서 단어마다 평균 확률이 가장 큰 화자를 고른다. native/align 을 쓰지 않는 기준선이다
"""

from __future__ import annotations

import argparse
import json
from concurrent.futures import ProcessPoolExecutor
from dataclasses import dataclass, field, replace
from pathlib import Path

import numpy as np

import aligner
from attribution_metrics import (
    UNPAIRED, ErrorCount, count_errors, cp_error, english_tokens, explode, korean_characters, map_speakers, match_words,
    speaker_errors, tcp_error,
)
from asr_bench import HOME
from recordings import FRAMES_PER_SECOND, Recording, load_ami, load_dialog, oracle_probs
from words import Word

AMI = {
    "dev": "ES2011a ES2011c IS1008a IS1008c TS3004a TS3004c IB4001 IB4010".split(),
    "test": [f"{group}{part}" for group in ("EN2002", "ES2004", "IS1009", "TS3003") for part in "abcd"],
}
VARIANTS = ("실제", "정답 구간", "문맥 없이")
OVERLAP_SHARE = 0.3  # 정답에서 둘 이상이 말한 시간이 단어의 이만큼을 넘으면 겹친 단어로 본다
NEAR_CHANGE = 0.5  # 다른 사람의 단어가 이 안에서 시작하면 화자 전환이나 겹침 둘레로 본다(초)
SHORT_REPLY = 2  # 앞뒤로 1초 넘게 쉰 말이 이 단어 수를 넘지 않으면 짧은 응답으로 본다(yeah, mm-hmm)


@dataclass
class Tally:
    """더할 수 있는 셈. 녹음마다 만들어 합친다."""

    cp: ErrorCount = field(default_factory=ErrorCount)
    tcp: ErrorCount = field(default_factory=ErrorCount)
    counts: dict[str, np.ndarray] = field(default_factory=dict)  # 이름 -> (맞은 수, 전체 수)

    def __add__(self, other: Tally) -> Tally:
        names = [*self.counts, *(n for n in other.counts if n not in self.counts)]
        none = np.zeros(2, dtype=int)
        return Tally(self.cp + other.cp, self.tcp + other.tcp,
                     {n: self.counts.get(n, none) + other.counts.get(n, none) for n in names})

    def percent(self, name: str) -> float:
        right, total = self.counts.get(name, (0, 0))
        return 100 * right / total if total else float("nan")


def cut_to(recording: Recording, seconds: float) -> Recording:
    return replace(
        recording,
        reference=[w for w in recording.reference if w.start < seconds],
        heard=[w for w in recording.heard if w.start < seconds],
        segments=[(a, min(b, seconds), s) for a, b, s in recording.segments if a < seconds],
        probs=recording.probs[: round(seconds * FRAMES_PER_SECOND)],
    )


def own_utterances(reference: list[Word], pause: float = 1.0) -> list[list[int]]:
    """화자마다 쉬는 자리에서 끊은 발화. 단어 번호의 묶음이고 시작 순이다. 다른 사람과 겹쳐도 끊기지 않는다."""
    utterances, latest = [], {}
    for i, word in enumerate(reference):
        last = latest.get(word.speaker)
        if last is None or word.start - reference[last[-1]].end > pause:
            last = latest[word.speaker] = []
            utterances.append(last)
        last.append(i)
    return utterances


def situations(reference: list[Word]) -> dict[str, np.ndarray]:
    """정답 단어마다 어떤 자리인지. reference 는 시작 시각 순이다."""
    n = len(reference)
    near, short = np.zeros(n, dtype=bool), np.zeros(n, dtype=bool)
    for i, word in enumerate(reference):
        for step in (-1, 1):
            j = i + step
            while 0 <= j < n and abs(reference[j].start - word.start) <= NEAR_CHANGE:
                near[i] |= reference[j].speaker != word.speaker
                j += step
    for utterance in own_utterances(reference):
        short[utterance] = len(utterance) <= SHORT_REPLY
    return {"다른 사람 말과 0.5초 안": near, "짧은 응답": short}


def loudest_speakers(heard: list[Word], probs: np.ndarray) -> list[Word]:
    """단어마다 그 동안의 평균 확률이 가장 큰 화자. 앞뒤 단어도, 늘어난 끝도 살피지 않는다."""
    out = []
    for word in heard:
        begin = int(word.start * FRAMES_PER_SECOND)
        frames = probs[begin : max(begin + 1, int(np.ceil(word.end * FRAMES_PER_SECOND)))]
        out.append(replace(word, speaker=int(frames.mean(0).argmax()) if len(frames) else None))
    return out


def score_words(
    recording: Recording, attributed: list[Word], marks: list[aligner.AttributedWord] | None = None
) -> dict[str, np.ndarray]:
    """정답 단어와 짝이 맞은 단어만으로 화자가 맞는지 센다. 잘못 들은 단어는 세지 않는다.

    marks 를 주면 확신 정도, 불확실, 겹침 표시가 맞는지도 센다.
    """
    reference = explode(recording.reference, english_tokens)
    owners = [i for i, word in enumerate(recording.heard) for _ in english_tokens(word.text)]
    pairs = match_words(reference, explode(recording.heard, english_tokens))
    words = [attributed[owners[j]] for _, j in pairs]
    truth = [reference[i].speaker for i, _ in pairs]
    names = map_speakers(list(zip(truth, (w.speaker for w in words))))
    right = np.array([names.get(w.speaker) == t for w, t in zip(words, truth)])

    truth_probs = oracle_probs(recording.segments, len(recording.probs) + 10 * FRAMES_PER_SECOND)
    talking = truth_probs.sum(1)
    column = {name: i for i, name in enumerate(sorted({s for _, _, s in recording.segments}))}
    span = lambda w: slice(int(w.start * FRAMES_PER_SECOND), int(max(w.end, w.start + 0.05) * FRAMES_PER_SECOND))
    together = np.array([np.mean(talking[span(w)] > 1) > OVERLAP_SHARE for w in words])
    # 정답 RTTM 은 전사 정답의 말을 다 담고 있지 않다. 빠진 자리에서는 정답 구간을 넣어도 맞힐 수 없다
    covered = np.array([t in column and truth_probs[span(w), column[t]].any() for w, t in zip(words, truth)])

    groups = {"모든 단어": np.ones(len(words), dtype=bool), "겹친 말": together, "겹치지 않은 말": ~together,
              "정답 구간에 든 단어": covered}
    groups |= {name: mask[[i for i, _ in pairs]] for name, mask in situations(reference).items()}
    counts = {"정답과 짝지은 단어": np.array([len(pairs), len(reference)]), "화자 모름 비율": unknown_share(words)}
    if marks is not None:
        paired = [marks[owners[j]] for _, j in pairs]
        flagged = np.array([w.overlapped for w in paired])
        uncertain = np.array([w.uncertain for w in paired])
        confidence = np.array([w.confidence for w in paired])
        groups |= {"확실": ~uncertain, "불확실": uncertain}
        edges = (0, 0.5, 0.7, 0.9, 0.95, 1.01)
        groups |= {f"확신 {a:.2f}~{min(b, 1):.2f}": (confidence >= a) & (confidence < b) for a, b in zip(edges, edges[1:])}
        counts["불확실 비율"] = uncertain_share(paired)
        counts["겹침 표시 정밀도"] = np.array([(flagged & together).sum(), flagged.sum()])
        counts["겹침 표시 재현율"] = np.array([(flagged & together).sum(), together.sum()])
    counts |= {name: np.array([right[mask].sum(), mask.sum()]) for name, mask in groups.items()}
    return counts


def unknown_share(words: list[Word]) -> np.ndarray:
    return np.array([sum(w.speaker is None for w in words), len(words)])


def uncertain_share(marks: list[aligner.AttributedWord]) -> np.ndarray:
    return np.array([sum(w.uncertain for w in marks), len(marks)])


def evaluate(recording: Recording, tokenize, changes: dict) -> tuple[str, dict[str, Tally], ErrorCount, dict]:
    reference = explode(recording.reference, tokenize)
    english = tokenize is english_tokens
    tallies, speakers = {}, {}
    for variant in VARIANTS:
        if variant == "문맥 없이":
            marks, words = None, loudest_speakers(recording.heard, recording.probs)
        else:
            probs = recording.probs if variant == "실제" else oracle_probs(recording.segments, len(recording.probs))
            marks = aligner.attribute(recording.heard, probs, aligner.default_config(**changes)).words
            words = [w.word for w in marks]
        hypothesis = explode(words, tokenize)
        cp, mapping = cp_error(reference, hypothesis)
        if english:
            counts = score_words(recording, words, marks)
        else:
            counts = {"화자 모름 비율": unknown_share(words)} | ({"불확실 비율": uncertain_share(marks)} if marks else {})
            speakers[variant] = speaker_errors(reference, hypothesis, mapping)
        tallies[variant] = Tally(cp, tcp_error(reference, hypothesis), counts)
    heard = [w.text for w in explode(recording.heard, tokenize)]
    blind = count_errors([reference[i].text for utterance in own_utterances(reference) for i in utterance], heard)
    return recording.name, tallies, blind, speakers


def _load_and_evaluate(job) -> tuple:
    load, arguments, seconds, tokenize, changes = job
    recording = load(*arguments)
    if seconds:
        if len(recording.probs) < seconds * FRAMES_PER_SECOND * 0.99 and recording.heard[-1].end > seconds:
            raise ValueError(f"{recording.name}: 확률이 {len(recording.probs) / FRAMES_PER_SECOND:.0f}초뿐이다")
        recording = cut_to(recording, seconds)
    return evaluate(recording, tokenize, changes) + (len(recording.probs) / FRAMES_PER_SECOND,)


def report(results: list[tuple], unit: str, tcp_name: str) -> str:
    lines = [f"| 녹음 | 분 | 화자 무시 {unit} | " + " | ".join(f"{v} cp{unit} | {v} {tcp_name}" for v in VARIANTS[:2]) + " |",
             "|---|" + "---:|" * 6]
    for name, tallies, blind, _, seconds in results:
        cells = [f"{tallies[v].cp.rate:.2f} | {tallies[v].tcp.rate:.2f}" for v in VARIANTS[:2]]
        lines.append(f"| {name} | {seconds / 60:.1f} | {blind.rate:.2f} | " + " | ".join(cells) + " |")
    totals = {v: sum((r[1][v] for r in results), Tally()) for v in VARIANTS}
    blind = sum((r[2] for r in results), ErrorCount())
    lines += ["", f"합계 {sum(r[4] for r in results) / 3600:.2f}시간, 정답 {blind.length}, 화자 무시 {unit} {blind.rate:.2f}%", "",
              "| 지표(%) | " + " | ".join(VARIANTS) + " |", "|---|" + "---:|" * len(VARIANTS)]
    row = lambda name, value: lines.append(f"| {name} | " + " | ".join(value(totals[v]) for v in VARIANTS) + " |")
    for name, pick in ((f"cp{unit}", lambda t: t.cp), (tcp_name, lambda t: t.tcp)):
        row(name, lambda t: f"{pick(t).rate:.2f}")
        row(f"{name} 빠짐 / 더함 / 바뀜", lambda t: " / ".join(
            f"{100 * n / pick(t).length:.2f}" for n in (pick(t).deletions, pick(t).insertions, pick(t).substitutions)))
    for name in totals[VARIANTS[0]].counts:
        row(name, lambda t: f"{t.percent(name):.2f} ({t.counts[name][1]})" if name in t.counts else "-")
    if any(r[3] for r in results):
        lines += ["", "화자별 CER(%)", "", "| 대화 | 화자 | 글자 | " + " | ".join(VARIANTS) + " |", "|---|---|" + "---:|" * 4]
        together = {v: {} for v in VARIANTS}
        for v in VARIANTS:
            for speaker, errors in ((s, e) for r in results for s, e in r[3][v].items()):
                together[v][speaker] = together[v].get(speaker, ErrorCount()) + errors
        for name, speakers in [(r[0], r[3]) for r in results] + [("합계", together)]:
            for speaker in sorted(speakers[VARIANTS[0]], key=lambda s: (s == UNPAIRED, s)):
                each = [speakers[v][speaker] for v in VARIANTS]
                cells = " | ".join(f"더함 {e.insertions}자" if speaker == UNPAIRED else f"{e.rate:.2f}" for e in each)
                lines.append(f"| {name} | {speaker} | {each[0].length} | {cells} |")
    return "\n".join(lines)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("source", choices=("ami", "dialogs"))
    parser.add_argument("--split", choices=("dev", "test"), default="dev")
    parser.add_argument("--probs", type=Path, help="화자 분리 결과 폴더. 없으면 datasets/align/ami-<split>/diar")
    parser.add_argument("--folder", type=Path, help="합성 대화 폴더")
    parser.add_argument("--seconds", type=float, default=0, help="녹음마다 앞에서 이만큼만 본다")
    parser.add_argument("--set", action="append", default=[], metavar="이름=값", help="배정 값 바꾸기")
    parser.add_argument("--jobs", type=int, default=4)
    args = parser.parse_args()

    changes = {name: json.loads(value) for name, value in (item.split("=") for item in args.set)}
    if args.source == "ami":
        probs = args.probs or HOME / f"datasets/align/ami-{args.split}/diar"
        jobs = [(load_ami, (HOME, args.split, m, probs), args.seconds, english_tokens, changes) for m in AMI[args.split]]
        names = ("WER", "tcpWER")
    else:
        dialogs = sorted(p.stem for p in (args.folder / "audio").glob("*.wav"))
        jobs = [(load_dialog, (args.folder, d), args.seconds, korean_characters, changes) for d in dialogs]
        names = ("CER", "tcpCER")
    with ProcessPoolExecutor(args.jobs) as pool:
        print(report(list(pool.map(_load_and_evaluate, jobs)), *names))


if __name__ == "__main__":
    main()
