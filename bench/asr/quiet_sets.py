#!/usr/bin/env python3
"""작은 목소리가 섞인 회의를 흉내 낸 한국어 음성을 만든다. 만든 음성이지 실제 회의가 아니다.

  uv run --project bench/asr --group sets python bench/asr/quiet_sets.py <출력 폴더> [묶음 ...]

읽은 발화를 방의 울림에 넣고, 가까운 사람은 그대로, 먼 사람은 작게 이어 붙인 다음 같은 방에서 녹음한 잡음을 깐다.
울림과 잡음은 RIRS_NOISES 의 실제 녹음(REVERB challenge)이다.

  *-quiet    먼 사람이 10, 20, 30 dB 작고 방 잡음이 들린다
  *-faint    먼 사람이 35, 40 dB 작고 방이 아주 조용하다. 실제로 말이 통째로 빠진 자리가 이랬다
  *-sounds   말 사이에 기침, 웃음, 물건 소리, 방 소음, 먼 데 사람의 말을 끼운 것

  tune-      고르는 묶음. FLEURS dev, train 가운데 cut_study.py 의 고르는 묶음에 없는 발화의 앞부분
  judge-     판정하는 묶음. Zeroth-Korean 시험 묶음. 다른 데서 쓴 적이 없는 말뭉치다
  judge-*-f  판정하는 묶음. 고르는 데 쓰지 않은 FLEURS 의 남은 발화

고르는 묶음과 판정하는 묶음은 발화도, 방도, 기침과 웃음을 딴 회의도 겹치지 않는다. 난수의 씨를 고정해 다시 만들어도 같다.
먼저: scripts/asr/evaluate_cuts.sh(고르는 묶음에 쓴 발화를 안다), fetch_assets.py zeroth-ko rirs-noises.
"""

from __future__ import annotations

import io
import itertools
import json
import re
import sys
from collections.abc import Callable, Iterator
from dataclasses import dataclass
from pathlib import Path

import numpy as np
import soundfile

from cut_study import AMI, JUDGE_MEETINGS, TUNE_MEETINGS
from make_longform import one_per_sentence
from runs import HOME, fleurs_audio, load_fleurs

sys.path.append(str(Path(__file__).resolve().parents[1] / "align"))
from words import load_ami_words  # noqa: E402

RATE = 16000
ROOMS = HOME / "datasets/rirs-noises/RIRS_NOISES/real_rirs_isotropic_noises"
SPEECH_DB = -25.0  # 가까운 사람의 세기(dBFS)
PAUSES = (0.1, 0.3, 0.6, 1.0, 2.0)
SCENE_SECONDS = 600  # 이만큼마다 방과 잡음의 세기를 바꾼다


@dataclass(frozen=True)
class Mix:
    """목소리의 세기와 잡음을 섞는 비율"""

    levels: tuple[int, ...]  # 발화마다 여기서 하나를 뽑는다(dB). 0 은 가까운 사람
    noise_db: tuple[float, ...]  # 방을 한 바퀴 돌 때마다 차례로


ROOM_MIX = Mix((0, 0, 0, 0, -10, -20, -30), (-70.0, -60.0))
FAINT_MIX = Mix((0, 0, -35, -40), (-90.0, -80.0))  # 아주 조용한 방에서 훨씬 작은 목소리. 실제로 빠진 발화가 이랬다


@dataclass(frozen=True)
class Spoken:
    """이어 붙일 발화 하나"""

    name: str
    text: str
    samples: np.ndarray


def active_db(samples: np.ndarray) -> float:
    """말하는 동안의 세기(dBFS): 30 ms 세기의 위쪽 10% 자리에서 3 dB 뺀 것."""
    frames = samples[: len(samples) // 480 * 480].reshape(-1, 480).astype(np.float64)
    return float(np.percentile(10 * np.log10((frames**2).mean(axis=1) + 1e-12), 90)) - 3


def _room(name: str) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
    """(가까운 울림, 먼 울림, 잡음). 여러 마이크 가운데 첫째만 쓴다."""

    def load(kind: str) -> np.ndarray:
        samples, rate = soundfile.read(ROOMS / f"RVB2014_type1_{kind}.wav", dtype="float32", always_2d=True)
        assert rate == RATE
        return samples[:, 0]

    return load(f"rir_{name}_near_angla"), load(f"rir_{name}_far_anglb"), load(f"noise_{name}_1")


def _echo(samples: np.ndarray, response: np.ndarray) -> np.ndarray:
    size = 1 << int(np.ceil(np.log2(len(samples) + len(response))))
    wet = np.fft.irfft(np.fft.rfft(samples, size) * np.fft.rfft(response, size), size)
    direct = int(np.argmax(np.abs(response)))  # 소리가 닿는 시간만큼 당겨 말의 자리를 지킨다
    return wet[direct : direct + len(samples)].astype(np.float32)


def scale_to(samples: np.ndarray, level_db: float) -> np.ndarray:
    return samples * 10 ** ((level_db - active_db(samples)) / 20)


def _looped(noise: np.ndarray, length: int, rng: np.random.Generator) -> np.ndarray:
    start = int(rng.integers(len(noise)))
    return np.take(noise, np.arange(start, start + length), mode="wrap")


def scenes(spoken: list[Spoken], rooms: list[str], mix: Mix, seed: int) -> Iterator[tuple[np.ndarray, list[dict]]]:
    """방이 바뀔 때마다 (음성, 발화마다의 자리와 세기)."""
    rng = np.random.default_rng(seed)
    left = list(spoken)
    number = 0
    while left:
        near, far, noise = _room(rooms[number % len(rooms)])
        parts, segments, position = [], [], 0
        while left and position < SCENE_SECONDS * RATE:
            one = left.pop(0)
            level = int(rng.choice(mix.levels))
            wet = scale_to(_echo(one.samples, far if level < 0 else near), SPEECH_DB + level + rng.normal(0, 1.5))
            pause = np.zeros(int(rng.choice(PAUSES) * RATE), np.float32)
            segments.append(
                {"file": one.name, "text": one.text, "level": level, "begin_sample": position, "end_sample": position + len(wet)}
            )
            parts += [wet, pause]
            position += len(wet) + len(pause)
        bed = _looped(noise, position, rng)
        bed_db = mix.noise_db[number // len(rooms) % len(mix.noise_db)]
        mixed = np.concatenate(parts) + bed / np.sqrt(np.mean(bed**2)) * 10 ** (bed_db / 20)
        yield mixed, segments
        number += 1


def write_scenes(path: Path, made: Iterator[tuple[np.ndarray, list[dict]]]) -> None:
    audio, segments, shift = [], [], 0
    for mixed, placed in made:
        audio.append(mixed)
        segments += [
            {**one, "begin_sample": one["begin_sample"] + shift, "end_sample": one["end_sample"] + shift} for one in placed
        ]
        shift += len(mixed)
    soundfile.write(path, np.concatenate(audio), RATE, subtype="PCM_16")
    path.with_suffix(".json").write_text(json.dumps(segments, ensure_ascii=False, indent=1))


# ---- 말이 아닌 소리


@dataclass(frozen=True)
class Sounds:
    """사이에 끼울 소리의 재료"""

    vocal: dict[str, list[np.ndarray]]  # AMI 회의에서 자른 기침과 웃음
    things: list[np.ndarray]  # 문, 자판, 종이 같은 소리(RIRS_NOISES 의 pointsource)


SOUND_KINDS = ("cough", "laugh", "things", "hush", "distant")
SOUND_SECONDS = (4.0, 10.0)
SOUND_DB = (-20.0, -5.0)  # 가까운 사람의 말에 견준 세기
DISTANT_DB = -35.0
_VOCAL = re.compile(r"<vocalsound ([^>]*)/>")
_ATTRIBUTE = re.compile(r'([\w:]+)="([^"]*)"')


def vocal_sounds(meeting: str, audio: Path, manual: Path) -> Iterator[tuple[str, np.ndarray]]:
    """아무도 말하지 않는 동안의 기침과 웃음. 사람이 적은 단어와 0.2초 넘게 떨어진 것만 쓴다."""
    # 정답의 끝 시각은 다음 단어까지 늘어난 것이 많아, 단어는 길어야 0.6초로 본다
    words = np.array([(word.start, min(word.end, word.start + 0.6)) for word in load_ami_words(manual, meeting)])
    samples = soundfile.read(audio, dtype="float32")[0]
    for path in sorted(manual.glob(f"{meeting}.*.words.xml")):
        for attributes in _VOCAL.findall(path.read_text(encoding="iso-8859-1")):
            values = dict(_ATTRIBUTE.findall(attributes))
            begin, end = float(values.get("starttime", 0)), float(values.get("endtime", 0))
            free = not np.any((words[:, 0] < end + 0.2) & (words[:, 1] > begin - 0.2))
            if values["type"] in ("cough", "laugh") and 0.3 <= end - begin <= 6 and free:
                yield values["type"], samples[int(begin * RATE) : int(end * RATE)]


def point_sounds(first: int) -> list[np.ndarray]:
    """0.3초가 넘는 소리를 하나 걸러 하나씩(first 는 0 이나 1)."""
    paths = sorted((ROOMS.parent / "pointsource_noises").glob("*.wav"))[first::2]
    found = [soundfile.read(path, dtype="float32")[0] for path in paths]
    return [samples for samples in found if len(samples) > 0.3 * RATE and np.abs(samples).max() > 0]


def _filled(pick: Callable[[], np.ndarray], length: int, rng: np.random.Generator) -> np.ndarray:
    """pick 이 주는 소리를 사이를 띄우며 이어 length 를 채운다."""
    out, at = np.zeros(length, np.float32), 0
    while at < length:
        sound = pick()[: length - at]
        if len(sound) >= RATE // 50 * 3:
            out[at : at + len(sound)] = scale_to(sound, SPEECH_DB + rng.uniform(*SOUND_DB))
        at += len(sound) + int(rng.uniform(0.2, 1.0) * RATE)
    return out


def sound_scene(
    spoken: list[Spoken], distant: list[Spoken], sounds: Sounds, room: str, blocks: int, seed: int
) -> tuple[np.ndarray, list[dict]]:
    """가까운 사람의 발화 둘마다 말이 아닌 소리나 먼 데 사람의 말을 한 토막씩 끼운다."""
    rng = np.random.default_rng(seed)
    near, far, noise = _room(room)
    talk, away = iter(itertools.cycle(spoken)), iter(itertools.cycle(distant))
    parts, segments, position = [], [], 0

    def add(samples: np.ndarray, kind: str, name: str = "", text: str = "") -> None:
        nonlocal position
        end = position + len(samples)
        segments.append({"kind": kind, "file": name, "text": text, "begin_sample": position, "end_sample": end})
        parts.extend([samples, np.zeros(RATE // 5, np.float32)])
        position = end + RATE // 5

    for number in range(blocks):
        for one in itertools.islice(talk, 2):
            add(scale_to(_echo(one.samples, near), SPEECH_DB), "near", one.name, one.text)
        kind = SOUND_KINDS[number % len(SOUND_KINDS)]
        length = int(rng.uniform(*SOUND_SECONDS) * RATE)
        if kind == "distant":
            one = next(away)
            add(scale_to(_echo(one.samples, far), SPEECH_DB + DISTANT_DB), kind, one.name, one.text)
        elif kind == "hush":
            add(np.zeros(length, np.float32), kind)
        else:
            choices = sounds.things if kind == "things" else sounds.vocal[kind]
            add(_filled(lambda choices=choices: choices[rng.integers(len(choices))], length, rng), kind)
    bed = _looped(noise, position, rng)
    return np.concatenate(parts) + bed / np.sqrt(np.mean(bed**2)) * 10 ** (ROOM_MIX.noise_db[-1] / 20), segments


# ---- 묶음


TUNE_ROOMS, JUDGE_ROOMS = (["smallroom" + n, "mediumroom" + n, "largeroom" + n] for n in "12")
TUNE_COUNT = 330  # FLEURS 의 남은 발화 가운데 고르는 데 쓰는 것


@dataclass(frozen=True)
class QuietSet:
    source: str  # sources 의 이름
    rooms: list[str]
    mix: Mix
    seed: int


QUIET_SETS = {
    "tune-quiet": QuietSet("fleurs-tune", TUNE_ROOMS, ROOM_MIX, 1),
    "judge-quiet": QuietSet("zeroth", JUDGE_ROOMS, ROOM_MIX, 3),
    "judge-quiet-f": QuietSet("fleurs-judge", JUDGE_ROOMS, ROOM_MIX, 2),
    "tune-faint": QuietSet("fleurs-tune", TUNE_ROOMS, FAINT_MIX, 6),
    "judge-faint": QuietSet("zeroth", JUDGE_ROOMS, FAINT_MIX, 7),
    "judge-faint-f": QuietSet("fleurs-judge", JUDGE_ROOMS, FAINT_MIX, 8),
}


def fleurs_left() -> list[Spoken]:
    """cut_study.py 가 고르는 묶음에 쓰지 않은 FLEURS dev, train 발화. 문장마다 하나."""
    made = [HOME / f"datasets/asr-runs/cuts/{name}.json" for name in ("tune-tight", "tune-joined")]
    used = {one["file"] for path in made for one in json.loads(path.read_text())}
    return [
        Spoken(one.file, one.text, soundfile.read(fleurs_audio(one, split), dtype="float32")[0])
        for split in ("dev", "train")
        for one in one_per_sentence(load_fleurs(split))
        if one.file not in used
    ]


def zeroth() -> list[Spoken]:
    """Zeroth-Korean 시험 묶음. 문장마다 하나."""
    import pyarrow.parquet

    [path] = (HOME / "datasets/zeroth-ko").glob("test-*.parquet")
    found = {}
    for number, row in enumerate(pyarrow.parquet.read_table(path).to_pylist()):
        if row["text"] not in found:
            samples, rate = soundfile.read(io.BytesIO(row["audio"]["bytes"]), dtype="float32")
            assert rate == RATE
            found[row["text"]] = Spoken(f"zeroth-{number:03d}", row["text"], samples)
    return list(found.values())


def meeting_sounds(meetings: list[str], folder: str, first: int) -> Sounds:
    """AMI 회의의 기침과 웃음, 물건 소리의 절반(first 는 0 이나 1)."""
    vocal: dict[str, list[np.ndarray]] = {"cough": [], "laugh": []}
    for meeting in meetings:
        for kind, samples in vocal_sounds(meeting, AMI / folder / f"{meeting}.Mix-Headset.wav", AMI / "manual-1.6.2/words"):
            vocal[kind].append(samples)
    return Sounds(vocal, point_sounds(first))


def main() -> None:
    if len(sys.argv) < 2:
        sys.exit(__doc__)
    out = Path(sys.argv[1])
    out.mkdir(parents=True, exist_ok=True)
    names = sys.argv[2:] or [*QUIET_SETS, "tune-sounds", "judge-sounds"]
    left = fleurs_left()
    sources = {"fleurs-tune": left[:TUNE_COUNT], "fleurs-judge": left[TUNE_COUNT:], "zeroth": zeroth()}
    for name in names:
        if name in QUIET_SETS:
            one = QUIET_SETS[name]
            made = scenes(sources[one.source], one.rooms, one.mix, one.seed)
        elif name == "tune-sounds":
            spoken, sounds = sources["fleurs-tune"], meeting_sounds([*TUNE_MEETINGS, "IB4010", "TS3004c"], "mhm-dev", 0)
            made = iter([sound_scene(spoken[:200], spoken[200:], sounds, TUNE_ROOMS[1], 100, 4)])
        elif name == "judge-sounds":
            spoken, sounds = sources["zeroth"], meeting_sounds(JUDGE_MEETINGS, "mhm", 1)
            made = iter([sound_scene(spoken[:240], spoken[240:], sounds, JUDGE_ROOMS[1], 120, 5)])
        else:
            sys.exit(f"모르는 묶음: {name}")
        write_scenes(out / f"{name}.wav", made)
        print(f"{name}: {soundfile.info(out / f'{name}.wav').duration / 60:.1f}분", flush=True)


if __name__ == "__main__":
    main()
