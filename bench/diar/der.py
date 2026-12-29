"""화자 분리 채점. 구간 경계로 시간을 잘라 정확히 더하므로 프레임 반올림이 없다.

기본은 겹친 말 포함, collar 0 초다. 공식 NeMo 채점기와 같은 값을 내는지 test_der.py 가 확인한다.
"""
from dataclasses import dataclass

import numpy as np
from scipy.optimize import linear_sum_assignment

FRAME_SECONDS = 0.01


@dataclass
class Score:
    """시간 합(초). 여러 녹음은 + 로 합친 뒤 비율을 읽는다."""

    speech: float = 0.0  # 정답 화자별 발화 시간의 합(겹치면 겹친 만큼)
    miss: float = 0.0
    false_alarm: float = 0.0
    confusion: float = 0.0
    overlap_hit: float = 0.0  # 둘 이상이 말한다고 정답과 결과가 모두 본 시간
    overlap_ref: float = 0.0
    overlap_hyp: float = 0.0
    jaccard_error: float = 0.0  # 정답 화자마다 1 - 교집합/합집합 을 더한 값
    ref_speakers: int = 0
    hyp_speakers: int = 0
    count_correct: int = 0
    files: int = 0

    def __add__(self, other):
        return Score(*(a + b for a, b in zip(self.__dict__.values(), other.__dict__.values())))

    def rates(self):
        """백분율 지표."""
        pct = lambda x, y: 100.0 * x / y if y else float("nan")
        return {
            "der": pct(self.miss + self.false_alarm + self.confusion, self.speech),
            "miss": pct(self.miss, self.speech),
            "false_alarm": pct(self.false_alarm, self.speech),
            "confusion": pct(self.confusion, self.speech),
            "jer": pct(self.jaccard_error, self.ref_speakers),
            "overlap_f1": pct(2 * self.overlap_hit, self.overlap_ref + self.overlap_hyp),
            "speaker_count_accuracy": pct(self.count_correct, self.files),
        }


def load_rttm(path):
    """[(시작, 끝, 화자)]"""
    segments = []
    with open(path) as f:
        for line in f:
            parts = line.split()
            if parts and parts[0] == "SPEAKER":
                start, length = float(parts[3]), float(parts[4])
                segments.append((start, start + length, parts[7]))
    if not segments:
        raise ValueError(f"{path}: SPEAKER 줄이 없다")
    return segments


def segments_from_probs(probs, threshold=0.5):
    """공식 평가(bypass_postprocessing=true)처럼 0.5 를 넘는 프레임을 이어 구간으로 만든다."""
    segments = []
    for speaker in range(probs.shape[1]):
        active = np.concatenate([[0], (probs[:, speaker] > threshold).astype(np.int8), [0]])
        change = np.diff(active)
        for a, b in zip(np.flatnonzero(change == 1), np.flatnonzero(change == -1)):
            segments.append((a * FRAME_SECONDS, b * FRAME_SECONDS, speaker))
    return segments


def _activity(segments, edges):
    """구간 [edges[i], edges[i+1]) 마다 화자가 말하는지. 같은 화자의 겹친 구간은 한 번만 센다."""
    speakers = sorted({s for _, _, s in segments}, key=str)
    delta = np.zeros((len(edges), len(speakers)), dtype=np.int32)
    column = {s: i for i, s in enumerate(speakers)}
    for start, end, speaker in segments:
        delta[np.searchsorted(edges, start), column[speaker]] += 1
        delta[np.searchsorted(edges, end), column[speaker]] -= 1
    return np.cumsum(delta, axis=0)[:-1] > 0


def score(ref, hyp, duration, collar=0.0):
    """ref, hyp: [(시작, 끝, 화자)]. [0, duration] 안만 채점한다."""

    def clip(segments):
        cut = ((max(a, 0.0), min(b, duration), s) for a, b, s in segments)
        return [(a, b, s) for a, b, s in cut if b > a]

    ref, hyp = clip(ref), clip(hyp)
    marks = [0.0, duration]
    marks += [t for a, b, _ in ref + hyp for t in (a, b)]
    borders = [t for a, b, _ in ref for t in (a, b)]
    if collar > 0:
        marks += [min(max(t + d, 0.0), duration) for t in borders for d in (-collar, collar)]
    edges = np.unique(np.array(marks))
    full_length = length = np.diff(edges)
    if collar > 0:
        middle = (edges[:-1] + edges[1:]) / 2
        b = np.sort(np.array(borders))
        near = np.searchsorted(b, middle - collar) < np.searchsorted(b, middle + collar)
        length = np.where(near, 0.0, length)

    r, h = _activity(ref, edges), _activity(hyp, edges)
    shared = (r * length[:, None]).T @ h  # 정답 화자 x 결과 화자의 겹친 시간
    ref_time, hyp_time = length @ r, length @ h
    n_ref, n_hyp = r.sum(1), h.sum(1)

    # NIST md-eval 처럼 화자 짝은 collar 를 빼기 전 시간으로 정한다.
    rows, cols = linear_sum_assignment(-((r * full_length[:, None]).T @ h))
    correct = np.zeros(len(length))
    for i, j in zip(rows, cols):
        correct += r[:, i] & h[:, j]

    union = ref_time[:, None] + hyp_time[None, :] - shared
    jaccard = np.divide(shared, union, out=np.zeros_like(shared), where=union > 0)
    jr, jc = linear_sum_assignment(-jaccard)

    present = ref_time > 0
    found = hyp_time > 0
    return Score(
        speech=float(ref_time.sum()),
        miss=float(length @ np.maximum(n_ref - n_hyp, 0)),
        false_alarm=float(length @ np.maximum(n_hyp - n_ref, 0)),
        confusion=float(length @ (np.minimum(n_ref, n_hyp) - correct)),
        overlap_hit=float(length @ ((n_ref > 1) & (n_hyp > 1))),
        overlap_ref=float(length @ (n_ref > 1)),
        overlap_hyp=float(length @ (n_hyp > 1)),
        jaccard_error=float(present.sum() - jaccard[jr, jc].sum()),
        ref_speakers=int(present.sum()),
        hyp_speakers=int(found.sum()),
        count_correct=int(present.sum() == found.sum()),
        files=1,
    )
