#!/usr/bin/env python3
"""긴 음성을 자르는 자리가 전사를 얼마나 망치는지, 다르게 자르거나 다시 들으면 나아지는지 잰다.

  uv run --project bench/asr python bench/asr/cut_study.py <출력 폴더> loss tune-tight tune-joined tune-ami
  uv run --project bench/asr python bench/asr/cut_study.py <출력 폴더> methods tune-tight tune-joined
  uv run --project bench/asr python bench/asr/cut_study.py <출력 폴더> judge judge-tight judge-joined judge-ami

loss      자른 자리가 만드는 오류의 몫(고쳐서 얻을 수 있는 최대치)
methods   방법을 모두 견준다. 고르는 묶음에서만 쓴다
judge     고른 방법만 공식 자르기와 견준다

묶음(고르는 것은 tune-, 판정하는 것은 judge-)
  *-joined  FLEURS 발화를 그대로 이은 것. 발화 사이에 쉼이 있다
  *-tight   말 앞뒤를 0.05초만 남기고 이은 것. 쉼이 거의 없다
  *-ami     AMI 실제 영어 회의
  judge-tight12  docs/ACCURACY_REPORT.md 「긴 음성」의 tight-12min. judge-tight 의 앞부분과 같은 발화다

mg-asr 의 결과는 출력 폴더의 heard-*.db 에 적어 두고 다시 쓴다. 엔진이나 모델이 바뀌면 새로 만든다.
"""

from __future__ import annotations

import hashlib
import json
import os
import sys
from dataclasses import dataclass
from functools import cached_property
from pathlib import Path

import numpy as np
import soundfile
from rapidfuzz.distance import Levenshtein

import pieces as P
from longform import expected_words
from make_longform import joinable, one_per_sentence, write_joined
from metrics import NORMALIZED, SPACED, normalize
from runs import HOME, Transcript, Utterance, Word, fleurs_audio, load_fleurs
from score import paired_difference, table

sys.path.append(str(Path(__file__).resolve().parents[1] / "align"))
from words import load_ami_words  # noqa: E402

REPO = Path(__file__).resolve().parents[2]
AMI = HOME / "datasets/ami"
TUNE_MEETINGS = ["ES2011a", "IS1008a", "TS3004a", "IS1008c", "ES2011c", "IB4001"]
JUDGE_MEETINGS = [f"{series}{part}" for series in ("EN2002", "ES2004", "IS1009", "TS3003") for part in "abcd"]
MADE = {"judge-joined": "joined-60min", "judge-tight12": "tight-12min"}  # make_longform.py 가 이미 만든 것
NEAR_MS = 5000  # 자른 자리의 몫으로 보는 거리
WHOLE_LOSS = 12  # 이만큼 또는 그 넘게 잇달아 새로 빠지면 발화가 통째로 빠진 것으로 본다(글자)

CHOSEN = P.Rehearing(pause=0.15, reach=6.0, margin=4.0)
GAP_SECONDS = 3.0
JUDGED = ["다시 듣기: 쉼 0.15초 미만, 문장 끝까지(6초)", "빈 구간 다시 듣기: 3초"]


@dataclass(frozen=True)
class Audio:
    """긴 음성 하나와 정답. 정답은 한국어면 글자, 영어면 단어로 센다."""

    path: Path
    language: str
    reference: list[str]
    block: np.ndarray  # 정답 하나하나가 든 묶음(발화, 회의면 1분)의 번호. 구간을 낼 때 이 단위로 뽑는다
    turns: list[int]  # 정답에서 말하는 사람이 바뀌는 자리(샘플)
    alone: list[Word] | None  # 발화를 하나씩 따로 돌린 단어. 회의에는 없다
    seconds: np.ndarray | None = None  # 회의의 정답 단어가 시작하는 시각
    scored: tuple[float, float] = (0.0, np.inf)  # 이 사이(ms)의 단어만 채점한다

    @cached_property
    def samples(self) -> np.ndarray:
        return soundfile.read(self.path, dtype="int16")[0]

    def units(self, words: list[Word]) -> tuple[list[str], np.ndarray]:
        """단어들을 정답과 견줄 단위로 편 것과 그 시각(ms)."""
        condition = SPACED if self.language == "en" else NORMALIZED
        first, last = self.scored
        found = [
            (unit, P.middle(word))
            for word in words
            if first <= P.middle(word) <= last
            for unit in units_of(normalize(word.text, condition), self.language)
        ]
        return [unit for unit, _ in found], np.array([at for _, at in found])

    def errors(self, words: list[Word]) -> np.ndarray:
        """정답 하나하나의 오류 수. 더해진 것은 바로 앞의 것에 센다."""
        out = np.zeros(len(self.reference))
        for op in Levenshtein.opcodes(self.reference, self.units(words)[0]):
            if op.tag in ("replace", "delete"):
                out[op.src_start : op.src_end] += 1
            elif op.tag == "insert":
                out[max(0, op.src_start - 1)] += op.dest_end - op.dest_start
        return out

    def missing(self, words: list[Word]) -> np.ndarray:
        """정답 하나하나가 아예 빠졌는지(0 이나 1)."""
        out = np.zeros(len(self.reference))
        for op in Levenshtein.opcodes(self.reference, self.units(words)[0]):
            if op.tag == "delete":
                out[op.src_start : op.src_end] = 1
        return out

    def times(self) -> np.ndarray:
        """정답 하나하나의 시각(ms). 한국어는 따로 돌린 단어의 시각에서 옮긴다."""
        if self.seconds is not None:
            return self.seconds * 1000
        heard, at = self.units(self.alone)
        out = np.full(len(self.reference), np.nan)
        for op in Levenshtein.opcodes(self.reference, heard):
            same = min(op.src_end - op.src_start, op.dest_end - op.dest_start)
            out[op.src_start : op.src_start + same] = at[op.dest_start : op.dest_start + same]
        known = ~np.isnan(out)
        return np.interp(np.arange(len(out)), np.flatnonzero(known), out[known])


def made_audio(path: Path, alone: dict[str, Transcript] | None = None) -> Audio:
    """발화를 이어 만든 한국어 음성. 이은 자리와 정답은 옆의 .json 에 있다. alone 은 발화를 하나씩 따로 돌린 것이다."""
    segments = json.loads(path.with_suffix(".json").read_text())
    texts = [units_of(normalize(segment["text"], NORMALIZED), "ko") for segment in segments]
    return Audio(
        path,
        "ko",
        [unit for text in texts for unit in text],
        np.repeat(np.arange(len(texts)), [len(text) for text in texts]),
        [segment["begin_sample"] for segment in segments[1:]],
        expected_words(segments, alone) if alone else None,
    )


def units_of(text: str, language: str) -> list[str]:
    return text.split() if language == "en" else list(text.replace(" ", ""))


def whole_losses(more: np.ndarray, errors: np.ndarray) -> np.ndarray:
    """따로 돌린 것보다 늘어난 오류 more 가운데 발화가 통째로 빠진 자리인지."""
    lost = np.zeros(len(more), bool)
    at = 0
    while at < len(more):
        end = at
        while end < len(more) and (more[end] > 0 or (more[end] == 0 and errors[end] > 0)):
            end += 1
        if more[at:end].sum() >= WHOLE_LOSS:
            lost[at:end] = True
        at = max(end, at + 1)
    return lost


class Study:
    def __init__(self, out: Path) -> None:
        out.mkdir(parents=True, exist_ok=True)
        self.out = out
        cli = Path(os.environ.get("MG_ASR_CLI", REPO / "native/asr/build/host/mg-asr"))
        model = HOME / "models/cohere-transcribe-2.0/gguf/cohere-transcribe-2.0-Q8_0.gguf"
        engine = hashlib.sha256()
        for binary in [cli, *sorted(cli.parent.glob("libmalgyeol_asr.*"))]:
            engine.update(binary.read_bytes())
        cache = out / f"heard-{engine.hexdigest()[:12]}.db"
        self.listener = P.Listener(cli, model, os.environ.get("BACKEND", "metal"), cache)

    def _alone(self, utterances: list[Utterance], split: str) -> dict[str, Transcript]:
        """발화를 하나씩 따로 돌린 결과"""
        paths = [fleurs_audio(utterance, split) for utterance in utterances]
        heard = self.listener.hear_all([(path, (0, soundfile.info(path).frames)) for path in paths], "ko")
        return {
            path.name: Transcript(path.name, " ".join(word.text for word in words), words, {})
            for path, words in zip(paths, heard, strict=True)
        }

    def fleurs(self, name: str) -> Audio:
        purpose, layout = name.split("-")
        splits = ("test",) if purpose == "judge" else ("dev", "train")
        chosen = {split: one_per_sentence(load_fleurs(split)) for split in splits}
        alone = {split: self._alone(utterances, split) for split, utterances in chosen.items()}
        if name in MADE:
            path = HOME / "datasets/asr-longform" / f"{MADE[name]}.wav"
        else:
            path = self.out / f"{name}.wav"
        if not path.exists():
            parts = [part for split in splits for part in joinable(chosen[split], alone[split], split)[layout == "tight"]]
            # 고르는 두 묶음에 같은 발화가 들지 않게 하나는 뒤에서부터 채운다
            write_joined(path, parts[::-1] if name == "tune-tight" else parts, 60 if purpose == "tune" else None)
        return made_audio(path, {file: found for split in splits for file, found in alone[split].items()})

    def meetings(self, name: str) -> list[Audio]:
        judge = name.startswith("judge")
        found = []
        for meeting in JUDGE_MEETINGS if judge else TUNE_MEETINGS:
            words = [
                (unit, word)
                for word in load_ami_words(AMI / "manual-1.6.2/words", meeting)
                for unit in units_of(normalize(word.text, SPACED), "en")
            ]
            seconds = np.array([word.start for _, word in words])
            turns = [
                int((before.end + after.start) / 2 * P.RATE)
                for (_, before), (_, after) in zip(words, words[1:], strict=False)
                if before.speaker != after.speaker
            ]
            path = AMI / ("mhm" if judge else "mhm-dev") / f"{meeting}.Mix-Headset.wav"
            found.append(Audio(path, "en", [u for u, _ in words], (seconds // 60).astype(int), turns, None, seconds))
        return found

    def load(self, name: str) -> list[Audio]:
        return self.meetings(name) if name.endswith("-ami") else [self.fleurs(name)]

    # ---- 방법

    def cut_by(self, audio: Audio, cut: P.Cut, limit: int = P.LIMIT) -> P.Heard:
        spans = P.split(audio.samples, cut, limit)
        heard = self.listener.hear(audio.path, spans, audio.language)
        return P.Heard([word for piece in heard for word in piece], len(spans) - 1)

    def official(self, audio: Audio) -> P.Heard:
        return self.cut_by(audio, P.official_cut)

    def rehear(self, audio: Audio, rule: P.Rehearing) -> P.Heard:
        spans = P.split(audio.samples, P.official_cut)
        return P.rehear_cuts(self.listener, audio.path, audio.samples, spans, rule, audio.language)

    def fill(self, audio: Audio) -> P.Heard:
        spans = P.split(audio.samples, P.official_cut)
        return P.rehear_gaps(self.listener, audio.path, audio.samples, spans, GAP_SECONDS, audio.language)

    def methods(self) -> dict:
        def shorter(seconds: float):
            return lambda audio: self.cut_by(audio, P.shorter_cut(seconds), int(seconds * P.RATE))

        def rehearing(*rule: float):
            return lambda audio: self.rehear(audio, P.Rehearing(*rule))

        def overlapping(margin: float):
            return lambda audio: P.overlap(self.listener, audio.path, audio.samples, margin, audio.language)

        return {
            "조용한 자리: 끝 5초에서 100 ms, 촘촘히": lambda audio: self.cut_by(audio, P.quiet_cut(5, 0.1)),
            "조용한 자리: 끝 10초에서 300 ms": lambda audio: self.cut_by(audio, P.quiet_cut(10, 0.3)),
            "조용한 자리: 끝 15초에서 300 ms": lambda audio: self.cut_by(audio, P.quiet_cut(15, 0.3)),
            "상한 25초": shorter(25),
            "상한 15초": shorter(15),
            "정답 화자 자리: 10초 넘으면 바로": lambda audio: self.cut_by(audio, P.turn_cut(audio.turns, 10), 10 * P.RATE),
            "정답 화자 자리: 끝 15초의 마지막": lambda audio: self.cut_by(audio, P.last_turn_cut(audio.turns, 15)),
            "겹쳐 듣기 앞뒤 1.5초": overlapping(1.5),
            "겹쳐 듣기 앞뒤 2.5초": overlapping(2.5),
            "다시 듣기: 모든 자리, 앞뒤 8초": rehearing(np.inf, 0, 8),
            "다시 듣기: 쉼 0.3초 미만, 문장 끝까지(12초)": rehearing(0.3, 12, 6),
            "다시 듣기: 쉼 0.15초 미만, 앞뒤 4초": rehearing(0.15, 0, 4),
            "다시 듣기: 쉼 0.15초 미만, 문장 끝까지(6초)": lambda audio: self.rehear(audio, CHOSEN),
            "빈 구간 다시 듣기: 3초": self.fill,
        }

    # ---- 표

    def compare(self, name: str, methods: dict) -> None:
        audios = self.load(name)
        length = sum(len(audio.samples) for audio in audios)
        base = [audio.errors(self.official(audio).words) for audio in audios]
        block = _numbered_apart([audio.block for audio in audios])
        size = np.bincount(block)
        rows = [["공식 자르기", _percent(np.concatenate(base)), "", *self._parts(audios, base), "", ""]]
        for label, method in methods.items():
            heard = [method(audio) for audio in audios]
            errors = [audio.errors(result.words) for audio, result in zip(audios, heard, strict=True)]
            more = np.bincount(block, np.concatenate(errors) - np.concatenate(base))
            difference = paired_difference(more[size > 0], size[size > 0])
            extra = sum(result.extra * len(audio.samples) for audio, result in zip(audios, heard, strict=True)) / length
            rows.append(
                [
                    label,
                    _percent(np.concatenate(errors)),
                    "{:+.3f} ({:+.3f} ~ {:+.3f})".format(*(value * 100 for value in difference)),
                    *self._parts(audios, errors),
                    str(sum(result.spots for result in heard)),
                    f"{extra:.1%}",
                ]
            )
        rate = "WER" if audios[0].language == "en" else "CER"
        header = ["방법", rate, "차이 %p(95% 구간)", "통째로 빠진 글자", "그 밖에 는 글자", "자리", "더 들은 음성"]
        print(f"\n{name}: {length / P.RATE / 60:.1f}분, 정답 {len(block)}{'단어' if rate == 'WER' else '자'}\n")
        print(table(header, rows), flush=True)

    @staticmethod
    def _parts(audios: list[Audio], errors: list[np.ndarray]) -> list[str]:
        """따로 돌린 것보다 는 오류를 통째 누락과 그 밖으로 나눈 것."""
        if audios[0].alone is None:
            return ["", ""]
        lost = rest = 0
        for audio, error in zip(audios, errors, strict=True):
            more = error - audio.errors(audio.alone)
            whole = whole_losses(more, error)
            lost, rest = lost + more[whole].sum(), rest + more[~whole].sum()
        return [f"{lost:.0f}", f"{rest:.0f}"]

    def loss(self, names: list[str]) -> None:
        """이어 붙인 음성에서, 따로 돌린 것보다 는 오류를 자른 자리에서의 거리로 나눈 것."""
        rows = []
        for name in names:
            audio = self.fleurs(name)
            spans = P.split(audio.samples, P.official_cut)
            alone, errors = audio.errors(audio.alone), audio.errors(self.official(audio).words)
            more = errors - alone
            cuts = np.array([begin * 1000 / P.RATE for begin, _ in spans[1:]])
            near = np.abs(audio.times()[:, None] - cuts[None]).min(axis=1) < NEAR_MS
            whole = whole_losses(more, errors)
            rows.append(
                [name, str(len(cuts)), _percent(alone), _percent(errors)]
                + [f"{more[part].sum() / len(more) * 100:+.3f}" for part in (near & ~whole, ~near & ~whole, whole)]
            )
        header = ["묶음", "자른 자리", "따로", "이어서", "자른 자리 5초 안 %p", "그 밖 %p", "통째로 빠진 발화 %p"]
        print("\n" + table(header, rows), flush=True)

    def meeting_loss(self, name: str) -> None:
        """회의는 따로 돌린 것이 없으므로, 첫 조각을 반으로 줄여 자르는 자리를 모두 옮긴 결과와 견준다.

        한쪽만 자른 자리(다른 쪽은 8초 안에 자른 곳이 없다)에서 자른 쪽이 더 틀린 수를 센다.
        """
        found = []
        for audio in self.meetings(name):
            usual = P.split(audio.samples, P.official_cut)
            half = usual[0][1] // 2
            moved = [(0, half), *P.split(audio.samples, P.official_cut, begin=half)]
            results = []
            for spans in (usual, moved):
                heard = self.listener.hear(audio.path, spans, "en")
                errors = audio.errors([word for piece in heard for word in piece])
                results.append((np.array([begin for begin, _ in spans[1:]]), errors))
            for (cuts, errors), (others, unbroken) in (results, results[::-1]):
                for cut in cuts:
                    if np.abs(others - cut).min() >= 8 * P.RATE:
                        near = np.abs(audio.times() - cut * 1000 / P.RATE) < NEAR_MS
                        found.append((P.pause_length(audio.samples, int(cut)), (errors - unbroken)[near].sum()))
        pause, more = np.array(found).T
        rows = []
        for low, high in ((0, 0.1), (0.1, 0.3), (0.3, np.inf), (0, np.inf)):
            part = more[(pause >= low) & (pause < high)]
            mean, start, stop = paired_difference(part, np.ones(len(part)))
            rows.append([f"{low} ~ {high}초", str(len(part)), f"{part.sum():+.0f}", f"{mean:+.2f} ({start:+.2f} ~ {stop:+.2f})"])
        header = ["자른 자리의 쉼", "자른 자리", "앞뒤 5초에서 는 틀린 단어", "하나에(95% 구간)"]
        print(f"\n{name}\n\n" + table(header, rows), flush=True)


def _numbered_apart(blocks: list[np.ndarray]) -> np.ndarray:
    """음성마다 0 부터 센 묶음 번호를 서로 겹치지 않게 잇는다."""
    shifts = np.cumsum([0, *(block.max() + 1 for block in blocks[:-1])])
    return np.concatenate([block + shift for block, shift in zip(blocks, shifts, strict=True)])


def _percent(errors: np.ndarray) -> str:
    return f"{errors.mean() * 100:.3f}%"


def main() -> None:
    if len(sys.argv) < 4 or sys.argv[2] not in ("loss", "methods", "judge"):
        sys.exit(__doc__)
    study, names = Study(Path(sys.argv[1])), sys.argv[3:]
    if sys.argv[2] == "loss":
        study.loss([name for name in names if not name.endswith("-ami")])
        for name in names:
            if name.endswith("-ami"):
                study.meeting_loss(name)
        return
    methods = study.methods()
    if sys.argv[2] == "judge":
        methods = {label: methods[label] for label in JUDGED}
    for name in names:
        study.compare(name, methods)


if __name__ == "__main__":
    main()
