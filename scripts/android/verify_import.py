# /// script
# requires-python = ">=3.12"
# dependencies = ["numpy==2.4.2"]
# ///
"""설치된 디버그 앱에 형식별 파일을 공유 메뉴의 길로 넣고, 가져온 소리를 ffmpeg 이 푼 것과 견준다.

    uv run scripts/android/verify_import.py -s <serial> [--only 이름,이름] [--hour] [--broken] [--flow] [--keep <폴더>]

파일은 여기서 ffmpeg 으로 만든다. 길이의 차이와, 처음 · 가운데 · 끝에서 소리가 놓인 자리의 차이(ms)를 잰다.
가져오지 못해야 하는 파일은 화면에 나온 까닭을 견준다.

  --hour  한 시간짜리 M4A 하나로 걸린 시간과 앱의 메모리를 잰다.
  --broken  아무 데나 몇 바이트씩 망가뜨린 파일 60개를 넣고, 앱이 튕기지 않고 끝까지 가는지 본다.
  --flow  app/e2e 의 ImportFlowTest(여러 파일, 취소, 강제 종료, 공간 부족)와 ExportFlowTest 에 쓸 파일을 기기에 넣고 돌린다.

앱의 자료(app.malgyeol.debug)를 비운다. 에뮬레이터에서만 쓴다.
필요한 것: ffmpeg, FLEURS 한국어 소리(~/Developments/malgyeol/datasets/fleurs-ko_kr).
"""

from __future__ import annotations

import argparse
import os
import random
import re
import shutil
import sqlite3
import struct
import subprocess
import sys
import tempfile
import time
import wave
import xml.etree.ElementTree as ET
from concurrent.futures import ThreadPoolExecutor
from contextlib import closing
from dataclasses import dataclass, field
from pathlib import Path

import numpy as np

SHARED = Path(os.environ.get("MALGYEOL_HOME", Path.home() / "Developments/malgyeol"))
SPEECH = SHARED / "datasets/fleurs-ko_kr/audio"
ADB = Path(os.environ.get("ANDROID_HOME", Path.home() / "Library/Android/sdk")) / "platform-tools/adb"
PACKAGE = "app.malgyeol.debug"
RECEIVER = f"{PACKAGE}/app.malgyeol.core.importer.ShareReceiverActivity"
FOLDER = "/sdcard/Download/malgyeol-import"
FLOW_FOLDER = "/data/local/tmp/malgyeol-import"
FLOW_SECONDS = 1500
SECONDS = 40

UNREADABLE = "읽을 수 없는 파일이에요"
NO_AUDIO = "소리가 들어 있지 않아요"
UNSUPPORTED = "풀 수 없는 소리 형식"

# 빈 시간을 무음으로 채워 원래 시간축을 지키게 한다. 그냥 풀면 ffmpeg 도 소리만 이어 붙인다.
KEEP_TIME = "aresample=async=1:min_hard_comp=0.1:first_pts=0,"


@dataclass
class Case:
    name: str
    """`{wav}` 는 말소리, 결과 이름은 뒤에 붙는다."""
    encode: str
    fails: str | None = None
    says: str | None = None
    keep_time: bool = False
    """ffmpeg 의 HE-AAC 해독기는 SBR 지연(21.8ms)을 빼지 않아 기준이 못 된다. 그때는 macOS 의 afconvert 로 푼다."""
    apple: bool = False
    """만든 파일을 일부러 망가뜨린다."""
    damage: str | None = None
    """Xing 머리가 없는 MP3 에서 안드로이드는 해독 지연 529 표본(48kHz 에서 11.02ms)을 빼고 ffmpeg 은 빼지 않는다."""
    max_lag_ms: float = 1.0
    max_length_ms: float = 60.0
    mime: str = "audio/*"
    """원본을 함께 두어야 하면 참, 두면 안 되면 거짓. 크기에 맡기면 None. 영상 경우는 크기로만 보면 두게 될 만큼 작다."""
    keeps: bool | None = None


VIDEO = "-f lavfi -i testsrc=size=160x120:rate=10"
COVER = "-f lavfi -i testsrc=size=300x300:rate=25:duration=0.04 -map 0:a -map 1:v -c:v mjpeg -disposition:v:0 attached_pic"
# 녹음은 제목으로 찾으므로 확장자를 뺀 이름이 서로 달라야 한다.
CASES = [
    Case("삼성꼴 48k 모노.m4a", "-i {wav} -ac 1 -c:a aac -b:a 128k"),
    Case("44k 스테레오.m4a", "-i {wav} -ar 44100 -c:a aac -b:a 128k"),
    Case("he-aac.m4a", "-i {wav} -ar 44100 -c:a aac_at -profile:a 4 -b:a 48k", apple=True),
    Case("adts.aac", "-i {wav} -c:a aac -b:a 128k"),
    Case("cbr.mp3", "-i {wav} -ar 44100 -c:a libmp3lame -b:a 128k"),
    Case("vbr 머리 없음.mp3", "-i {wav} -ar 44100 -c:a libmp3lame -q:a 4 -write_xing 0", max_lag_ms=12.1),
    Case("22k 낮은 표본율.mp3", "-i {wav} -ar 22050 -ac 1 -c:a libmp3lame -b:a 48k"),
    Case("16bit 44k 스테레오.wav", "-i {wav} -ar 44100 -c:a pcm_s16le"),
    Case("24bit 96k.wav", "-i {wav} -ar 96000 -c:a pcm_s24le"),
    Case("float.wav", "-i {wav} -c:a pcm_f32le"),
    Case("8bit 8k.wav", "-i {wav} -ar 8000 -ac 1 -c:a pcm_u8"),
    Case("mulaw 8k.wav", "-i {wav} -ar 8000 -ac 1 -c:a pcm_mulaw"),
    Case("alaw 8k 스테레오.wav", "-i {wav} -ar 8000 -c:a pcm_alaw"),
    Case("16bit.flac", "-i {wav} -c:a flac"),
    Case("24bit 96k.flac", "-i {wav} -ar 96000 -sample_fmt s32 -c:a flac"),
    Case("vorbis.ogg", "-i {wav} -c:a vorbis -strict -2 -ac 2"),
    Case("opus.ogg", "-i {wav} -c:a libopus -b:a 32k"),
    Case("영상 그릇의 opus.webm", "-i {wav} -c:a libopus -b:a 64k", mime="video/webm", keeps=True),
    Case("소리만 든.mp4", "-i {wav} -c:a aac -b:a 128k", mime="video/mp4", keeps=True),
    Case("앨범 그림.m4a", f"-i {{wav}} {COVER} -c:a aac -b:a 128k", keeps=True),
    Case("앨범 표지.mp3", f"-i {{wav}} {COVER} -ar 44100 -c:a libmp3lame -b:a 128k", keeps=True),
    Case("5_1.m4a", "-i {wav} -af pan=5.1|FL=0.2*c0|FR=0.2*c1|FC=0.4*c0+0.4*c1|LFE=0.3*c0|BL=0.1*c0|BR=0.1*c1 -c:a aac -b:a 256k"),
    Case("영상.mp4", f"{VIDEO} -i {{wav}} -shortest -c:v mpeg4 -c:a aac -b:a 128k", mime="video/mp4", keeps=False),
    Case("늦게 시작하는 영상.mp4", f"{VIDEO} -itsoffset 0.7 -i {{wav}} -shortest -c:v mpeg4 -c:a aac", keep_time=True, mime="video/mp4", keeps=False),
    Case("추출기가 모르는 영상.mov", f"{VIDEO} -i {{wav}} -shortest -c:v mjpeg -q:v 31 -r 5 -c:a aac -b:a 64k", mime="video/quicktime", keeps=False),
    Case("가운데가 빈.m4a", "-i {wav} -af asetpts='if(gt(T,15),PTS+3/TB,PTS)' -c:a aac -b:a 128k", keep_time=True, max_length_ms=100),
    Case("mpegts.ts", "-i {wav} -c:a aac -b:a 128k", mime="video/mp2t"),
    Case("길이를 열 배로 적은.m4a", "-i {wav} -c:a aac", damage="longer", says="적혀 있지만"),
    Case("길이를 십분의 일로 적은.m4a", "-i {wav} -c:a aac", damage="shorter"),
    Case("편집 목록으로 앞을 덜어 낸.m4a", "-i {wav} -c:a aac -b:a 128k", damage="trimmed"),
    Case("끝이 잘린.mp3", "-i {wav} -c:a libmp3lame -b:a 128k -write_xing 0", damage="cut", max_lag_ms=12.1),
    Case("뒤가 잘린.m4a", "-i {wav} -c:a aac -b:a 128k -movflags +faststart", damage="cut", says="적혀 있지만", max_length_ms=120),
    Case("소리 없는 영상.mp4", f"{VIDEO} -t 5 -c:v mpeg4", fails=NO_AUDIO, mime="video/mp4"),
    Case("머리가 없는.m4a", "-i {wav} -c:a aac -b:a 128k", damage="cut", fails=UNREADABLE),
    Case("아무 바이트.mp3", "-i {wav} -c:a libmp3lame", damage="noise", fails=UNREADABLE),
    Case("빈 파일.wav", "-i {wav} -c:a pcm_s16le", damage="empty", fails=UNREADABLE),
    # ADPCM 은 안드로이드가 WAV 로 알아보지도 못한다. 깨진 것과 가릴 길이 없어 「모르는 형식일 수 있다」고 한다.
    Case("adpcm.wav", "-i {wav} -ar 44100 -c:a adpcm_ms", fails=UNREADABLE),
    Case("alaw 44k.wav", "-i {wav} -ar 44100 -c:a pcm_alaw", fails=UNSUPPORTED),
]


def run(*command: str | Path, **options) -> subprocess.CompletedProcess:
    return subprocess.run([str(part) for part in command], check=True, capture_output=True, **options)


# ---- 파일 만들기 ----


def make_speech(target: Path, seconds: int) -> None:
    """서로 다른 말을 이어, 어느 자리에서 견줘도 한 곳에서만 맞게 한다. 두 채널의 크기가 다르다."""
    clips = sorted(SPEECH.rglob("*.wav"))
    random.Random(7).shuffle(clips)
    listing = target.with_suffix(".txt")
    listing.write_text("".join(f"file '{clip}'\n" for clip in clips[: seconds // 4 + 10]))
    run("ffmpeg", "-v", "error", "-y", "-f", "concat", "-safe", "0", "-i", listing, "-t", seconds,
        "-af", "aresample=48000,pan=stereo|c0=c0|c1=0.6*c0", "-c:a", "pcm_s16le", target)


def scale_mp4_lengths(data: bytearray, scale: float) -> None:
    """mvhd, tkhd, mdhd 의 길이 칸만 바꾼다. 소리는 그대로다."""
    def walk(start: int, end: int) -> None:
        while start + 8 <= end:
            size, kind = struct.unpack(">I4s", data[start:start + 8])
            if size < 8:
                return
            if kind in (b"moov", b"trak", b"mdia", b"edts"):
                walk(start + 8, start + size)
            at = {b"mvhd": 24, b"mdhd": 24, b"tkhd": 28, b"elst": 16}.get(kind)
            if at and data[start + 8] == 0:
                value = struct.unpack(">I", data[start + at:start + at + 4])[0]
                data[start + at:start + at + 4] = struct.pack(">I", int(value * scale))
            start += size
    walk(0, len(data))


def trim_mp4_head(data: bytearray, seconds: int) -> None:
    """휴대폰의 자르기처럼 소리는 그대로 두고 편집 목록의 시작만 뒤로 옮긴다."""
    at = data.index(b"elst") + 4
    movie_scale = struct.unpack(">I", data[(mvhd := data.index(b"mvhd")) + 16:mvhd + 20])[0]
    media_scale = struct.unpack(">I", data[(mdhd := data.index(b"mdhd")) + 16:mdhd + 20])[0]
    length, start = struct.unpack(">Ii", data[at + 8:at + 16])
    data[at + 8:at + 16] = struct.pack(">Ii", length - seconds * movie_scale, start + seconds * media_scale)


def damage(path: Path, how: str) -> None:
    data = bytearray(path.read_bytes())
    match how:
        case "longer": scale_mp4_lengths(data, 10)
        case "shorter": scale_mp4_lengths(data, 0.1)
        case "trimmed": trim_mp4_head(data, 5)
        case "cut": data = data[: len(data) * 6 // 10]
        case "noise": data = bytearray(random.Random(3).randbytes(50_000))
        case "empty": data = bytearray()
    path.write_bytes(data)


def make(case: Case, speech: Path, folder: Path) -> Path:
    path = folder / case.name
    arguments = case.encode.format(wav=speech).split()
    run("ffmpeg", "-v", "error", "-y", *arguments, "-metadata", "creation_time=2026-12-24T01:02:03Z", path)
    if case.damage in ("longer", "shorter"):
        shutil.copy(path, sound_of(path))
    if case.damage:
        damage(path, case.damage)
    return path


def sound_of(path: Path) -> Path:
    """길이만 틀리게 고친 파일의 고치기 전 것. ffmpeg 은 적힌 길이에서 멈추므로 고친 것으로는 견줄 수 없다."""
    return path.with_name(f"고치기 전 {path.name}")


# ---- 기기 ----


@dataclass
class Device:
    serial: str
    ids: dict[str, str] = field(default_factory=dict)

    def adb(self, *arguments: str | Path) -> bytes:
        command = (ADB, "-s", self.serial, *arguments)
        # 이 맥의 adb 서버는 다른 일과 함께 쓴다. 서버가 다시 떠서 끊긴 것이면 몇 번 더 해 본다.
        for _ in range(5):
            try:
                return run(*command).stdout
            except subprocess.CalledProcessError as error:
                failure = error
                if error.stderr and not re.search(rb"daemon|closed|offline|not found|connect", error.stderr):
                    break
            time.sleep(2)
        sys.exit(f"{failure}\n{failure.stderr.decode(errors='replace')}")

    def shell(self, command: str) -> str:
        return self.adb("shell", command).decode(errors="replace").strip()

    def reset(self, keep_files: bool = False) -> None:
        """앱을 처음 켠 때로 되돌린다. [keep_files] 면 넣어 둔 파일은 남긴다."""
        if self.shell("getprop ro.boot.qemu") != "1":
            sys.exit("에뮬레이터에서만 돌립니다.")
        self.shell(f"am force-stop {PACKAGE}")
        self.shell(f"run-as {PACKAGE} rm -rf files databases cache")
        # 첫 실행 안내가 화면을 가리지 않게 이미 본 것으로 둔다(MalgyeolRobot.GUIDE_SEEN 과 같은 바이트).
        self.shell(f"run-as {PACKAGE} mkdir -p files/datastore")
        subprocess.run([ADB, "-s", self.serial, "shell", f"run-as {PACKAGE} tee files/datastore/models.preferences_pb"],
                       input=b"\n\x10\n\nguide_seen\x12\x02\x08\x01", check=True, capture_output=True)
        self.shell(f"pm grant {PACKAGE} android.permission.POST_NOTIFICATIONS")
        if not keep_files:
            self.shell(f"rm -rf {FOLDER}; mkdir -p {FOLDER}")
        self.shell("logcat -b all -c")

    def push(self, *paths: Path) -> None:
        self.adb("push", *paths, FOLDER)
        self.shell("content call --uri content://media --method scan_volume --arg external_primary")
        rows = self.shell("content query --uri content://media/external/file --projection _id:_data --where \"_data LIKE '%malgyeol-import/%'\"")
        self.ids = {Path(data).name: number for number, data in re.findall(r"_id=(\d+), _data=(.+)", rows)}

    def share(self, *cases: Case) -> None:
        commands = []
        # 하나가 열릴 때까지 기다렸다(-W) 다음 것을 보낸다. 몰아 보내면 뒤의 공유 화면이 앱에 가려 만들어지지 않는다.
        for case in cases:
            uri = f"content://media/external/file/{self.ids[case.name]}"
            commands.append(f"am start -W -a android.intent.action.SEND -d {uri} -t '{case.mime}' --eu android.intent.extra.STREAM {uri} "
                            f"--grant-read-uri-permission -n {RECEIVER} 2>&1")
        answer = self.shell("; ".join(commands))
        if "Error" in answer:
            sys.exit(f"공유하지 못했다: {answer}")

    def importing(self) -> bool:
        """대기열에 든 파일마다 임시 폴더가 하나씩 있다."""
        return bool(self.shell(f"run-as {PACKAGE} find files/imports -mindepth 2 -maxdepth 2 2>/dev/null || true"))

    def wait_recordings(self, count: int, timeout: float) -> dict[str, sqlite3.Row]:
        """녹음이 [count] 개가 되거나, 못 가져온 것이 있어 그 전에 일이 끊길 때까지 기다린다."""
        deadline, busy_at = time.monotonic() + timeout, time.monotonic()
        while time.monotonic() < deadline:
            if self.importing():
                busy_at = time.monotonic()
            elif len(rows := self.recordings()) >= count or time.monotonic() - busy_at > 15:
                return rows
            if self.has_crashed():
                sys.exit("앱이 튕겼다. adb logcat -b crash 를 보세요.")
            time.sleep(0.5)
        sys.exit("가져오기가 끝나지 않았다")

    def has_crashed(self) -> bool:
        return self.shell("logcat -d -b crash | grep -c 'Process: app.malgyeol' || true") not in ("", "0")

    def screen(self) -> list[str]:
        # 진행 막대가 움직이는 동안에는 덤프가 실패하기도 한다. 부르는 쪽이 다시 본다.
        dumped = self.shell("rm -f /data/local/tmp/ui.xml; uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1; "
                            "cat /data/local/tmp/ui.xml 2>/dev/null || true")
        tree = ET.fromstring(dumped or "<empty/>")
        return [node.get("text") for node in tree.iter("node") if node.get("text")]

    def words_under(self, wanted: dict[str, str]) -> dict[str, str]:
        """가져오는 파일 칸에서 파일 이름 아래에 적힌 말. 모두 [wanted] 가 되거나 3분이 지날 때까지 본다."""
        said, deadline = {}, time.monotonic() + 180
        while time.monotonic() < deadline and not all(words in said.get(name, "") for name, words in wanted.items()):
            texts = self.screen()
            said |= {name: texts[texts.index(name) + 1] for name in wanted if name in texts[:-1]}
        return said

    def recordings(self) -> dict[str, sqlite3.Row]:
        # 읽을 때마다 새 자리에 받는다. 앞에서 읽은 -shm 이 남으면 SQLite 가 새 WAL 을 보지 않는다.
        with tempfile.TemporaryDirectory() as folder:
            if not self.shell(f"run-as {PACKAGE} ls databases 2>/dev/null || true"):
                return {}
            for name in ("malgyeol.db", "malgyeol.db-wal"):
                (Path(folder) / name).write_bytes(self.adb("exec-out", f"run-as {PACKAGE} cat databases/{name} 2>/dev/null"))
            with closing(sqlite3.connect(Path(folder) / "malgyeol.db")) as database:
                database.row_factory = sqlite3.Row
                return {row["title"]: row for row in database.execute("SELECT * FROM recordings")}

    def pull(self, path: str, target: Path) -> Path:
        target.write_bytes(self.adb("exec-out", f"run-as {PACKAGE} cat {path}"))
        return target


# ---- 견주기 ----


def read_wav(path: Path) -> tuple[int, np.ndarray]:
    with wave.open(str(path)) as file:
        assert file.getnchannels() == 1 and file.getsampwidth() == 2
        return file.getframerate(), np.frombuffer(file.readframes(file.getnframes()), "<i2").astype(np.float64)


def lag_ms(ours: np.ndarray, reference: np.ndarray, rate: int, at: float) -> tuple[float, float]:
    """[at] 초에서 4초를 견준다. 우리 것이 늦으면 양수. 함께 닮은 정도(0~1)를 준다."""
    window, reach = 4 * rate, rate // 2
    start = int(at * rate)
    piece = reference[start:start + window]
    around = ours[max(start - reach, 0):start + window + reach]
    size = 1 << int(np.ceil(np.log2(len(piece) + len(around))))
    scores = np.fft.irfft(np.fft.rfft(around, size) * np.conj(np.fft.rfft(piece, size)), size)[: len(around) - len(piece) + 1]
    best = int(np.argmax(scores))
    matched = around[best:best + len(piece)]
    likeness = float(scores[best] / (np.linalg.norm(piece) * np.linalg.norm(matched) + 1e-9))
    return (best - (start - max(start - reach, 0))) * 1000 / rate, likeness


def decode_reference(case: Case, source: Path, rate: int, target: Path) -> np.ndarray:
    if case.apple:
        run("afconvert", "-f", "WAVE", "-d", f"LEI16@{rate}", "-c", 1, source, target)
    else:
        source = sound_of(source) if sound_of(source).exists() else source
        # 잘린 파일은 ffmpeg 도 불평하며 읽을 수 있는 데까지 푼다.
        filters = (KEEP_TIME if case.keep_time else "") + f"aresample={rate}"
        run("ffmpeg", "-v", "fatal", "-y", "-i", source, "-vn", "-af", filters, "-ac", 1, "-c:a", "pcm_s16le", target)
    return read_wav(target)[1]


def check(case: Case, source: Path, device: Device, row: sqlite3.Row | None) -> tuple[str, list[str]]:
    """잰 것 한 줄과 틀린 것들."""
    if row is None:
        return "", ["녹음이 없다"]
    with tempfile.TemporaryDirectory() as temporary:
        folder = Path(temporary)
        rate, ours = read_wav(device.pull(f"files/recordings/{row['id']}/audio.wav", folder / "ours.wav"))
        reference = decode_reference(case, source, rate, folder / "reference.wav")
        kept = [name for name in device.shell(f"run-as {PACKAGE} ls files/recordings/{row['id']}").split() if name.startswith("original")]
        same = all(device.pull(f"files/recordings/{row['id']}/{name}", folder / name).read_bytes() == source.read_bytes() for name in kept)

    length = (len(ours) - len(reference)) * 1000 / rate
    seconds = min(len(ours), len(reference)) / rate
    points = [lag_ms(ours, reference, rate, at) for at in (1.0, seconds / 2, seconds - 5)]
    lags = " ".join(f"{lag:+.2f}" for lag, _ in points)
    likeness = min(score for _, score in points)
    problems = []
    if abs(length) > case.max_length_ms:
        problems.append(f"길이가 {length:+.1f}ms 다르다")
    if max(abs(lag) for lag, _ in points) > case.max_lag_ms:
        problems.append(f"소리가 밀렸다: {lags}")
    if likeness < 0.98:
        problems.append(f"다른 소리다: {likeness:.4f}")
    if abs(row["duration_ms"] - len(ours) * 1000 / rate) > 1:
        problems.append("DB 의 길이가 파일과 다르다")
    if not same:
        problems.append("보관한 원본이 다르다")
    if case.keeps is not None and bool(kept) != case.keeps:
        problems.append("원본을 두면 안 된다" if kept else "원본을 두어야 한다")
    return (f"{rate}Hz  길이 {len(ours) / rate:.3f}초 (차이 {length:+.1f}ms)  자리 {lags} ms  닮음 {likeness:.4f}  "
            f"{'원본 보관' if kept else 'WAV 만'}"), problems


def check_all(cases: list[Case], sources: dict[str, Path], device: Device) -> int:
    """한꺼번에 공유해 앱의 대기열로 돌리고, 다 되면 나란히 견준다. 틀린 개수를 준다."""
    device.shell(f"am force-stop {PACKAGE}")  # 앞에서 가져온 파일의 칸을 치운다.
    before = len(device.recordings())
    device.share(*cases)
    said = device.words_under({case.name: case.fails or case.says for case in cases if case.fails or case.says})
    rows = device.wait_recordings(before + sum(not case.fails for case in cases), 600)

    def look(case: Case) -> tuple[str, list[str]]:
        row = rows.get(Path(case.name).stem)
        measured, problems = ("", ["녹음이 생겼다"] if row else []) if case.fails else check(case, sources[case.name], device, row)
        if words := case.fails or case.says:
            shown = said.get(case.name, "")
            measured += f"「{shown}」"
            problems += [] if words in shown else [f"「{words}」라고 해야 한다"]
        return measured, problems

    with ThreadPoolExecutor(4) as pool:
        return sum(report(case.name, *found) for case, found in zip(cases, pool.map(look, cases)))


def report(name: str, measured: str, problems: list[str]) -> bool:
    print(f"{'실패' if problems else '통과'} {name}\n  {measured}", *(f"  틀림: {problem}" for problem in problems), sep="\n", flush=True)
    return bool(problems)


def make_recording(name: str, seconds: int, folder: Path) -> tuple[Case, Path]:
    case = Case(name, "-i {wav} -ac 1 -c:a aac_at -b:a 128k")
    speech = folder / f"{seconds}.wav"
    make_speech(speech, seconds)
    return case, make(case, speech, folder)


def check_broken(device: Device, folder: Path) -> tuple[str, list[str]]:
    speech = folder / "broken.wav"
    make_speech(speech, 3)
    dice = random.Random(11)
    wanted = [case for case in CASES if not case.fails and not case.damage and case.name.isascii()]
    sound = [make(case, speech, folder) for case in wanted]
    broken = []
    for number in range(60):
        data = bytearray((source := sound[number % len(sound)]).read_bytes())
        # 절반은 머리를, 절반은 아무 데나 망가뜨린다.
        reach = min(len(data), 2000) if number % 2 else len(data)
        for _ in range(dice.choice((1, 4, 30))):
            data[dice.randrange(reach)] = dice.randrange(256)
        broken.append(folder / f"broken {number}{source.suffix}")
        broken[-1].write_bytes(data)
    device.push(*broken)
    device.share(*(Case(path.name, "") for path in broken))
    imported = len(device.wait_recordings(len(broken), 600))
    refused = int(device.shell("logcat -d -s Import:W | grep -c '가져오지 못했다' || true"))
    problems = [] if imported + refused == len(broken) else ["결과를 말하지 않은 파일이 있다"]
    return f"{len(broken)}개 가운데 {imported}개를 가져오고 {refused}개는 까닭을 말하고 거절했다", problems


def run_flow(device: Device, folder: Path) -> int:
    """SharedFiles.kt 의 SOURCE 에 두 파일을 넣고 시험을 돌린다. 끝난 코드를 준다."""
    device.shell(f"mkdir -p {FLOW_FOLDER}")
    for name, seconds in (("short.m4a", SECONDS), ("long.m4a", 600)):
        device.adb("push", make_recording(name, seconds, folder)[1], f"{FLOW_FOLDER}/{name}")
    # 다른 도구가 adb 서버를 다시 띄우면 붙어 있던 명령이 끊긴다. 기기 안에서 혼자 돌게 하고 적힌 것만 읽는다.
    classes = ",".join(f"app.malgyeol.e2e.{name}" for name in ("ImportFlowTest", "ExportFlowTest"))
    device.shell(f"nohup am instrument -w -r -e targetPackage {PACKAGE} -e class {classes} "
                 f"app.malgyeol.e2e/androidx.test.runner.AndroidJUnitRunner </dev/null >{FLOW_FOLDER}/said 2>&1 &")
    until = time.monotonic() + FLOW_SECONDS
    said = ""
    while "INSTRUMENTATION_CODE" not in said and time.monotonic() < until:
        time.sleep(3)
        said = device.shell(f"cat {FLOW_FOLDER}/said")
    device.shell(f"rm -rf {FLOW_FOLDER}")
    print(said)
    return 0 if re.search(r"^OK \(", said, re.MULTILINE) else 1


def measure_hour(device: Device, folder: Path) -> tuple[str, list[str]]:
    case, source = make_recording("한 시간.m4a", 3600, folder)
    device.push(source)
    baseline = memory(device)
    begun = time.monotonic()
    device.share(case)
    peak = 0
    while device.importing() or time.monotonic() - begun < 3:
        peak = max(peak, memory(device))
    cost = f"{source.stat().st_size / 1e6:.0f}MB, {time.monotonic() - begun:.0f}초 걸림, 메모리(PSS) {baseline // 1024}MB, 가장 클 때 {peak // 1024}MB"
    measured, problems = check(case, source, device, device.recordings().get("한 시간"))
    return f"{measured}\n  {cost}", problems


def memory(device: Device) -> int:
    found = re.search(r"TOTAL PSS:\s+(\d+)", device.shell(f"dumpsys meminfo {PACKAGE}"))
    return int(found[1]) if found else 0


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("-s", "--serial", required=True)
    parser.add_argument("--only", default="")
    parser.add_argument("--hour", action="store_true")
    parser.add_argument("--broken", action="store_true")
    parser.add_argument("--flow", action="store_true")
    parser.add_argument("--keep", type=Path)
    options = parser.parse_args()
    wanted = [name for name in options.only.split(",") if name]
    cases = [case for case in CASES if not wanted or any(name in case.name for name in wanted)]
    if (options.hour or options.broken) and not wanted:
        cases = []

    with tempfile.TemporaryDirectory() as temporary:
        folder = options.keep or Path(temporary)
        folder.mkdir(parents=True, exist_ok=True)
        device = Device(options.serial)
        device.reset()
        if options.flow:
            sys.exit(run_flow(device, folder))
        speech = folder / "speech.wav"
        make_speech(speech, SECONDS)
        with ThreadPoolExecutor(4) as pool:
            sources = dict(zip([case.name for case in cases], pool.map(lambda case: make(case, speech, folder), cases)))
        if sources:
            device.push(*sources.values())

        # 말을 봐야 하는 것은 한 화면에 다 들어오게 셋씩 묶는다.
        speaking = [case for case in cases if case.fails or case.says]
        quiet = [case for case in cases if case not in speaking]
        groups = ([quiet] if quiet else []) + [speaking[at:at + 3] for at in range(0, len(speaking), 3)]
        failed = sum(check_all(group, sources, device) for group in groups)
        if options.hour:
            failed += report("한 시간.m4a", *measure_hour(device, folder))
        if options.broken:
            failed += report("망가뜨린 파일", *check_broken(device, folder))
        device.shell(f"rm -rf {FOLDER}")
        if device.has_crashed():
            failed += report("앱", "", ["튕긴 기록이 있다"])

    print(f"\n{len(cases) + options.hour + options.broken}개 가운데 {failed}개 실패")
    sys.exit(1 if failed else 0)


if __name__ == "__main__":
    main()
