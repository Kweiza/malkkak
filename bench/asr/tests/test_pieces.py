"""긴 음성을 나누고 잇는 시험판의 규칙. 모델은 쓰지 않는다."""

from __future__ import annotations

import json
from pathlib import Path

import numpy as np
import pytest
import soundfile

import cut_study
import pieces as P
from runs import Word

SECOND = P.RATE


def talk(seconds: float, pauses: list[tuple[float, float]] = ()) -> np.ndarray:
    """말 대신 잡음을 채운 음성. 음절 사이처럼 0.5초마다 0.05초, 그리고 pauses(시작, 길이)는 조용하다."""
    samples = np.random.default_rng(0).normal(0, 3000, int(seconds * SECOND))
    syllables = [(0.45 + at / 2, 0.05) for at in range(int(seconds * 2))]
    for begin, length in [*syllables, *pauses]:
        samples[int(begin * SECOND) : int((begin + length) * SECOND)] /= 1000
    return samples.astype(np.int16)


def words(text: str, begin_ms: int, step_ms: int = 500) -> list[Word]:
    return [Word(word, begin_ms + i * step_ms, begin_ms + (i + 1) * step_ms) for i, word in enumerate(text.split())]


def said(found: list[Word]) -> str:
    return " ".join(word.text for word in found)


class Recorded(P.Listener):
    """구간마다 정해 둔 말을 들려주고, 들은 구간을 적어 두는 가짜."""

    def __init__(self, heard: dict[P.Span, list[Word]]) -> None:
        self.heard, self.asked = heard, []

    def hear(self, path: Path, spans: list[P.Span], language: str) -> list[list[Word]]:
        self.asked += spans
        return [self.heard.get(span, []) for span in spans]


def test_official_cut_takes_first_quietest_window_in_last_five_seconds() -> None:
    samples = talk(80, [(10, 1), (32, 0.3)])
    assert P.official_cut(samples, 0) / SECOND == pytest.approx(32, abs=0.21)


@pytest.mark.parametrize(
    ("cut", "limit"),
    [
        (P.official_cut, P.LIMIT),
        (P.shorter_cut(15), 15 * SECOND),
        (P.quiet_cut(15, 0.3), P.LIMIT),
        (P.turn_cut([20 * SECOND, 33 * SECOND], 10), 10 * SECOND),
        (P.last_turn_cut([20 * SECOND, 33 * SECOND], 15), P.LIMIT),
    ],
)
@pytest.mark.parametrize("seconds", [5, 35, 35.01, 62, 150])
def test_split_covers_audio_without_overlap_and_within_limit(cut: P.Cut, limit: int, seconds: float) -> None:
    samples = talk(seconds, [(3, 0.2), (41, 0.4)])
    spans = P.split(samples, cut, limit)
    assert spans[0][0] == 0 and spans[-1][1] == len(samples)
    assert all(a[1] == b[0] for a, b in zip(spans, spans[1:], strict=False))
    assert all(0 < end - begin <= P.LIMIT for begin, end in spans)


def test_pause_length() -> None:
    samples = talk(60, [(30, 0.4)])
    assert P.pause_length(samples, int(30.2 * SECOND)) == pytest.approx(0.4, abs=0.05)
    assert P.pause_length(samples, 40 * SECOND) == pytest.approx(0.05, abs=0.03)


def test_seam_joins_at_common_word_nearest_the_cut() -> None:
    left, right = words("가 나 다 라 마", 0), words("다 라 마 바", 1000)
    keep, skip = P.seam(left, right, 1800, 1000)
    assert said(left[:keep] + right[skip:]) == "가 나 다 라 마 바"


def test_seam_without_common_word_splits_by_time() -> None:
    left, right = words("가 나 다 라", 0), words("하 파 타", 1000)
    keep, skip = P.seam(left, right, 1500, 1000)
    assert said(left[:keep] + right[skip:]) == "가 나 다 파 타"


def test_overlap_never_hears_more_than_the_limit() -> None:
    listener = Recorded({})
    samples = talk(200)
    heard = P.overlap(listener, Path("x"), samples, 2.5, "ko")
    assert max(end - begin for begin, end in listener.asked) <= P.LIMIT
    assert heard.extra == pytest.approx(heard.spots * 5 / 200)


def test_window_aligns_to_sentence_ends_but_not_the_one_at_the_cut() -> None:
    rule = P.Rehearing(pause=0.15, reach=6, margin=4)
    before = [*words("앞 문장. 뒤", 6000), Word("잘림.", 9500, 10000)]
    after = [Word("다.", 10000, 10400), *words("고 한다. 다음", 10500)]
    assert rule.window(before, after, 10000) == (7000, 11500, True, True)
    assert rule.window(words("가", 9000), words("나", 10000), 10000) == (6000, 14000, False, False)


def test_splice_replaces_invented_ending() -> None:
    left, right = words("물질이 검출되었다.", 9000), words("다고 한다. 그리고", 10000)
    window = words("물질이 검출되었다고 한다.", 9000)
    joined = P.splice(left, window, right, 10000, (9000, 11000, True, True))
    assert said(joined[0] + joined[1]) == "물질이 검출되었다고 한다. 그리고"


def test_splice_refuses_when_words_disappear() -> None:
    left, right = words("아주 긴 말이 있었다", 8000), words("그리고 또 말했다", 10000)
    assert P.splice(left, [Word("네.", 9000, 9300)], right, 10000, (8000, 11500, True, True)) is None


def test_only_cuts_without_pause_are_heard_again() -> None:
    samples = talk(100, [(32, 0.6)])
    spans = P.split(samples, P.official_cut)
    assert len(spans) == 3
    listener = Recorded({span: words("말", span[0] * 1000 // SECOND) for span in spans})
    heard = P.rehear_cuts(listener, Path("x"), samples, spans, cut_study.CHOSEN, "ko")
    again = listener.asked[len(spans) :]
    assert heard.spots == len(again) == len(spans) - 2
    assert all(abs((begin + end) / 2 - spans[0][1]) > 5 * SECOND for begin, end in again)


def test_silent_gaps_need_sound_and_stay_inside_a_piece() -> None:
    samples = talk(40, [(10, 6)])
    spans = [(0, 30 * SECOND), (30 * SECOND, 40 * SECOND)]
    heard = [Word("가", 0, 10000), Word("나", 16000, 20000), Word("다", 28000, 30000), Word("라", 32000, 40000)]
    assert P.silent_gaps(samples, heard, spans, 3) == [(20 * SECOND, 28 * SECOND)]


def test_rehear_gaps_adds_only_words_inside_the_gap() -> None:
    samples = talk(20, [(0, 0.5)])
    spans = [(0, 20 * SECOND)]
    first = [Word("가", 0, 8000), Word("라", 14000, 20000)]
    wide = (int(7.7 * SECOND), int(14.3 * SECOND))
    listener = Recorded({spans[0]: first, wide: [Word("가", 7700, 7900), Word("나", 9000, 9500), Word("다", 12000, 13000)]})
    assert said(P.rehear_gaps(listener, Path("x"), samples, spans, 3, "ko").words) == "가 나 다 라"


def test_listener_hears_a_span_once_and_shifts_times(tmp_path: Path) -> None:
    calls = tmp_path / "calls"
    cli = tmp_path / "mg-asr"
    record = json.dumps({"status": "ok", "words": [["말", 100, 200]]}, ensure_ascii=False)
    cli.write_text(
        "#!/bin/bash\nwhile [ $# -gt 1 ]; do shift; done\n"
        f"while read -r file; do echo x >>'{calls}'; echo '{record}'; done <\"$1\"\n"
    )
    cli.chmod(0o755)
    audio = tmp_path / "a.wav"
    soundfile.write(audio, talk(4), P.RATE, subtype="PCM_16")
    listener = P.Listener(cli, Path("model.gguf"), "cpu", tmp_path / "heard.db")
    spans = [(0, 2 * SECOND), (2 * SECOND, 4 * SECOND)]
    for _ in range(2):
        assert listener.hear(audio, spans, "ko") == [[Word("말", 100, 200)], [Word("말", 2100, 2200)]]
    assert calls.read_text().count("x") == 2


@pytest.mark.parametrize("subtype", ["PCM_16", "FLOAT"])
def test_listener_hands_over_the_sound_unchanged(tmp_path: Path, subtype: str) -> None:
    cli = tmp_path / "mg-asr"
    cli.write_text(
        "#!/bin/bash\nwhile [ $# -gt 1 ]; do shift; done\n"
        f"while read -r file; do cp \"$file\" '{tmp_path}/given.wav'; echo '{{\"status\": \"ok\", \"words\": []}}'; done <\"$1\"\n"
    )
    cli.chmod(0o755)
    audio = tmp_path / "a.wav"
    soundfile.write(audio, talk(4), P.RATE, subtype=subtype)
    P.Listener(cli, Path("model.gguf"), "cpu", tmp_path / "heard.db").hear(audio, [(SECOND, 3 * SECOND)], "ko")
    original, given = (soundfile.read(file, dtype="float32")[0] for file in (audio, tmp_path / "given.wav"))
    assert np.abs(given).max() > 0.1
    assert np.array_equal(given, original[SECOND : 3 * SECOND])


def test_errors_are_charged_to_reference_positions() -> None:
    audio = cut_study.Audio(Path("x"), "ko", list("가나다라"), np.array([0, 0, 1, 1]), [], words("가나 다라", 0))
    assert audio.errors(words("가나 라마", 0)).tolist() == [0, 0, 1, 1]
    assert audio.errors(audio.alone).sum() == 0


def test_whole_losses_need_a_long_run() -> None:
    more = np.array([1.0] * 5 + [0] * 5 + [1] * 12 + [0])
    assert cut_study.whole_losses(more, more).tolist() == [False] * 10 + [True] * 12 + [False]
