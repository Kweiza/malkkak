"""FLEURS Korean 낭독을 이어 붙여 여러 사람이 주고받는 대화를 합성한다. 실제 회의가 아니다.

차례가 바뀔 때 겹치거나, 바로 이어지거나, 잠깐 쉰다. 문장 가운데 쉬는 자리에서 둘로 나눌 수 있는 발화는 나눠서,
그 사이에 다른 사람이 끼어들 수 있게 한다. 무엇을 언제 놓을지 정하는 규칙(plan)은 소리를 다루지 않는 순수 함수다.
"""

from __future__ import annotations

from collections import deque
from dataclasses import dataclass, replace

import numpy as np

from asr_bench import NORMALIZED, normalize
from words import Word

RATE = 16000
KEEP = 0.05  # 말 앞뒤로 남기는 길이(초)
SPLIT_PAUSE = 0.15  # 단어 사이가 이만큼 비면 문장을 나눌 수 있다


@dataclass(frozen=True)
class Chunk:
    """한 녹음에서 이어서 말한 토막."""

    file: str
    text: str  # 정답 글
    begin: float  # 녹음 안의 초
    end: float


@dataclass(frozen=True)
class Turn:
    speaker: str
    chunk: Chunk
    start: float  # 대화 안의 초

    @property
    def end(self) -> float:
        return self.start + self.chunk.end - self.chunk.begin


def cut(file: str, reference: str, words: list[Word], duration: float) -> list[Chunk]:
    """발화를 한 토막이나 두 토막으로 만든다.

    말의 자리는 발화 하나만 전사한 단어 시각으로 안다. 정답 글을 나눌 자리는 양쪽 글이 전사와 똑같을 때만
    믿을 수 있으므로, 그런 자리가 없으면 나누지 않는다. 가운데에 가장 가까운 자리를 고른다.
    """
    begin, end = max(0.0, words[0].start - KEEP), min(duration, words[-1].end + KEEP)
    whole = Chunk(file, reference, begin, end)
    tokens = reference.split()
    if len(tokens) != len(words):
        return [whole]

    same = lambda texts, heard: normalize(" ".join(texts), NORMALIZED) == normalize(" ".join(heard), NORMALIZED)
    heard = [word.text for word in words]
    places = [
        i
        for i in range(2, len(words) - 1)
        if words[i].start - words[i - 1].end >= SPLIT_PAUSE and same(tokens[:i], heard[:i]) and same(tokens[i:], heard[i:])
    ]
    if not places:
        return [whole]
    middle = (begin + end) / 2
    at = min(places, key=lambda i: abs(words[i].start - middle))
    return [
        replace(whole, text=" ".join(tokens[:at]), end=words[at - 1].end + KEEP),
        replace(whole, text=" ".join(tokens[at:]), begin=words[at].start - KEEP),
    ]


def plan(material: dict[str, list[Chunk]], rng: np.random.Generator, seconds: float) -> list[Turn]:
    """한 사람의 토막은 받은 차례대로 쓴다. 셋 이상이 한꺼번에 말하거나 제 말과 겹치는 일은 없다."""
    left = {speaker: deque(chunks) for speaker, chunks in material.items()}
    turns: list[Turn] = []
    last_end = {speaker: 0.0 for speaker in material}
    now = 0.5
    previous = None
    while now < seconds:
        ready = sorted(s for s in left if left[s])
        others = [s for s in ready if s != previous]
        if not ready:
            break
        speaker = str(rng.choice(others if others and (previous not in ready or rng.random() < 0.85) else [previous]))
        kind = rng.random()
        if speaker == previous or kind < 0.15:
            start = now + rng.uniform(0.8, 4.0)
        elif kind < 0.6 or not turns:
            start = now + rng.uniform(0.05, 0.5)
        else:
            start = max(now - rng.uniform(0.3, 2.5), turns[-1].start + 0.3)  # 짧은 토막을 앞지르지 않는다
        # 앞의 앞 차례나 제 말이 아직 안 끝났으면 거기까지 기다린다
        busy = [turn.end for turn in turns[:-1]] + [last_end[speaker] + 0.05]
        turn = Turn(speaker, left[speaker].popleft(), max(start, *busy))
        turns.append(turn)
        last_end[speaker] = turn.end
        now = max(now, turn.end)
        previous = speaker
    return turns


def render(turns: list[Turn], audio, rng: np.random.Generator) -> np.ndarray:
    """audio(파일 이름) 은 16 kHz float32 다. 사람마다 크기를 -26 dBFS 둘레 ±3 dB 로 맞추고 바닥 잡음을 깐다."""
    level = {speaker: 10 ** ((-26 + rng.uniform(-3, 3)) / 20) for speaker in sorted({t.speaker for t in turns})}
    out = rng.standard_normal(round((max(t.end for t in turns) + 1.0) * RATE)).astype(np.float32) * 10 ** (-65 / 20)
    fade = np.linspace(0, 1, round(0.01 * RATE), dtype=np.float32)
    for turn in turns:
        samples = audio(turn.chunk.file)[round(turn.chunk.begin * RATE) : round(turn.chunk.end * RATE)].copy()
        samples *= level[turn.speaker] / max(1e-6, float(np.sqrt(np.mean(samples**2))))
        samples[: len(fade)] *= fade
        samples[-len(fade) :] *= fade[::-1]
        at = round(turn.start * RATE)
        out[at : at + len(samples)] += samples[: len(out) - at]
    return np.clip(out, -1, 1)
