"""작은 목소리 묶음을 만드는 규칙과 빠진 말 다시 듣기를 채점하는 규칙. 모델과 받은 자료는 쓰지 않는다."""

from __future__ import annotations

import stat
from pathlib import Path

import numpy as np
import pytest

import pieces as P
import quiet_sets as Q
import rehear_study as S
from cut_study import Audio
from runs import Word


@pytest.fixture
def room(monkeypatch: pytest.MonkeyPatch) -> None:
    """울림이 없고 잡음만 있는 방"""
    noise = np.random.default_rng(9).normal(0, 0.1, 5 * Q.RATE).astype(np.float32)
    monkeypatch.setattr(Q, "_room", lambda _: (np.array([1.0]), np.array([1.0]), noise))


def spoken(count: int) -> list[Q.Spoken]:
    rng = np.random.default_rng(1)
    return [Q.Spoken(f"{i}.wav", f"말 {i}", rng.normal(0, 0.05, 2 * Q.RATE).astype(np.float32)) for i in range(count)]


def test_scenes_place_every_utterance_at_its_level(room: None) -> None:
    [(mixed, segments)] = Q.scenes(spoken(40), ["방"], Q.Mix((0, -40), (-90.0,)), 3)
    assert [one["file"] for one in segments] == [f"{i}.wav" for i in range(40)]
    assert {one["level"] for one in segments} == {0, -40}
    for one in segments:
        level = Q.active_db(mixed[one["begin_sample"] : one["end_sample"]])
        assert level == pytest.approx(Q.SPEECH_DB + one["level"], abs=6)  # 발화마다 1.5 dB 로 흔든다
    assert all(a["end_sample"] < b["begin_sample"] for a, b in zip(segments, segments[1:], strict=False))


def test_scenes_are_the_same_every_time(room: None) -> None:
    first, second = (next(Q.scenes(spoken(5), ["방"], Q.ROOM_MIX, 3)) for _ in range(2))
    assert np.array_equal(first[0], second[0]) and first[1] == second[1]


def test_sound_scene_puts_one_block_after_two_utterances(room: None) -> None:
    beep = [np.ones(Q.RATE, np.float32) * 0.1]
    sounds = Q.Sounds({"cough": beep, "laugh": beep}, beep)
    mixed, segments = Q.sound_scene(spoken(4), spoken(2), sounds, "방", 5, 1)
    assert [one["kind"] for one in segments] == [kind for block in Q.SOUND_KINDS for kind in ("near", "near", block)]
    assert segments[-1]["end_sample"] <= len(mixed)
    assert all(bool(one["text"]) == (one["kind"] in ("near", "distant")) for one in segments)


def test_leveled_raises_only_the_quiet_speech() -> None:
    rng = np.random.default_rng(2)
    level = np.repeat([3000, 1, 30, 3000], 5 * P.RATE)  # 말, 쉼, 40 dB 작은 말, 말
    samples = (rng.normal(0, 1, len(level)) * level).astype(np.int16)
    out = S.leveled(samples, [(0, len(samples))], 20) * 32768

    def gain(second: float) -> float:
        part = slice(int(second * P.RATE), int((second + 1) * P.RATE))
        return 20 * np.log10(np.std(out[part]) / np.std(samples[part].astype(float)))

    assert gain(2) == pytest.approx(0, abs=0.1) and gain(17) == pytest.approx(0, abs=0.1)
    assert gain(7) == pytest.approx(0, abs=0.1)
    assert gain(12) == pytest.approx(20, abs=0.5)


def audio(reference: str, **more) -> Audio:
    units = list(reference.replace(" ", ""))
    return Audio(Path("a.wav"), "ko", units, np.zeros(len(units), int), [], None, **more)


def test_recovered_words_are_matched_against_the_reference() -> None:
    record = {
        "words": [["가나", 0, 500], ["다라", 4000, 4500], ["엉뚱", 8000, 8500], ["마바", 9000, 9500]],
        "recovered": [{"first_word": 1, "word_count": 1}, {"first_word": 2, "word_count": 1}],
    }
    assert S.recovered_matches(audio("가나 다라 마바"), record) == [(2, 2), (2, 0)]


def test_words_outside_the_scored_time_do_not_count() -> None:
    words = [Word("안내", 0, 500), Word("가나", 4000, 4500)]
    assert audio("가나").errors(words).sum() == 2
    assert audio("가나", scored=(3000, 9000)).errors(words).sum() == 0


def test_missing_counts_only_what_was_left_out() -> None:
    assert audio("가나다라").missing([Word("가너", 0, 500)]).tolist() == [0, 0, 1, 1]


def test_whole_files_go_through_the_engine_once(tmp_path: Path) -> None:
    cli = tmp_path / "mg-asr"
    log = tmp_path / "log"
    cli.write_text(f"""#!/usr/bin/env python3
import json, sys
open({str(log)!r}, "a").write("부름\\n")
for path in open(sys.argv[sys.argv.index("--list") + 1]):
    print(json.dumps({{"status": "ok", "words": [], "file": path.strip(), "again": "--rehear" in sys.argv}}))
""")
    cli.chmod(cli.stat().st_mode | stat.S_IXUSR)
    listener = P.Listener(cli, Path("m.gguf"), "metal", tmp_path / "heard.db")
    paths = [tmp_path / "a.wav", tmp_path / "b.wav"]
    first = listener.whole(paths, "ko")
    assert [Path(one["file"]).name for one in first] == ["a.wav", "b.wav"] and not first[0]["again"]
    assert listener.whole(paths[::-1], "ko") == first[::-1]
    assert log.read_text().count("부름") == 1
    assert listener.whole(paths, "ko", "--rehear")[0]["again"]
    assert log.read_text().count("부름") == 2
