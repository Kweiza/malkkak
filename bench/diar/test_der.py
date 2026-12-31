import math

import numpy as np
import pytest
from der import Score, load_rttm, score, segments_from_probs


def rates(ref, hyp, duration, **kw):
    return score(ref, hyp, duration, **kw).rates()


def test_perfect_with_renamed_speakers():
    ref = [(0, 5, "A"), (4, 9, "B")]
    s = score(ref, [(0, 5, 1), (4, 9, 0)], 10)
    assert s.speech == pytest.approx(10)
    r = s.rates()
    assert r["der"] == pytest.approx(0) and r["jer"] == pytest.approx(0)
    assert r["overlap_f1"] == pytest.approx(100) and s.count_correct == 1


def test_components_by_hand():
    # 정답 A 0-10, B 8-12 (발화 14 초). 결과 x 0-7, y 9-13.
    # 7-8 놓침 1, 8-9 놓침 2(A·B 둘 다), 9-10 놓침 1(둘 중 하나는 y=B), 10-12 맞음, 12-13 오경보 1.
    s = score([(0, 10, "A"), (8, 12, "B")], [(0, 7, "x"), (9, 13, "y")], 20)
    assert (s.miss, s.false_alarm, s.confusion) == pytest.approx((4, 1, 0))
    assert s.rates()["der"] == pytest.approx(100 * 5 / 14)
    assert s.overlap_ref == pytest.approx(2) and s.overlap_hit == 0


def test_confusion_when_one_label_covers_two_speakers():
    s = score([(0, 6, "A"), (6, 10, "B")], [(0, 10, "x")], 10)
    assert (s.miss, s.false_alarm, s.confusion) == pytest.approx((0, 0, 4))
    assert s.count_correct == 0


def test_same_speaker_overlap_counts_once():
    s = score([(0, 5, "A"), (3, 8, "A")], [(0, 8, 0)], 10)
    assert s.speech == pytest.approx(8) and s.rates()["der"] == pytest.approx(0)


def test_collar_forgives_only_near_reference_borders():
    ref, hyp = [(1, 5, "A")], [(1.2, 5.6, 0)]
    assert rates(ref, hyp, 10)["der"] == pytest.approx(100 * 0.8 / 4)
    s = score(ref, hyp, 10, collar=0.25)
    assert s.speech == pytest.approx(3.5) and s.miss == pytest.approx(0)
    assert s.false_alarm == pytest.approx(0.35)


def test_empty_hypothesis_is_all_miss():
    assert rates([(0, 5, "A")], [], 10)["der"] == pytest.approx(100)


def test_segments_outside_audio_are_cut():
    assert score([(0, 5, "A")], [(0, 5, 0), (9, 30, 0)], 10).false_alarm == pytest.approx(1)


def test_sum_pools_time_not_percentages():
    a = score([(0, 10, "A")], [], 10)
    b = score([(0, 90, "A")], [(0, 90, 0)], 90)
    assert (a + b).rates()["der"] == pytest.approx(10)
    assert (a + b).files == 2


def test_segments_from_probs():
    p = np.zeros((6, 2), np.float32)
    p[1:3, 0] = 0.9
    p[5, 1] = 0.51
    p[4, 1] = 0.5  # 문턱과 같으면 말이 아니다
    got = segments_from_probs(p)
    assert [(round(a, 3), round(b, 3), s) for a, b, s in got] == [(0.01, 0.03, 0), (0.05, 0.06, 1)]


def test_load_rttm(tmp_path):
    f = tmp_path / "a.rttm"
    f.write_text("SPEAKER m 1 0.390 1.402 <NA> <NA> m.A <NA> <NA>\n\n")
    ((a, b, s),) = load_rttm(f)
    assert (a, s) == (0.39, "m.A") and b == pytest.approx(1.792)
    (tmp_path / "e.rttm").write_text("")
    with pytest.raises(ValueError):
        load_rttm(tmp_path / "e.rttm")


def random_segments(rng, names, duration):
    out = []
    for name in names:
        t = rng.uniform(0, 5)
        while t < duration:
            end = min(t + rng.uniform(0.2, 6), duration)
            out.append((round(t, 2), round(end, 2), name))
            t = end + rng.uniform(0.1, 12)
    return [s for s in out if s[1] > s[0]]


@pytest.mark.parametrize("seed", range(6))
@pytest.mark.parametrize("collar", [0.0, 0.25])
def test_matches_official_nemo_scorer(seed, collar):
    der = pytest.importorskip("nemo.collections.asr.metrics.der")
    rng = np.random.default_rng(seed)
    duration = 120.0
    ref = random_segments(rng, ["A", "B", "C", "D"][: 2 + seed % 3], duration)
    hyp = random_segments(rng, ["s0", "s1", "s2", "s3", "s4"][: 2 + seed % 4], duration)
    lines = lambda segments: [f"{a} {b} {s}" for a, b, s in segments]
    _, _, (total, confusion, false_alarm, miss) = der.score_labels_from_rttm_labels(
        [("f", lines(ref))], [("f", lines(hyp))], collar=collar, ignore_overlap=False, verbose=False
    )
    mine = rates(ref, hyp, duration, collar=collar)
    for got, want in [("der", total), ("confusion", confusion), ("false_alarm", false_alarm), ("miss", miss)]:
        assert math.isclose(mine[got], 100 * want, abs_tol=0.02), got
