#!/usr/bin/env python3
"""한 조각에 섞인 작은 목소리가 통째로 빠지는 것을 되찾는 방법을 잰다.

  uv run --project bench/asr python bench/asr/rehear_study.py <출력 폴더> methods tune-faint tune-quiet tune-ami tune-sdm
  uv run --project bench/asr python bench/asr/rehear_study.py <출력 폴더> judge judge-faint judge-quiet judge-ami judge-sdm
  uv run --project bench/asr python bench/asr/rehear_study.py <출력 폴더> sounds tune-sounds judge-sounds

methods   방법을 모두 견준다. 고르는 묶음에서만 쓴다
judge     고른 방법(mg-asr --rehear)만 켜고 끈 것으로 견준다. 되찾은 말이 맞는지와 세기별 누락도 낸다
sounds    말이 아닌 소리와 무음에서 지어낸 글자, 먼 데 사람의 말

묶음(고르는 것은 tune-, 판정하는 것은 judge-)
  *-quiet*, *-faint*, *-sounds   quiet_sets.py 가 <출력 폴더>에 만든 한국어. 만든 음성이다
  *-ami     AMI 실제 영어 회의, 저마다 찬 마이크를 섞은 것
  *-sdm     같은 회의를 책상 위 마이크 하나로 녹음한 것
  *-short   FLEURS 시험 묶음의 발화를 하나씩
  *-tight, *-joined   cut_study.py 가 만든 것

회의는 정답이 시작하기 1초 전부터 끝난 2초 뒤까지만 채점한다. 정답에 없는 진행자의 안내가 앞에 있는 회의가 있다.
mg-asr 의 결과는 출력 폴더의 heard-*.db 에 적어 두고 다시 쓴다. 전사문이 들어 있으므로 저장소에 넣지 않는다.
"""

from __future__ import annotations

import json
import sys
from collections import Counter
from dataclasses import replace
from pathlib import Path

import numpy as np
import soundfile
from rapidfuzz.distance import Levenshtein

import pieces as P
from cut_study import AMI, MADE, Audio, Study, made_audio, units_of
from metrics import NORMALIZED, normalize
from quiet_sets import SOUND_KINDS
from runs import HOME, Word, fleurs_audio, load_fleurs
from score import table

CUTS = HOME / "datasets/asr-runs/cuts"  # cut_study.py 가 만든 묶음이 있는 곳
MADE_KINDS = ("quiet", "faint", "sounds")  # quiet_sets.py 가 만든 묶음


def recovered_matches(audio: Audio, record: dict) -> list[tuple[int, int]]:
    """되찾은 말마다 (채점하는 글자나 영어 단어의 수, 정답과 나란히 놓았을 때 같은 수)."""
    words = [Word(*word) for word in record["words"]]
    edges = np.cumsum([0, *(len(audio.units([word])[0]) for word in words)])
    same = np.zeros(edges[-1], bool)
    for op in Levenshtein.opcodes(audio.reference, audio.units(words)[0]):
        if op.tag == "equal":
            same[op.dest_start : op.dest_end] = True
    spots = [same[edges[one["first_word"]] : edges[one["first_word"] + one["word_count"]]] for one in record["recovered"]]
    return [(len(spot), int(spot.sum())) for spot in spots if len(spot)]


def leveled(samples: np.ndarray, spans: list[P.Span], most_db: float) -> np.ndarray:
    """조각마다 작은 말을 큰 말에서 6 dB 아래까지, 많아야 most_db 만큼 키운다. 바닥 소음 둘레는 두고 1.5초에 걸쳐 바꾼다."""
    step = P.RATE // 10
    out = samples.astype(np.float32) / 32768
    for begin, end in spans:
        piece = samples[begin:end]
        level = P.loudness(piece, 0.4)[:: step // P.FRAME]
        around = np.array([level[max(0, i - 7) : i + 8].max() for i in range(len(level))])
        floor = np.percentile(P.loudness(piece, 0.03), 3) + 8
        gain = np.where(around > floor, np.clip(np.percentile(level, 95) - 6 - around, 0, most_db), 0)
        kernel = np.hanning(9)[1:-1]
        gain = np.convolve(np.pad(gain, 3, mode="edge"), kernel / kernel.sum(), "valid")
        out[begin:end] *= 10 ** (np.interp(np.arange(end - begin), np.arange(len(gain)) * step + step / 2, gain) / 20)
    return np.clip(out, -1, 1)


class RehearStudy(Study):
    # ---- 묶음

    def scene(self, name: str) -> Audio:
        return made_audio(self.out / f"{name}.wav")

    def segments(self, name: str) -> list[dict]:
        return json.loads((self.out / f"{name}.json").read_text())

    def meetings(self, name: str) -> list[Audio]:
        found = []
        for audio in super().meetings(name):
            first, last = audio.seconds.min() * 1000 - 1000, audio.seconds.max() * 1000 + 2000
            path = audio.path
            if name.endswith("-sdm"):
                path = AMI / "sdm" / path.name.replace("Mix-Headset", "Array1-01")
            found.append(replace(audio, path=path, scored=(first, last)))
        return found

    def short(self) -> list[Audio]:
        found = []
        for utterance in load_fleurs("test"):
            units = units_of(normalize(utterance.text, NORMALIZED), "ko")
            found.append(Audio(fleurs_audio(utterance), "ko", units, np.zeros(len(units), int), [], None))
        return found

    def load(self, name: str) -> list[Audio]:
        kind = name.split("-")[1]
        if kind in MADE_KINDS:
            return [self.scene(name)]
        if kind == "short":
            return self.short()
        if kind in ("ami", "sdm"):
            return self.meetings(name)
        joined = HOME / "datasets/asr-longform" / MADE[name] if name in MADE else CUTS / name
        return [made_audio(joined.with_name(f"{joined.name}.wav"))]

    # ---- 방법

    def record(self, audio: Audio, *options: str) -> dict:
        return self.listener.whole([audio.path], audio.language, *options)[0]

    def by_engine(self, audio: Audio, *options: str) -> P.Heard:
        record = self.record(audio, *options)
        words = [Word(*word) for word in record["words"]]
        return P.Heard(words, record["reheard_count"], record["reheard_samples"] / len(audio.samples))

    def official(self, audio: Audio) -> P.Heard:
        return self.by_engine(audio)

    def louder(self, audio: Audio, most_db: int, *options: str) -> P.Heard:
        path = self.out / "leveled" / f"{audio.path.stem}.{most_db}dB.wav"
        if not path.exists():
            path.parent.mkdir(exist_ok=True)
            spans = P.split(audio.samples, P.official_cut)
            soundfile.write(path, leveled(audio.samples, spans, most_db), P.RATE, subtype="FLOAT")
        return self.by_engine(replace(audio, path=path), *options)

    def methods(self) -> dict:
        return {
            "빈 구간 다시 듣기, 소리 세기로 고름": self.fill,
            "빈 구간 다시 듣기, CTC 로 고름": self.by_engine_again,
            "작은 소리 키우기, 20 dB 까지": lambda audio: self.louder(audio, 20),
            "작은 소리 키우기, 40 dB 까지": lambda audio: self.louder(audio, 40),
            "둘을 함께(20 dB, CTC)": lambda audio: self.louder(audio, 20, "--rehear"),
        }

    def by_engine_again(self, audio: Audio) -> P.Heard:
        return self.by_engine(audio, "--rehear")

    # ---- 표

    def judge(self, names: list[str]) -> None:
        for name in names:
            for options in ((), ("--rehear",)):  # 짧은 파일이 많은 묶음은 엔진을 한 번만 띄운다
                audios = self.load(name)
                self.listener.whole([audio.path for audio in audios], audios[0].language, *options)
            self.compare(name, {"빈 구간 다시 듣기(--rehear)": self.by_engine_again})
        self.levels([name for name in names if name.split("-")[1] in ("quiet", "faint")])
        self.found(names)

    def levels(self, names: list[str]) -> None:
        """목소리의 세기마다 틀린 글자, 빠진 글자, 절반 넘게 빠진 발화."""
        rows = []
        for name in names:
            audio = self.scene(name)
            level = np.array([one["level"] for one in self.segments(name)])
            size = np.bincount(audio.block, minlength=len(level))
            for label, options in (("끔", ()), ("켬", ("--rehear",))):
                words = self.by_engine(audio, *options).words
                wrong = np.bincount(audio.block, audio.errors(words), minlength=len(level))
                lost = np.bincount(audio.block, audio.missing(words), minlength=len(level))
                for one in sorted(set(level.tolist()), reverse=True):
                    here = (level == one) & (size > 0)
                    gone = (lost[here] >= size[here] / 2).sum()
                    share = [f"{part[here].sum() / size[here].sum():.2%}" for part in (wrong, lost)]
                    rows.append([name, f"{one} dB", label, *share, f"{gone} / {here.sum()}"])
        if rows:
            print("\n" + table(["묶음", "세기", "", "틀린 글자", "빠진 글자", "절반 넘게 빠진 발화"], rows), flush=True)

    def found(self, names: list[str]) -> None:
        """되찾은 말이 정답과 맞는지."""
        rows = []
        for name in names:
            spots = [spot for audio in self.load(name) for spot in recovered_matches(audio, self.record(audio, "--rehear"))]
            units, right = (sum(spot[k] for spot in spots) for k in (0, 1))
            share = f"{right / units:.0%}" if units else ""
            rows.append([name, str(len(spots)), str(units), share, str(sum(spot[1] == 0 for spot in spots))])
        print("\n" + table(["묶음", "되찾은 곳", "되찾은 글자(영어는 단어)", "정답과 같은 몫", "하나도 안 맞은 곳"], rows), flush=True)

    def sounds(self, names: list[str]) -> None:
        """말이 아닌 토막에서 나온 글자와, 먼 데 사람의 말을 받아 적은 것."""
        kinds = [kind for kind in SOUND_KINDS if kind != "distant"]
        rows = []
        for name in names:
            audio, segments = self.scene(name), self.segments(name)
            for label, options in (("끔", ()), ("켬", ("--rehear",))):
                words = self.by_engine(audio, *options).words
                made, right, wrong, length = Counter(), 0, 0, 0
                for one in segments:
                    begin, end = (one[edge] * 1000 / P.RATE for edge in ("begin_sample", "end_sample"))
                    heard = audio.units([word for word in words if begin <= P.middle(word) < end])[0]
                    if one["kind"] == "distant":
                        text = units_of(normalize(one["text"], NORMALIZED), "ko")
                        tags = Counter(op.tag for op in Levenshtein.editops(text, heard))
                        length += len(text)
                        right += len(text) - tags["replace"] - tags["delete"]
                        wrong += tags["replace"] + tags["insert"]
                    elif one["kind"] != "near":
                        made[one["kind"]] += len(heard)
                near = np.array([one["kind"] == "near" for one in segments])[audio.block]
                errors = f"{audio.errors(words)[near].mean():.2%}"
                rows.append([name, label, *(str(made[kind]) for kind in kinds), f"{right} / {length}", str(wrong), errors])
        header = ["묶음", "", "기침", "웃음", "물건 소리", "방 소음", "먼 말: 맞은 글자", "먼 말: 틀리거나 더한 글자", "가까운 말 CER"]
        print("\n" + table(header, rows), flush=True)

        paths = sorted((HOME / "datasets/asr-longform").glob("silence-*.wav"))
        off, on = (self.listener.whole(paths, "ko", *options) for options in ((), ("--rehear",)))
        rows = [
            [path.stem, str(len(a["words"])), str(len(b["words"])), str(b["reheard_count"])]
            for path, a, b in zip(paths, off, on, strict=True)
        ]
        print("\n" + table(["말이 없는 파일", "끔: 단어", "켬: 단어", "켬: 다시 들은 곳"], rows), flush=True)


def main() -> None:
    if len(sys.argv) < 4 or sys.argv[2] not in ("methods", "judge", "sounds"):
        sys.exit(__doc__)
    study, names = RehearStudy(Path(sys.argv[1])), sys.argv[3:]
    if sys.argv[2] == "methods":
        for name in names:
            study.compare(name, study.methods())
    else:
        getattr(study, sys.argv[2])(names)


if __name__ == "__main__":
    main()
