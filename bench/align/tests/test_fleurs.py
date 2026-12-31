import numpy as np
import pytest

from fleurs_dialogs import RATE, Chunk, cut, plan, render
from fleurs_speakers import ambiguous_share, group_speakers, separation
from words import Word


def heard(*items):
    return [Word(text, start, end) for text, start, end in items]


def test_cut_only_where_the_transcript_agrees():
    words = heard(("그는", 0.5, 1.0), ("어제", 1.0, 1.5), ("집에서", 1.9, 2.4), ("쉬었다.", 2.4, 3.0))
    first, second = cut("a.wav", "그는 어제 집에서 쉬었다", words, 4.0)
    assert (first.text, second.text) == ("그는 어제", "집에서 쉬었다")
    assert first.begin == pytest.approx(0.45) and first.end == pytest.approx(1.55)
    assert second.begin == pytest.approx(1.85) and second.end == pytest.approx(3.05)
    # 앞쪽 글이 다르게 들렸으면 정답 글을 어디서 나눌지 알 수 없다
    assert len(cut("a.wav", "그는 그제 집에서 쉬었다", words, 4.0)) == 1
    assert len(cut("a.wav", "그는 어제 우리 집에서 쉬었다", words, 4.0)) == 1


def material(speakers, count, length=3.0):
    return {s: [Chunk(f"{s}{i}.wav", f"{s}{i}", 0.0, length) for i in range(count)] for s in speakers}


def test_plan_keeps_order_and_never_has_three_voices():
    source = material("ABC", 40)
    turns = plan(source, np.random.default_rng(1), 200)
    assert turns == plan(source, np.random.default_rng(1), 200)
    assert all(a.start < b.start for a, b in zip(turns, turns[1:]))
    overlaps = 0
    for speaker in "ABC":
        mine = [t for t in turns if t.speaker == speaker]
        assert [t.chunk for t in mine] == source[speaker][: len(mine)]
        assert all(b.start > a.end for a, b in zip(mine, mine[1:]))
    edges = sorted({t.start for t in turns} | {t.end for t in turns})
    for a, b in zip(edges, edges[1:]):
        voices = sum(t.start <= a and t.end >= b for t in turns)
        assert voices <= 2
        overlaps += (voices == 2) * (b - a)
    assert 0.01 < overlaps / turns[-1].end < 0.3


def test_render_puts_each_voice_at_its_time():
    turns = plan(material("AB", 3, 1.0), np.random.default_rng(0), 20)
    tone = np.sin(np.arange(RATE) * 0.3).astype(np.float32)
    sound = render(turns, lambda name: tone, np.random.default_rng(0))
    loud = lambda a, b: np.sqrt(np.mean(sound[round(a * RATE) : round(b * RATE)] ** 2))
    assert loud(0, turns[0].start) < 0.001
    assert all(loud(t.start + 0.1, t.end - 0.1) > 0.02 for t in turns)
    assert len(sound) == round((max(t.end for t in turns) + 1.0) * RATE)


def test_grouping_never_joins_people_known_to_differ():
    base = np.eye(3)
    vectors = np.array([base[0], base[0], base[0], base[1], base[1]])
    different = np.zeros((5, 5), dtype=bool)
    different[0, 1:3] = different[1:3, 0] = True
    groups = group_speakers(vectors, different, 0.5)
    assert groups[0] != groups[1] and groups[1] == groups[2]
    assert groups[3] == groups[4] and groups[3] not in groups[:3]
    own, between = separation(vectors, groups, 2)
    assert (own, between) == (1.0, 0.0)


def test_ambiguous_share_counts_only_same_gender_pairs():
    angle = lambda c: [c, np.sqrt(1 - c * c)]
    vectors = np.array([angle(1.0), angle(0.5), angle(1.0)])
    none = np.zeros((3, 3), dtype=bool)
    assert ambiguous_share(vectors, none, 0.45, 0.6) == pytest.approx(2 / 3)
    none[1] = none[:, 1] = True
    assert ambiguous_share(vectors, none, 0.45, 0.6) == 0
