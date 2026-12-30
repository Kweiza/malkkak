# /// script
# requires-python = ">=3.12"
# dependencies = ["numpy==2.4.2", "soxr==1.2.0"]
# ///
"""설치된 디버그 앱으로 녹음 하나를 끝까지 처리하고, 같은 소리를 이 컴퓨터의 도구로 돌린 결과와 견준다.

    uv run scripts/android/verify_pipeline.py -s <serial> [--kill] [--controls] [--language en] [--words <단어.tsv>] [--keep <폴더>] a.wav [b.wav ...]

WAV 여러 개는 0.8초씩 띄워 잇는다. 48kHz 로 올려 앱의 녹음 자리에 두므로 앱의 표본율 변환까지 거친다.
이 컴퓨터의 도구에는 앱이 실제로 엔진에 넣은 16kHz 파일을 꺼내 준다.
같은 엔진이라도 macOS 와 Android 는 수학 라이브러리가 달라 드물게 한 단어가 갈린다. 앱 탓인지 가리려면
scripts/asr/build_android.sh 가 만든 mg-asr 을 같은 기기에서 같은 16kHz 파일로 돌려 견준다.

  --kill      (1분 넘는 소리로) 한 번 더 처리하면서 앱을 세 번(전사 첫 조각 도중, 전사 도중, 화자 분리 도중) 강제 종료하고
              엔진 프로세스만 한 번 죽인다. 이어서 끝낸 결과가 한 번에 끝낸 것과 같은지 본다.
  --controls  Thermal Status 3, 「멈추기」, 처리 서비스의 시간 제한에서 쉬고 잇는지 본다.

  --language  모델이 같은 말을 되풀이해 토막으로 다시 푸는 조각은 한국어 자료에서 아직 못 찾았다. 그 길을 지나게 하려면
              bench/asr/tests/test_repeat.py 의 AMI 구간을 en 으로 돌린다.

  --words     자주 쓰는 단어를 등록해 두고 전사한다. 한 줄에 단어 하나, 발음은 탭으로 나눠 뒤에 쓴다(mg-asr --words 와 같은 꼴).
              --kill 과 함께 쓰면 전사하는 도중에 단어장을 비워, 이어서 해도 시작할 때의 단어를 끝까지 쓰는지도 본다.

앱의 자료(app.malgyeol.debug)를 비운다. 에뮬레이터에서만 쓴다. 전사한 글은 --keep 폴더에만 남긴다.
필요한 것: 이 저장소의 PC 빌드(cmake --build native/build/host), scripts/align/test.sh 가 만든 라이브러리.
"""

from __future__ import annotations

import argparse
import ctypes as c
import difflib
import hashlib
import json
import os
import re
import sqlite3
import struct
import subprocess
import sys
import tempfile
import time
import uuid
from collections.abc import Iterator
from contextlib import contextmanager
from pathlib import Path
from typing import NamedTuple

import numpy as np
import soxr

ROOT = Path(__file__).resolve().parents[2]
SHARED = Path(os.environ.get("MALGYEOL_HOME", Path.home() / "Developments/malgyeol"))
ASR_MODEL = SHARED / "models/cohere-transcribe-2.0/gguf/cohere-transcribe-2.0-Q8_0.gguf"
DIAR_MODEL = SHARED / "models/nemotron-3-diarization/gguf/nemotron3-diar-bf16.gguf"
MODELS = {"asr-q8_0": ASR_MODEL, "diar-bf16": DIAR_MODEL}
CATALOG = ROOT / "core/modelmanager/src/main/resources/models/catalog.json"
INSTALLED_AT = 1_767_000_000  # 증서와 파일의 시각이 같기만 하면 된다
ADB = Path(os.environ.get("ANDROID_HOME", Path.home() / "Library/Android/sdk")) / "platform-tools/adb"
PACKAGE = "app.malgyeol.debug"
DATABASE = "databases/malgyeol.db"
TOOLS = ROOT / "native/build/host"
PRESET_OFFLINE = 0
SPEAKERS = 8
TIME_LIMIT_KEY = "media_processing_fgs_timeout_duration"
DONE = "__done__"
FAILED = "__failed__"
ANIMATION = "animator_duration_scale"
TRANSFER = "/data/local/tmp/malgyeol_transfer"
LABEL = r' (?:text|content-desc)="([^"]+)"'


# ---- 기기 ----


class Device:
    def __init__(self, serial: str):
        self.serial = serial
        if self.shell("getprop ro.boot.qemu") != "1":
            sys.exit("에뮬레이터가 아니다. 이 시험은 앱의 자료를 비우므로 폰에서 돌리지 않는다.")

    def adb(self, *args: str, **kwargs) -> subprocess.CompletedProcess:
        return subprocess.run([ADB, "-s", self.serial, *args], check=True, capture_output=True, **kwargs)

    def adb_again(self, *args: str) -> bytes:
        """여러 번 해도 결과가 같은 명령. 다른 일이 adb 서버를 다시 띄워 연결이 끊기면 다시 한다."""
        for _ in range(4):
            try:
                return self.adb(*args).stdout
            except subprocess.CalledProcessError as error:
                said = error.stderr
                time.sleep(5)
        sys.exit(f"adb {args[0]} 가 되지 않는다: {said.decode(errors='replace')[-300:]}")

    def shell(self, command: str) -> str:
        """바쁜 기기에서는 adb 가 아무 말 없이 빈 답을 주기도 한다. 끝까지 돌았다는 표시가 없으면 다시 묻는다."""
        for _ in range(10):
            done = subprocess.run([ADB, "-s", self.serial, "shell", f"{command}\necho {DONE}"], capture_output=True, text=True)
            answer, mark, _ = done.stdout.rpartition(DONE)
            if mark:
                return answer.strip()
            time.sleep(1)
        sys.exit(f"adb 가 답하지 않는다: {done.stderr}")

    def app(self, command: str) -> str:
        return self.shell(f"run-as {PACKAGE} sh -c '{command}'")

    def write(self, source: Path, path: str) -> None:
        # exec-in 으로 바로 흘려 넣으면 끝이 잘린다. 올린 뒤 기기 안에서 옮긴다.
        self.adb_again("push", "-Z", str(source), TRANSFER)
        self.app(f"mkdir -p {os.path.dirname(path)}")
        self.shell(f"cat {TRANSFER} | run-as {PACKAGE} sh -c 'cat > {path}'; rm {TRANSFER}")
        size = self.app(f"stat -c %s {path}")
        assert size == str(source.stat().st_size), f"{path}: {size} 바이트만 들어갔다"

    def read(self, path: str) -> bytes:
        return self.adb_again("exec-out", f"run-as {PACKAGE} cat {path}")

    def query(self, sql: str) -> list[list[str]]:
        """읽지 못한 것을 빈 답으로 돌려주지 않는다. 앱이 쓰느라 잠깐 잠긴 것은 다시 묻는다."""
        assert "'" not in sql, "run-as 에 넘기는 작은따옴표와 섞인다"
        for _ in range(10):
            out = self.app(f'sqlite3 -readonly {DATABASE} "{sql}" 2>&1 || echo {FAILED}')
            if not out.endswith(FAILED):
                return [line.split("|") for line in out.splitlines() if line]
            time.sleep(1)
        sys.exit(f"DB 를 읽지 못했다: {out}")

    def pid(self, name: str) -> str:
        return self.shell(f"pidof {name}")

    def stop(self) -> None:
        self.shell(f"am force-stop {PACKAGE}")
        while self.pid(PACKAGE) or self.pid(f"{PACKAGE}:engine"):
            time.sleep(0.1)

    def open(self) -> None:
        self.shell(f"cmd statusbar collapse; am start -W -n {PACKAGE}/app.malgyeol.MainActivity")

    def sleep(self) -> None:
        """화면을 끈다. 사람이 쓰는 방식이기도 하고, 화면을 그리는 데 드는 CPU 도 아낀다."""
        self.shell("input keyevent KEYCODE_SLEEP")

    def wake(self) -> None:
        self.shell("input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard")

    def tap(self, text: str, timeout: float = 90) -> None:
        """글이 [text] 를 품은 것을 찾아 누른다."""
        self.wake()
        with self.without_animation():
            self.tap_when_seen(text, timeout)

    @contextmanager
    def without_animation(self) -> Iterator[None]:
        """화면이 계속 움직이면 화면을 읽지 못한다. 읽는 동안만 멈추고 기기에 있던 값으로 되돌린다."""
        before = self.shell(f"settings get global {ANIMATION}")
        self.shell(f"settings put global {ANIMATION} 0")
        try:
            yield
        finally:
            self.shell(f"settings delete global {ANIMATION}" if before == "null" else f"settings put global {ANIMATION} {before}")

    def tap_when_seen(self, text: str, timeout: float) -> None:
        x, y = self.locate(text, timeout)
        time.sleep(0.5)  # 전환이 끝나기를 기다린다
        # 두 번 누르면 바뀐 화면의 다른 단추가 눌린다. 다시 묻는 shell 을 쓰지 않는다.
        self.adb("shell", f"input tap {x} {y}")

    def locate(self, text: str, timeout: float) -> tuple[int, int]:
        """글이나 읽어 주는 이름이 [text] 를 품은 것의 가운데."""
        deadline = time.time() + timeout
        seen: list[str] = []
        while time.time() < deadline:
            # 읽지 못하면 앞서 읽은 것이 남는다. 지우고 읽는다.
            screen = self.shell("cd /data/local/tmp; rm -f ui.xml; uiautomator dump ui.xml >/dev/null 2>&1; cat ui.xml 2>/dev/null")
            seen = re.findall(LABEL, screen)
            for node in re.findall(r"<node [^>]+>", screen):
                if any(text in label for label in re.findall(LABEL, node)):
                    x0, y0, x1, y1 = map(int, re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', node).groups())
                    return (x0 + x1) // 2, (y0 + y1) // 2
            time.sleep(0.5)
        sys.exit(f"화면에서 「{text}」 를 찾지 못했다. 보이는 것: {seen}")


# ---- 준비 ----


def read_wav(path: Path) -> tuple[int, np.ndarray]:
    """앱과 모델 자료가 쓰는 16비트 정수와 32비트 실수 모노만 읽는다."""
    data = path.read_bytes()
    assert data[:4] == b"RIFF" and data[8:12] == b"WAVE", f"WAV 가 아니다: {path}"
    at, rate, kind, samples = 12, 0, None, None
    while at + 8 <= len(data):
        name, size = data[at : at + 4], struct.unpack_from("<I", data, at + 4)[0]
        if name == b"fmt ":
            tag, channels, rate, _, _, bits = struct.unpack_from("<HHIIHH", data, at + 8)
            assert channels == 1 and (tag, bits) in ((1, 16), (3, 32)), f"읽지 못하는 꼴: {tag} {bits} {channels}"
            kind = np.dtype("<i2") if tag == 1 else np.dtype("<f4")
        elif name == b"data":
            samples = np.frombuffer(data, kind, min(size, len(data) - at - 8) // kind.itemsize, at + 8)
        at += 8 + size + size % 2
    return rate, samples / 32768 if samples.dtype.kind == "i" else samples


def write_recording(sources: list[Path], out: Path) -> float:
    """앱이 녹음한 것과 같은 48kHz 16비트 모노."""
    parts = []
    for source in sources:
        rate, samples = read_wav(source)
        parts += [soxr.resample(samples.astype(np.float64), rate, 48_000, quality="VHQ"), np.zeros(int(0.8 * 48_000))]
    audio = np.concatenate(parts[:-1])
    pcm = np.round(np.clip(audio, -1, 32767 / 32768) * 32768).astype("<i2").tobytes()
    # 앱의 WavHeader 와 같은 80바이트. 짧으면 앱의 복구가 머리를 다시 쓸 때 앞의 소리를 덮는다.
    header = b"RIFF" + struct.pack("<I", 72 + len(pcm)) + b"WAVEJUNK" + struct.pack("<I28x", 28)
    header += b"fmt " + struct.pack("<IHHIIHH", 16, 1, 1, 48_000, 96_000, 2, 16)
    out.write_bytes(header + b"data" + struct.pack("<I", len(pcm)) + pcm)
    return len(audio) / 48_000


def install_models(device: Device) -> None:
    """모델 관리가 설치를 마친 뒤와 같은 자리에 파일과 증서를 둔다. 목록에 고정된 해시와 이 컴퓨터의 파일을 먼저 맞춰 본다."""
    device.stop()
    for spec in json.loads(CATALOG.read_text()):
        source = MODELS.get(spec["id"])
        if source is None:
            continue
        pinned = spec["file"]
        with source.open("rb") as file:
            digest = hashlib.file_digest(file, "sha256").hexdigest()
        assert digest == pinned["sha256"], f"목록과 다른 파일이다: {source}"
        folder = f"files/models/{spec['id']}/{digest[:12]}"
        path = f"{folder}/{pinned['name']}"
        if device.app(f"stat -c %s {path} 2>/dev/null") != str(pinned["size"]):
            device.write(source, path)
        device.app(f"touch -d @{INSTALLED_AT} {path}")
        receipt = {key: spec[key] for key in ("id", "revision", "precision")}
        receipt |= {key: pinned[key] for key in ("name", "size", "sha256")}
        receipt |= {"lastModified": INSTALLED_AT * 1000, "installedAt": INSTALLED_AT * 1000}
        with tempfile.NamedTemporaryFile("w") as draft:
            draft.write(json.dumps(receipt))
            draft.flush()
            device.write(Path(draft.name), f"{folder}/receipt.json")


class Choice(NamedTuple):
    language: str
    words: Path | None

    def terms(self) -> list[list[str]]:
        return [line.split("\t") for line in self.words.read_text().splitlines() if line] if self.words else []


def write_dictionary(device: Device, terms: list[list[str]]) -> None:
    """앱을 끈 채로 단어장을 이것만 든 것으로 바꾼다."""
    def quoted(text: str) -> str:
        return "'" + text.replace("'", "''") + "'"

    sql = ["DELETE FROM dictionary_terms;"]
    for i, (text, *readings) in enumerate(terms, 1):
        sql.append(f"INSERT INTO dictionary_terms (id, text) VALUES ({i}, {quoted(text)});")
        sql += [f"INSERT INTO dictionary_aliases (term_id, text) VALUES ({i}, {quoted(reading)});" for reading in readings]
    with tempfile.NamedTemporaryFile("w") as draft:
        # 외래 키를 켜야 지운 단어의 발음도 함께 지워진다.
        draft.write("\n".join(["PRAGMA foreign_keys = ON;", "BEGIN;", *sql, "COMMIT;"]))
        draft.flush()
        device.write(Path(draft.name), "cache/words.sql")
    device.app(f"sqlite3 {DATABASE} < cache/words.sql; rm cache/words.sql")
    assert device.query("select count(*) from dictionary_terms") == [[str(len(terms))]]


def start_over(device: Device) -> None:
    """녹음, 결과, 설정을 비운다. 앞선 시험이 바꾼 설정(화자 나누기 끄기 등)이 남으면 끝나지 않을 단계를 기다린다. 모델은 둔다."""
    device.stop()
    device.app("rm -rf files/recordings files/datastore databases")


def seed_recording(device: Device, recording: Path) -> None:
    """녹음 파일만 둔다. 앱을 열면 복구가 목록에 올린다."""
    start_over(device)
    device.write(recording, f"files/recordings/{uuid.uuid4()}/audio.wav")
    device.open()
    device.tap("확인")
    device.tap("되살린 녹음")


# ---- 처리 ----


def press(device: Device, button: str) -> None:
    """처리를 시작하거나 잇는 단추를 누르고 화면을 끈다. 누르자마자 끄면 누른 것이 취소된다."""
    states = "select stage, state from processing_runs"
    before = device.query(states)
    device.tap(button)
    for _ in range(100):
        if device.query(states) != before:
            return device.sleep()
        time.sleep(0.2)
    sys.exit(f"「{button}」 를 눌렀는데 아무 일도 일어나지 않았다")


class Progress:
    """처리가 어디쯤인지 DB 로 본다. 엔진 프로세스가 가장 많이 쓴 메모리도 함께 잰다."""

    def __init__(self, device: Device):
        self.device = device
        self.peak: dict[str, dict[str, int]] = {}
        self.spent: dict[str, float] = {}
        self._last = time.time()

    def look(self) -> dict[str, tuple[str, int, str]]:
        if not self.device.pid(PACKAGE):
            sys.exit("앱이 죽었다.\n" + self.device.shell("logcat -d -b crash -t 60"))
        rows = self.device.query("select stage, state, processed_samples, coalesce(error_code, 0) from processing_runs")
        runs = {stage: (state, int(samples), error) for stage, state, samples, error in rows}
        now = time.time()
        running = next((stage for stage, run in runs.items() if run[0] == "RUNNING"), None)
        if running:
            self.spent[running] = self.spent.get(running, 0) + now - self._last
            self._memory(running)
        self._last = now
        return runs

    def _memory(self, stage: str) -> None:
        pid = self.device.pid(f"{PACKAGE}:engine")
        if not pid:
            return
        for key, value in re.findall(r"(RssAnon|RssFile|VmHWM):\s+(\d+)", self.device.app(f"cat /proc/{pid}/status")):
            peak = self.peak.setdefault(stage, {})
            peak[key] = max(peak.get(key, 0), int(value))

    def wait(self, reached, what: str, timeout: float = 3600) -> None:
        deadline = time.time() + timeout
        while time.time() < deadline:
            runs = self.look()
            if reached(runs):
                return
            bad = {stage: run for stage, run in runs.items() if run[0] in ("FAILED", "PAUSED", "CANCELLED")}
            if bad:
                sys.exit(f"{what} 를 기다리다 멈췄다: {bad}")
            time.sleep(2)
        sys.exit(f"{what} 까지 가지 못했다: {self.look()}")


def is_done(runs) -> bool:
    return len(runs) == 2 and all(run[0] == "DONE" for run in runs.values())


def pull_speech(device: Device, progress: Progress, out: Path) -> None:
    """처리하는 동안만 있는 16kHz 파일을 꺼낸다."""
    for _ in range(300):
        progress.look()
        found = device.app("ls files/recordings/*/speech16k.wav 2>/dev/null")
        if found:
            out.write_bytes(device.read(found))
            return
        time.sleep(0.2)
    sys.exit("16kHz 파일이 생기지 않았다")


def dump(device: Device, folder: Path) -> dict:
    """앱을 끄고 DB 를 꺼내 읽는다."""
    device.stop()
    folder.mkdir(parents=True, exist_ok=True)
    for suffix in ("", "-wal", "-shm"):
        if device.app(f"ls {DATABASE}{suffix} 2>/dev/null"):
            (folder / f"malgyeol.db{suffix}").write_bytes(device.read(DATABASE + suffix))
    return read_result(folder / "malgyeol.db")


def read_result(path: Path) -> dict:
    """DB 번호는 빼고 견줄 것만 남긴다."""
    db = sqlite3.connect(path)
    assert db.execute("pragma integrity_check").fetchone() == ("ok",)
    asr, diar = (
        db.execute("select id from processing_runs where stage = ?", (stage,)).fetchone()[0]
        for stage in ("TRANSCRIBE", "DIARIZE")
    )
    activity = db.execute(
        "select first_frame, speaker_count, probabilities from speaker_activity where run_id = ? order by first_frame", (diar,)
    ).fetchall()
    probabilities = [np.frombuffer(blob, "<f4").reshape(-1, count) for _, count, blob in activity]
    frames = 0
    for (first, _, _), block in zip(activity, probabilities, strict=True):
        assert first == frames, f"프레임이 이어지지 않는다: {first} != {frames}"
        frames += len(block)
    slot = "(select slot from speakers where id = {})"
    return {
        "runs": db.execute(
            "select stage, engine_precision, engine_runtime, engine_settings, engine_device_name, npu_model_sha256,"
            " npu_failures, used_device, accelerator_share, processed_samples, total_samples from processing_runs order by id"
        ).fetchall(),
        "pieces": db.execute(
            "select begin_sample, end_sample, text, is_failed, device, accelerator_share from transcript_pieces where run_id = ? order by ordinal", (asr,)
        ).fetchall(),
        "words": db.execute(
            "select text, start_ms, end_ms, piece from words where run_id = ? order by ordinal", (asr,)
        ).fetchall(),
        "changes": db.execute(
            "select first_word, last_word - first_word + 1, original, substr(p.text, text_start + 1, text_end - text_start), word"
            " from word_changes c join transcript_pieces p on p.run_id = c.run_id and p.ordinal = c.piece"
            " where c.run_id = ? order by c.ordinal", (asr,),
        ).fetchall(),
        "snapshots": db.execute("select count(*) from run_words").fetchone()[0],
        "speakers": db.execute(
            f"select {slot.format('speaker_id')}, confidence, is_uncertain, is_overlapped, {slot.format('other_speaker_id')}"
            " from word_speakers where run_id = ? order by word", (asr,),
        ).fetchall(),
        "utterances": db.execute(
            f"select first_word, last_word, start_ms, end_ms, {slot.format('speaker_id')} from utterances where run_id = ? order by id",
            (asr,),
        ).fetchall(),
        "probabilities": np.concatenate(probabilities),
    }


# ---- 견주기 ----


def run_on_pc(speech: Path, folder: Path, choice: Choice) -> dict:
    listed = ["--words", choice.words] if choice.words else []
    said = subprocess.run(
        [TOOLS / "asr/mg-asr", "--model", ASR_MODEL, "--backend", "cpu", "--language", choice.language, *listed, "--pieces", speech],
        check=True, capture_output=True, text=True,
    )
    result = json.loads(said.stdout.strip().splitlines()[-1])
    (folder / "pc-asr.json").write_text(json.dumps(result, ensure_ascii=False, indent=1))
    return {"asr": result, "probabilities": diarize_on_pc(speech)}


def diarize_on_pc(speech: Path) -> np.ndarray:
    """mg-diar 은 16비트만 받는다. 앱과 똑같은 float32 를 넣으려고 C ABI 를 바로 부른다."""
    lib = c.CDLL(str(TOOLS / "diar/libmalgyeol_diar.dylib"))
    lib.mg_diar_last_error.restype = c.c_char_p
    lib.mg_diar_frames_available.restype = c.c_int64

    def call(name: str, *args) -> None:
        if getattr(lib, name)(*args) != 0:
            raise RuntimeError(f"{name}: {lib.mg_diar_last_error().decode()}")

    model, session, config = c.c_void_p(), c.c_void_p(), (c.c_int32 * 6)()
    call("mg_diar_model_open", str(DIAR_MODEL).encode(), c.byref(model))
    call("mg_diar_preset_config", PRESET_OFFLINE, config)
    call("mg_diar_session_open", model, config, c.byref(session))
    rate, samples = read_wav(speech)
    assert rate == 16_000
    samples = np.ascontiguousarray(samples, "<f4")
    call("mg_diar_push_f32", session, samples.ctypes.data_as(c.c_void_p), c.c_size_t(len(samples)), None)
    call("mg_diar_flush", session)
    count = lib.mg_diar_frames_available(session)
    out, first, read = np.zeros((count, SPEAKERS), "<f4"), c.c_int64(), c.c_size_t()
    call(
        "mg_diar_read_frames", session, out.ctypes.data_as(c.c_void_p), c.c_size_t(count), c.byref(first), c.byref(read),
    )
    assert (first.value, read.value) == (0, count)
    lib.mg_diar_session_close(session)
    lib.mg_diar_model_close(model)
    return out


def attribute_on_pc(words: list, probabilities: np.ndarray):
    sys.path.insert(0, str(ROOT / "bench/align"))
    from aligner import attribute
    from words import Word

    return attribute([Word(text, start / 1000, end / 1000) for text, start, end in words], probabilities)


class Checks:
    def __init__(self):
        self.failed = 0

    def check(self, name: str, ok: bool, detail: str = "", words: tuple[str, str] = ("같음", "다름")) -> None:
        self.failed += not ok
        print(f"  {words[0] if ok else words[1]}  {name}{'  ' + detail if detail else ''}", flush=True)


def compare_with_pc(checks: Checks, app: dict, pc: dict, terms: list[list[str]]) -> None:
    said = pc["asr"]
    ours, theirs = [w[:3] for w in app["words"]], [tuple(w) for w in said["words"]]
    text = " ".join(piece[2].strip() for piece in app["pieces"] if piece[2].strip())
    checks.check("전사한 글", text == said["text"].strip())
    spans = [
        (part["begin_sample"], part["end_sample"], part.get("failed", False))
        for piece in said["pieces"] for part in piece.get("parts", [piece])
    ]
    checks.check(
        "구간", spans == [(piece[0], piece[1], bool(piece[3])) for piece in app["pieces"]],
        f"조각 {len(said['pieces'])}개, 다시 푼 것 {sum('parts' in piece for piece in said['pieces'])}개,"
        f" 구간 {len(spans)}개, 전사하지 못한 구간 {sum(span[2] for span in spans)}개",
    )
    matcher = difflib.SequenceMatcher(None, [w[0] for w in ours], [w[0] for w in theirs], autojunk=False)
    pairs = [(ours[m.a + i], theirs[m.b + i]) for m in matcher.get_matching_blocks() for i in range(m.size)]
    drift = max((max(abs(a[1] - b[1]), abs(a[2] - b[2])) for a, b in pairs), default=0)
    checks.check(
        "단어와 시각", ours == theirs,
        f"단어 {len(ours)}개 가운데 {max(len(ours), len(theirs)) - len(pairs)}개가 다름, 같은 단어의 시각 차이 최대 {drift}ms",
    )

    changes = [
        (change["first_word"], change["word_count"], change["original"], change["text"], terms[change["list_index"]][0])
        for change in said.get("changes", [])
    ]
    checks.check("자주 쓰는 단어로 바꾼 곳", changes == app["changes"], f"{len(changes)}군데")
    checks.check("끝난 뒤에 남지 않는 단어장 사본", app["snapshots"] == 0)

    probabilities = pc["probabilities"]
    same_shape = probabilities.shape == app["probabilities"].shape
    gap = float(np.abs(probabilities - app["probabilities"]).max()) if same_shape else float("nan")
    checks.check("화자 확률", same_shape and gap < 0.01, f"{app['probabilities'].shape}, 차이 최대 {gap:.2e}")

    # 앱의 글로 배정한다. PC 의 글로 하면 단어 하나만 달라도 뒤가 모두 어긋나 배정이 틀린 것처럼 보인다.
    expected = attribute_on_pc(ours, probabilities)
    slots = [(w.word.speaker, w.uncertain, w.overlapped, w.other_speaker) for w in expected.words]
    actual = [(s[0], bool(s[2]), bool(s[3]), s[4]) for s in app["speakers"]]
    checks.check("단어의 화자", slots == actual, f"화자 {len({s[0] for s in actual} - {None})}명, 불확실 {sum(s[1] for s in actual)}개")
    lines = [(u.first_word, u.first_word + u.word_count - 1, u.speaker) for u in expected.utterances]
    checks.check("발화", lines == [(u[0], u[1], u[4]) for u in app["utterances"]], f"{len(lines)}개")


def difference(one: list, other: list) -> str:
    """어디서 갈렸는지만 말한다. 전사한 글은 화면에도 남기지 않는다."""
    first = next((i for i, (a, b) in enumerate(zip(one, other)) if a != b), min(len(one), len(other)))
    return f"{len(one)}개와 {len(other)}개, {first}번째부터 다름"


def compare_runs(checks: Checks, whole: dict, resumed: dict) -> None:
    for key, name in (
        ("runs", "엔진 기록"), ("pieces", "조각"), ("words", "단어와 시각"), ("speakers", "단어의 화자"), ("utterances", "발화"),
        ("changes", "자주 쓰는 단어로 바꾼 곳"),
    ):
        checks.check(name, whole[key] == resumed[key], "" if whole[key] == resumed[key] else difference(whole[key], resumed[key]))
    a, b = whole["probabilities"], resumed["probabilities"]
    gap = float(np.abs(a - b).max()) if a.shape == b.shape else float("nan")
    checks.check("화자 확률", gap == 0, f"{b.shape}, 차이 최대 {gap:.2e}")


# ---- 흐름 ----


def start(device: Device, recording: Path, choice: Choice) -> Progress:
    """녹음을 두고 전사를 시작한다. 앱에는 언어를 고르는 자리가 없어, 한국어가 아니면 막 시작한 처리의 언어를 바꿔 잇는다."""
    seed_recording(device, recording)
    if choice.words:
        device.stop()
        write_dictionary(device, choice.terms())
        device.open()
        device.tap("되살린 녹음")
    press(device, "전사 시작")
    if choice.language != "ko":
        device.stop()
        letters = ",".join(str(ord(letter)) for letter in choice.language)  # 따옴표가 이미 두 겹이라 글자 번호로 적는다
        device.app(f'sqlite3 {DATABASE} "update processing_runs set language = char({letters})"')
        assert device.query("select distinct language from processing_runs") == [[choice.language]]
        device.open()
        device.sleep()
    return Progress(device)


def wait_until_engine_is_gone(device: Device) -> None:
    """끝까지 갔든 멈췄든 엔진 프로세스는 일 하나만 하고 없어진다."""
    for _ in range(60):
        if not device.pid(f"{PACKAGE}:engine"):
            return
        time.sleep(1)
    sys.exit("일이 끝난 뒤에도 엔진 프로세스가 남아 있다")


def process_whole(device: Device, recording: Path, folder: Path, choice: Choice) -> tuple[dict, Progress]:
    progress = start(device, recording, choice)
    pull_speech(device, progress, folder / "speech16k.wav")
    progress.wait(is_done, "끝")
    wait_until_engine_is_gone(device)
    return dump(device, folder / "whole"), progress


def process_with_kills(device: Device, recording: Path, folder: Path, choice: Choice) -> dict:
    progress = start(device, recording, choice)

    def samples(stage: str):
        return lambda runs: runs.get(stage, ("", 0, ""))[1]

    def reopen(what: str, is_there, while_closed=lambda: None) -> None:
        before = progress.look()
        device.stop()
        if not is_there(before):
            sys.exit(f"{what}에 죽이려 했으나 이미 지나갔다: {before}. 더 긴 소리로 한다.")
        while_closed()
        device.wake()
        device.open()
        time.sleep(3)
        device.sleep()
        print(f"  강제 종료: {what}, 저장된 자리 {({s: r[1] for s, r in before.items()})}", flush=True)

    said, heard = samples("TRANSCRIBE"), samples("DIARIZE")
    progress.wait(lambda runs: runs["TRANSCRIBE"][0] == "RUNNING", "전사 시작")
    time.sleep(1)
    reopen("첫 조각이 끝나기 전", lambda runs: said(runs) == 0)
    progress.wait(lambda runs: said(runs) > 0, "전사 첫 조각")
    reopen("전사 도중", lambda runs: runs["TRANSCRIBE"][0] == "RUNNING", while_closed=lambda: write_dictionary(device, []))

    reached = said(progress.look())
    progress.wait(lambda runs: said(runs) > reached or runs["TRANSCRIBE"][0] == "DONE", "전사 다음 조각")
    main = device.pid(PACKAGE)
    failed = []
    while not failed:
        # 전사와 화자 분리 사이에는 엔진이 일하지 않는다. 그때 죽인 것은 실패가 아니므로 일할 때까지 되풀이한다.
        engine = device.pid(f"{PACKAGE}:engine")
        if engine:
            device.app(f"kill -9 {engine} 2>/dev/null")
        time.sleep(1)
        runs = progress.look()
        failed = [(stage, run) for stage, run in runs.items() if run[0] == "FAILED"]
        if is_done(runs):
            sys.exit("처리가 너무 빨리 끝나 엔진을 죽이지 못했다. 더 긴 소리로 한다.")
    alive = device.pid(PACKAGE) == main
    print(f"  엔진만 죽임: {failed[0]}, 앱 본체는 {'그대로 살아 있다' if alive else '함께 죽었다'}", flush=True)
    assert alive
    device.open()
    device.tap("되살린 녹음")
    press(device, "이어서 하기")

    progress.wait(lambda runs: heard(runs) > 0 or is_done(runs), "화자 분리 첫 조각")
    reopen("화자 분리 도중", lambda runs: runs["DIARIZE"][0] == "RUNNING")
    progress.wait(is_done, "끝")
    return dump(device, folder / "resumed")


def process_with_controls(device: Device, recording: Path, folder: Path, _choice: Choice) -> dict:
    """뜨거울 때, 사용자가 멈출 때, 시스템이 정한 시간을 다 썼을 때 쉬고 잇는지 본다."""
    seed_recording(device, recording)
    progress = Progress(device)

    def expect(stage: str, state: str, reason: str, what: str, timeout: float = 120) -> None:
        deadline = time.time() + timeout
        while time.time() < deadline:
            rows = device.query("select stage, state, coalesce(pause_reason, 0) from processing_runs")
            if [stage, state, reason] in rows:
                assert device.pid(PACKAGE), "앱이 죽었다"
                print(f"  {what}: {stage} {state}{'' if reason == '0' else ' ' + reason}", flush=True)
                return
            time.sleep(0.5)
        sys.exit(f"{what}: {stage} {state} {reason} 를 기다렸으나 {rows}")

    def engine_memory() -> int:
        """엔진 프로세스가 계산하느라 잡은 메모리(MB). 없으면 0."""
        pid = device.pid(f"{PACKAGE}:engine")
        held = re.search(r"RssAnon:\s+(\d+)", device.app(f"cat /proc/{pid}/status")) if pid else None
        return int(held.group(1)) // 1024 if held else 0

    def engine_working() -> None:
        """모델을 다 열고 계산을 시작했다. 계산하는 도중에 멈추는 것을 보려고 기다린다."""
        for _ in range(180):
            if engine_memory() > 250:
                return
            time.sleep(1)
        sys.exit("엔진이 계산을 시작하지 않는다")

    try:
        device.shell("cmd thermalservice override-status 3")
        device.tap("전사 시작")
        expect("TRANSCRIBE", "PAUSED", "HEAT", "Thermal Status 3")
        assert has_text(device, "식으면 저절로"), "화면이 까닭을 말하지 않는다"
        device.shell("cmd thermalservice override-status 0")
        expect("TRANSCRIBE", "RUNNING", "0", "식은 뒤")

        engine_working()
        device.tap("멈추기")
        expect("TRANSCRIBE", "CANCELLED", "0", "멈추기")
        wait_until_engine_is_gone(device)

        device.shell(f"device_config put activity_manager {TIME_LIMIT_KEY} 15000")
        device.tap("이어서 하기")
        expect("TRANSCRIBE", "RUNNING", "0", "이어서 하기")
        engine_working()
        device.shell("input keyevent KEYCODE_HOME")  # 앱이 뒤에 있는 동안만 시간이 간다
        expect("TRANSCRIBE", "PAUSED", "TIME_LIMIT", "시간 제한")
        wait_until_engine_is_gone(device)
        time.sleep(10)  # 제때 멈추지 않은 앱을 시스템이 죽이는 데 걸리는 시간보다 길다
        assert device.pid(PACKAGE), "시간 제한 뒤에 앱이 죽었다"
    finally:
        device.shell(f"device_config delete activity_manager {TIME_LIMIT_KEY}; cmd thermalservice reset")
    device.open()
    expect("TRANSCRIBE", "RUNNING", "0", "앱을 다시 연 뒤")
    device.sleep()
    progress.wait(is_done, "끝")
    return dump(device, folder / "controlled")


def has_text(device: Device, text: str) -> bool:
    device.shell("uiautomator dump /data/local/tmp/ui.xml")
    return text in device.shell("cat /data/local/tmp/ui.xml")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("-s", dest="serial", required=True)
    parser.add_argument("--kill", action="store_true")
    parser.add_argument("--controls", action="store_true")
    parser.add_argument("--language", default="ko")
    parser.add_argument("--words", type=Path)
    parser.add_argument("--keep", type=Path)
    parser.add_argument("audio", nargs="+", type=Path)
    args = parser.parse_args()
    choice = Choice(args.language, args.words)
    if args.controls and choice != Choice("ko", None):
        parser.error("--controls 는 한국어로, 단어 없이만 한다")

    device = Device(args.serial)
    checks = Checks()
    with tempfile.TemporaryDirectory() as scratch:
        folder = args.keep or Path(scratch)
        folder.mkdir(parents=True, exist_ok=True)
        recording = folder / "recording48k.wav"
        seconds = write_recording(args.audio, recording)
        install_models(device)

        print(f"== 한 번에 처리 ({seconds:.1f}초 녹음)", flush=True)
        whole, progress = process_whole(device, recording, folder, choice)
        for run in whole["runs"]:
            stage, spent, peak = run[0], progress.spent.get(run[0], 0), progress.peak.get(run[0], {})
            print(f"  {stage}: {run[1:8]}")
            print(f"    약 {spent:.0f}초, 엔진 메모리 최대 " + ", ".join(f"{k} {v // 1024}MB" for k, v in sorted(peak.items())))
        print("== 이 컴퓨터의 도구와 견주기", flush=True)
        compare_with_pc(checks, whole, run_on_pc(folder / "speech16k.wav", folder, choice), choice.terms())
        for wanted, title, process in (
            (args.kill, "죽이고 이어서 처리", process_with_kills),
            (args.controls, "쉬고 멈추며 처리", process_with_controls),
        ):
            if wanted:
                print(f"== {title}", flush=True)
                resumed = process(device, recording, folder, choice)
                print("== 한 번에 처리한 것과 견주기", flush=True)
                compare_runs(checks, whole, resumed)
    print("통과" if checks.failed == 0 else f"다른 것 {checks.failed}가지")
    sys.exit(checks.failed != 0)


if __name__ == "__main__":
    main()
