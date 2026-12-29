"""모델이 같은 말을 되풀이하다 출력 한도에 걸리는 실제 구간. AMI 24개에서 찾은 셋 모두다.

공식 FP32 도 같은 자리에서 똑같이 되풀이한다(docs/ACCURACY_REPORT.md 「되풀이하는 구간」).
엔진은 처음 결과를 따로 남기고, 그 조각만 더 짧게 나눠 다시 푼다. 앞뒤 조각은 그대로여야 한다.
AMI 녹음(scripts/diar/fetch_assets.sh ami), 모델, 빌드한 mg-asr 가 없으면 건너뛴다.
"""

import hashlib
import itertools
import json
import re
import subprocess
from dataclasses import dataclass

import pytest
import soundfile
from test_golden import BACKEND, CLI, MODELS, THREADS

from runs import HOME


@dataclass(frozen=True)
class Loop:
    recording: str
    begin: int  # 앞 조각, 되풀이하는 조각, 뒤 조각이 이 넷 사이다(16 kHz 샘플)
    loop_begin: int
    loop_end: int
    end: int
    official_sha256: str  # 이 조각만 돌린 공식 FP32 의 글
    recovered: str  # 되풀이에 묻혔던 말. 사람이 받아쓴 정답에도 있다


LOOPS = [
    # 공식 BF16 만 스스로 끝나는 자리. 나머지 둘은 공식 세 정밀도가 모두 되풀이한다
    Loop(
        "mhm/EN2002b.Mix-Headset.wav",
        6_155_200,
        6_643_200,
        7_132_800,
        7_624_000,
        "eecc0664b98b2230702fb3d0c78745ee915eccc47b35d1f1b98c2bf83ca144db",
        "plus or minus three days",
    ),
    Loop(
        "mhm-dev/TS3004c.Mix-Headset.wav",
        20_731_200,
        21_240_000,
        21_776_000,
        22_300_800,
        "df7f027d9e4447b9e339735922b812838185b0080035248763a34189b07216f9",
        "have a recharger",
    ),
    Loop(
        "mhm/EN2002b.Mix-Headset.wav",
        18_134_400,
        18_691_200,
        19_206_400,
        19_694_400,
        "b266587f5e2e91cb66d2e6f9299b0a96419fa032c5012b8adfc99244c913cba5",
        "have you done anything with that yet",
    ),
]


def words(text):
    return re.sub(r"[^a-z' ]", " ", text.lower()).split()


def longest_repeat(text):
    return max((len(list(group)) for _, group in itertools.groupby(words(text))), default=0)


@pytest.mark.parametrize("precision", ["F16", "Q8_0"])
@pytest.mark.parametrize("loop", LOOPS, ids=lambda loop: f"{loop.recording.split('/')[1].split('.')[0]}-{loop.loop_begin}")
def test_only_the_looping_piece_is_decoded_again(loop, precision, tmp_path):
    model = MODELS / f"gguf/cohere-transcribe-2.0-{precision}.gguf"
    recording = HOME / "datasets/ami" / loop.recording
    if not (CLI.exists() and model.exists() and recording.exists()):
        pytest.skip("mg-asr, 모델, AMI 녹음 가운데 없는 것이 있다")
    if precision == "F16" and BACKEND == "cpu":
        pytest.skip("F16 을 CPU 로 돌리면 F32 로 올려 약 13 GB 를 쓴다")

    spans = [(loop.begin, loop.end), (loop.begin, loop.loop_begin), (loop.loop_end, loop.end)]
    paths = []
    for number, (begin, end) in enumerate(spans):
        audio, rate = soundfile.read(recording, start=begin, stop=end, dtype="int16")
        paths.append(tmp_path / f"{number}.wav")
        soundfile.write(paths[-1], audio, rate, subtype="PCM_16")
    done = subprocess.run(
        [str(CLI), "--model", str(model), "--backend", BACKEND, "--threads", THREADS]
        + ["--language", "en", "--pieces", *map(str, paths)],
        check=True,
        capture_output=True,
        text=True,
    )
    together, before_alone, after_alone = (json.loads(line) for line in done.stdout.splitlines())

    before, looping, after = together["pieces"]
    assert (looping["begin_sample"], looping["end_sample"]) == (
        loop.loop_begin - loop.begin,
        loop.loop_end - loop.begin,
    )
    # 처음 결과는 공식 FP32 와 글자까지 같고, 그대로 남는다
    assert hashlib.sha256(looping["first_text"].encode()).hexdigest() == loop.official_sha256
    assert longest_repeat(looping["first_text"]) > 100
    # 다시 푼 결과에는 묻혔던 말이 있고 긴 되풀이가 없다
    assert together["status"] == "ok" and together["failed_samples"] == []
    assert len(looping["parts"]) > 1 and not any(part["failed"] for part in looping["parts"])
    assert loop.recovered in " ".join(words(looping["text"]))
    assert longest_repeat(looping["text"]) < 20
    # 앞뒤 조각은 다시 풀지 않았고, 따로 돌린 것과 글도 단어 시각도 같다
    assert "parts" not in before and "parts" not in after
    assert before["text"] == before_alone["text"] and after["text"] == after_alone["text"]
    shift = (loop.loop_end - loop.begin) // 16  # ms
    assert together["words"][: before["word_count"]] == before_alone["words"]
    assert together["words"][-after["word_count"] :] == [
        [word, start + shift, end + shift] for word, start, end in after_alone["words"]
    ]
