"""긴 음성을 조각으로 나누고 잇는 여러 방법. 엔진을 고치지 않고 방법만 견주는 시험판이다.

조각마다 WAV 로 잘라 mg-asr 로 돌린다. 공식 규칙(official_cut)으로 자르면 엔진이 긴 파일을 한 번에
돌린 것과 조각, 글, 단어 시각이 같다(cut_study.py 가 확인한다).
"""

from __future__ import annotations

import json
import sqlite3
import subprocess
import tempfile
from collections.abc import Callable
from dataclasses import dataclass
from pathlib import Path

import numpy as np
import soundfile

from metrics import NORMALIZED, normalize
from runs import Word

RATE = 16000
LIMIT = 35 * RATE  # 조각의 상한
FRAME = 160  # 소리 세기를 재는 간격, 10 ms
BATCH = 300  # 엔진을 한 번 띄워 듣는 구간의 수. 끊겨도 여기까지는 남는다
SENTENCE_END = tuple(".?!…")

Span = tuple[int, int]  # 샘플, 끝은 빼고
Job = tuple[Path, Span]
Cut = Callable[[np.ndarray, int], int]  # (음성, 조각의 시작) -> 조각의 끝


def official_cut(samples: np.ndarray, begin: int, limit: int = LIMIT) -> int:
    """공식 규칙: 상한의 끝 5초에서 100 ms 창의 RMS 가 가장 작은 자리(창의 처음)."""
    window = RATE // 10
    first = begin + limit - 5 * RATE
    count = (begin + limit - first - window - 1) // window + 1
    chunk = samples[first : first + count * window].astype(np.float32).reshape(count, window) / 32768
    return first + int(np.argmin(np.sqrt(np.mean(chunk**2, axis=1, dtype=np.float64).astype(np.float32)))) * window


def shorter_cut(seconds: float) -> Cut:
    return lambda samples, begin: official_cut(samples, begin, int(seconds * RATE))


def quiet_cut(search: float, window: float) -> Cut:
    """끝 search 초에서 window 초의 소리가 가장 작은 자리의 한가운데. 10 ms 마다 본다."""

    def cut(samples: np.ndarray, begin: int) -> int:
        first = begin + LIMIT - int(search * RATE)
        return first + int(np.argmin(loudness(samples[first : begin + LIMIT], window))) * FRAME + int(window * RATE) // 2

    return cut


def turn_cut(turns: list[int], earliest: float) -> Cut:
    """earliest 초를 넘긴 뒤 화자가 바뀌는 첫 자리. 35초 안에 없으면 공식 규칙, 남은 것이 35초 이하면 끝까지."""

    def cut(samples: np.ndarray, begin: int) -> int:
        ahead = [turn for turn in turns if begin + earliest * RATE <= turn <= begin + LIMIT]
        if ahead:
            return ahead[0]
        return official_cut(samples, begin) if len(samples) - begin > LIMIT else len(samples)

    return cut


def last_turn_cut(turns: list[int], search: float) -> Cut:
    """끝 search 초에서 화자가 바뀌는 마지막 자리. 없으면 공식 규칙."""

    def cut(samples: np.ndarray, begin: int) -> int:
        near = [turn for turn in turns if begin + LIMIT - search * RATE <= turn <= begin + LIMIT]
        return near[-1] if near else official_cut(samples, begin)

    return cut


def split(samples: np.ndarray, cut: Cut, limit: int = LIMIT, begin: int = 0) -> list[Span]:
    """남은 것이 limit 보다 길면 자른다."""
    spans = []
    while len(samples) - begin > limit:
        end = cut(samples, begin)
        assert begin < end <= begin + LIMIT
        spans.append((begin, end))
        begin = end
    return [*spans, (begin, len(samples))] if begin < len(samples) else spans


def loudness(samples: np.ndarray, window: float) -> np.ndarray:
    """10 ms 마다 그 뒤 window 초의 세기(dB)."""
    size = int(window * RATE)
    total = np.concatenate([[0.0], np.cumsum(samples.astype(np.float64) ** 2)])
    starts = np.arange(0, max(1, len(samples) - size + 1), FRAME)
    return 10 * np.log10((total[np.minimum(starts + size, len(samples))] - total[starts]) / size + 1)


def pause_length(samples: np.ndarray, at: int) -> float:
    """at 을 품거나 0.2초 안에 있는 가장 긴 쉼(초). 쉼은 둘레 35초의 바닥 소음(5%)에서 10 dB 안쪽이다."""
    first = max(0, at - LIMIT // 2)
    level = loudness(samples[first : at + LIMIT // 2], 0.03)
    quiet = level < np.percentile(level, 5) + 10
    edges = np.flatnonzero(np.diff(np.concatenate([[False], quiet, [False]])))
    here = (at - first) // FRAME
    near = [end - begin for begin, end in zip(edges[::2], edges[1::2], strict=True) if begin < here + 20 and end > here - 10]
    return max(near, default=0) * FRAME / RATE


class Listener:
    """음성의 구간을 mg-asr 로 돌린다. 한 번 돌린 구간은 적어 두고 다시 쓴다."""

    def __init__(self, cli: Path, model: Path, backend: str, cache: Path) -> None:
        self.command = [str(cli), "--model", str(model), "--backend", backend]
        self.engine = f"{model.name}|{backend}"
        self.cache = sqlite3.connect(cache, timeout=60)
        self.cache.execute("create table if not exists heard (span text primary key, words text)")
        self.cache.execute("create table if not exists runs (run text primary key, record text)")

    def _key(self, job: Job, language: str) -> str:
        path, (begin, end) = job
        return f"{self.engine}|{path.name}|{begin}|{end}|{language}"

    def _find(self, job: Job, language: str) -> list | None:
        """[글, 시작, 끝](ms, 구간의 처음부터) 목록"""
        row = self.cache.execute("select words from heard where span = ?", (self._key(job, language),)).fetchone()
        return json.loads(row[0]) if row else None

    def _engine(self, listing: Path, count: int, language: str, *options: str) -> list[dict]:
        command = [*self.command, "--language", language, *options, "--list", str(listing)]
        done = subprocess.run(command, capture_output=True, text=True, check=False)
        records = [json.loads(line) for line in done.stdout.splitlines()]
        if len(records) != count or any(record["status"] not in ("ok", "truncated") for record in records):
            raise RuntimeError(f"{listing.read_text().split()[0]}: 전사가 끝나지 않았다\n{done.stderr[-500:]}")
        return records

    def _run(self, jobs: list[Job], language: str) -> None:
        with tempfile.TemporaryDirectory() as folder:
            listing = Path(folder) / "list"
            with listing.open("w") as lines:
                for number, (path, (begin, end)) in enumerate(jobs):
                    piece = Path(folder) / f"{number}.wav"
                    # FLEURS 는 실수 WAV 다. 정수로 읽으면 모두 0 이 되고, 실수로 쓰면 16비트 파일도 값이 그대로다
                    samples, _ = soundfile.read(path, start=begin, stop=end, dtype="float32")
                    soundfile.write(piece, samples, RATE, subtype="FLOAT")
                    lines.write(f"{piece}\n")
            records = self._engine(listing, len(jobs), language)
        rows = [
            (self._key(job, language), json.dumps(record["words"], ensure_ascii=False))
            for job, record in zip(jobs, records, strict=True)
        ]
        self.cache.executemany("insert or replace into heard values (?, ?)", rows)
        self.cache.commit()

    def hear_all(self, jobs: list[Job], language: str) -> list[list[Word]]:
        """(파일, 구간)마다 단어들. 시각은 파일의 처음부터다."""
        missing = sorted({job for job in jobs if self._find(job, language) is None})
        for at in range(0, len(missing), BATCH):
            self._run(missing[at : at + BATCH], language)
        return [_moved(self._find(job, language), job[1][0] * 1000 // RATE) for job in jobs]

    def whole(self, paths: list[Path], language: str, *options: str) -> list[dict]:
        """파일을 나누지 않고 엔진에 맡긴 결과(mg-asr 의 JSON). options 는 mg-asr 의 것이다."""

        def find(path: Path) -> dict | None:
            row = self.cache.execute("select record from runs where run = ?", (key(path),)).fetchone()
            return json.loads(row[0]) if row else None

        def key(path: Path) -> str:
            return "|".join([self.engine, path.name, language, *options])

        missing = [path for path in paths if find(path) is None]
        if missing:
            with tempfile.TemporaryDirectory() as folder:
                listing = Path(folder) / "list"
                listing.write_text("".join(f"{path}\n" for path in missing))
                records = self._engine(listing, len(missing), language, *options)
            rows = [(key(path), json.dumps(record, ensure_ascii=False)) for path, record in zip(missing, records, strict=True)]
            self.cache.executemany("insert or replace into runs values (?, ?)", rows)
            self.cache.commit()
        return [find(path) for path in paths]

    def hear(self, path: Path, spans: list[Span], language: str) -> list[list[Word]]:
        return self.hear_all([(path, span) for span in spans], language)


def _moved(words: list, by_ms: int) -> list[Word]:
    return [Word(text, start + by_ms, end + by_ms) for text, start, end in words]


@dataclass(frozen=True)
class Heard:
    """한 방법의 결과"""

    words: list[Word]
    spots: int  # 자른 자리, 다시 듣는 방법이면 다시 들은 자리
    extra: float = 0.0  # 음성 길이에 견줘 더 들은 몫


def middle(word: Word) -> float:
    return (word.start_ms + word.end_ms) / 2


def bare(word: Word) -> str:
    return normalize(word.text, NORMALIZED)


def seam(left: list[Word], right: list[Word], at: float, reach: float) -> tuple[int, int]:
    """겹쳐 들은 두 결과를 at(ms) 둘레에서 이을 자리: 왼쪽은 앞의 몇 개, 오른쪽은 몇 번째부터.

    두 쪽에 똑같이 들린 단어 가운데 at 에 가장 가까운 것 바로 뒤에서 잇는다. 없으면 시각으로 가른다.
    """
    same = [
        (abs(middle(a) - at), i + 1, j + 1)
        for i, a in enumerate(left)
        for j, b in enumerate(right)
        if abs(middle(a) - at) <= reach and abs(middle(a) - middle(b)) <= 600 and bare(a) and bare(a) == bare(b)
    ]
    if same:
        return min(same)[1:]
    return sum(middle(word) < at for word in left), sum(middle(word) < at for word in right)


def overlap(listener: Listener, path: Path, samples: np.ndarray, margin: float, language: str) -> Heard:
    """조각을 앞뒤로 margin 초씩 넓혀 듣고 겹친 데서 잇는다. 넓힌 조각도 35초를 넘지 않는다."""
    wide = int(margin * RATE)
    cuts, begin, before = [], 0, 0
    while len(samples) - begin > LIMIT - before:
        begin = official_cut(samples, begin, LIMIT - before - wide)
        cuts.append(begin)
        before = wide
    edges = [0, *cuts, len(samples)]
    spans = [(max(0, a - wide), min(len(samples), b + wide)) for a, b in zip(edges, edges[1:], strict=False)]
    first, *rest = listener.hear(path, spans, language)
    words = first
    for cut, piece in zip(cuts, rest, strict=True):
        keep, skip = seam(words, piece, cut * 1000 / RATE, margin * 1000)
        words = words[:keep] + piece[skip:]
    return Heard(words, len(cuts), sum(b - a for a, b in spans) / len(samples) - 1)


@dataclass(frozen=True)
class Rehearing:
    """쉼 없이 자른 자리만 앞뒤를 다시 듣는 규칙"""

    pause: float  # 자른 자리의 쉼이 이보다 짧으면 다시 듣는다(초)
    reach: float  # 창의 끝을 이 안의 문장 끝에 맞춘다(초). 0 이면 맞추지 않는다
    margin: float  # 문장 끝이 없으면 자른 자리에서 이만큼(초)

    def window(self, before: list[Word], after: list[Word], cut_ms: float) -> tuple[float, float, bool, bool]:
        """창의 처음과 끝(ms), 저마다 문장 끝에 맞췄는지."""
        far, near = self.reach * 1000, 1000  # 자른 자리에 붙은 마침표는 모델이 지어낸 것일 수 있다
        ends = [
            word.end_ms
            for word in before[:-1]
            if word.text.endswith(SENTENCE_END) and near <= cut_ms - word.end_ms <= far
        ]
        starts = [
            following.start_ms
            for word, following in zip(after, after[1:], strict=False)
            if word.text.endswith(SENTENCE_END) and near <= following.start_ms - cut_ms <= far
        ]
        margin = self.margin * 1000
        return ends[-1] if ends else cut_ms - margin, starts[0] if starts else cut_ms + margin, bool(ends), bool(starts)


def splice(left: list[Word], window: list[Word], right: list[Word], cut_ms: float, bounds: tuple) -> tuple[list, list] | None:
    """자른 자리 둘레를 다시 들은 말로 바꾼 (왼쪽, 오른쪽). 말이 줄어들면 바꾸지 않는다."""
    begin, end, whole_begin, whole_end = bounds
    if whole_begin:
        keep, first = sum(middle(word) < begin for word in left), 0
    else:
        keep, first = seam(left, window, (begin + cut_ms) / 2, (cut_ms - begin) / 2)
    if whole_end:
        last, skip = len(window), sum(middle(word) < end for word in right)
    else:
        last, skip = seam(window, right, (end + cut_ms) / 2, (end - cut_ms) / 2)

    def letters(words: list[Word]) -> int:
        return sum(len(bare(word)) for word in words)

    if last < first or letters(window[first:last]) < letters(left[keep:] + right[:skip]) * 0.9 - 1:
        return None
    return left[:keep] + window[first:last], right[skip:]


def rehear_cuts(
    listener: Listener, path: Path, samples: np.ndarray, spans: list[Span], rule: Rehearing, language: str
) -> Heard:
    """spans 로 나눠 듣고, 쉼 없이 자른 자리만 둘레를 한 번 더 들어 바꾼다."""
    pieces = listener.hear(path, spans, language)
    bounds = {}
    for number, (_, cut) in enumerate(spans[:-1]):
        if pause_length(samples, cut) < rule.pause:
            bounds[number] = rule.window(pieces[number], pieces[number + 1], cut * 1000 / RATE)
    windows = [(max(0, int(b[0] * RATE / 1000)), min(len(samples), int(b[1] * RATE / 1000))) for b in bounds.values()]
    reheard = dict(zip(bounds, listener.hear(path, windows, language), strict=True))
    words = pieces[0]
    for number, piece in enumerate(pieces[1:]):
        joined = None
        if number in reheard:
            joined = splice(words, reheard[number], piece, spans[number][1] * 1000 / RATE, bounds[number])
        before, after = joined or (words, piece)
        words = before + after
    return Heard(words, len(windows), sum(b - a for a, b in windows) / len(samples))


def silent_gaps(samples: np.ndarray, words: list[Word], spans: list[Span], least: float) -> list[Span]:
    """받아 적은 말이 least 초 넘게 비었는데 소리는 있는 구간. 조각을 넘지 않는다.

    소리는 그 조각의 바닥 소음(3%)보다 10 dB 큰 것이 구간의 40% 이상일 때 있다고 본다. 앞사람보다 훨씬
    작은 목소리가 통째로 빠지므로, 말하는 세기와 견주면 안 된다.
    """
    level = loudness(samples, 0.03)
    found = []
    for begin, end in spans:
        floor = np.percentile(level[begin // FRAME : max(begin // FRAME + 1, end // FRAME)], 3) + 10
        spoken = [(w.start_ms * RATE // 1000, w.end_ms * RATE // 1000) for w in words if begin <= middle(w) * RATE / 1000 < end]
        at = begin
        for start, stop in [*spoken, (end, end)]:
            gap = level[at // FRAME : start // FRAME]
            if start - at >= least * RATE and len(gap) and np.mean(gap >= floor) >= 0.4:
                found.append((at, start))
            at = max(at, stop)
    return found


def rehear_gaps(listener: Listener, path: Path, samples: np.ndarray, spans: list[Span], least: float, language: str) -> Heard:
    """소리는 있는데 글이 빈 구간만 앞뒤 0.3초를 넓혀 다시 듣고, 거기서 들린 말을 끼운다."""
    words = [word for piece in listener.hear(path, spans, language) for word in piece]
    gaps = silent_gaps(samples, words, spans, least)
    wide = 3 * RATE // 10
    windows = [(max(0, a - wide), min(len(samples), b + wide)) for a, b in gaps]
    for (begin, end), heard in zip(gaps, listener.hear(path, windows, language), strict=True):
        words += [word for word in heard if begin * 1000 / RATE <= middle(word) <= end * 1000 / RATE]
    return Heard(sorted(words, key=middle), len(gaps), sum(b - a for a, b in windows) / len(samples))
