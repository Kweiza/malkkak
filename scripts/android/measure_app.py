#!/usr/bin/env -S uv run --script
# /// script
# requires-python = ">=3.12"
# dependencies = ["numpy==2.4.2", "soxr==1.2.0"]
# ///
"""화면을 켜지 않고, 폰에 설치된 릴리스 앱에 전사와 화자 분리를 시키고 SPEC 15 의 값을 잰다.

  export ADB_SERIAL=<기기> DEVICE_LOCK=<잠금 폴더> DEVICE_OWNER=<잠금과 기기 폴더에 적을 이름>
  uv run scripts/android/measure_app.py install app-offline-release.apk     덮어 깐다. 앱을 지우지 않는다
  uv run scripts/android/measure_app.py models <기기의 모델 파일>...        크기로 알아보고 설치한다
  uv run scripts/android/measure_app.py run <결과 폴더> a.wav [b.wav ...] [--language en]
  uv run scripts/android/measure_app.py run <결과 폴더> a.wav --break-npu   도중에 NPU 모델을 망가뜨린다. 뒤에 models 로 되돌린다
  uv run scripts/android/measure_app.py idle <결과 폴더> --minutes 10       아무것도 안 시키고 같은 것을 잰다
  uv run scripts/android/measure_app.py report <결과 폴더>
  uv run scripts/android/measure_app.py compare <결과 폴더> <16kHz 파일>    이 컴퓨터의 도구와 견준다
  uv run scripts/android/measure_app.py count                               사용자의 녹음과 전사 행의 수. 덮어 깐 앞뒤로 견준다
  uv run scripts/android/measure_app.py clean                               시험 녹음, 임시 파일, 측정 도구를 지운다

앱에는 시험용 문이 없다. 앱과 같은 열쇠로 서명한 측정 도구(scripts/android/driver)가 앱 안에서 설치 작업과 처리 서비스를
시작하고 빠지면, 나머지는 앱이 평소처럼 혼자 한다. 마이크와 화면은 쓰지 않는다. 이름이 measure- 로 시작하는 녹음만 만들고 지운다.

run 은 끊겨도 된다. 처리와 측정은 기기에서 이어지고, 같은 명령을 다시 돌리면 기다리던 데서 잇는다. 앱이 죽으면 그때를
적고 저장한 자리부터 다시 시킨다. 안전선(sample_app.sh)에 멈추면 그 시험은 거기서 끝난다. 이어서 재지 않는다. 끝까지 했을 때만 0 으로 끝난다. 결과 폴더의 이름이 녹음의 이름이 된다(영문 소문자와 숫자).
"""

from __future__ import annotations

import argparse
import base64
import contextlib
import hashlib
import json
import os
import re
import shlex
import sqlite3
import subprocess
import sys
import time
import wave
from collections.abc import Callable, Iterator
from functools import partial
from pathlib import Path
from typing import NamedTuple

import verify_pipeline as pipeline

ROOT = pipeline.ROOT
sys.path.insert(0, str(ROOT / "scripts/asr"))
from device import DISCONNECTED, Device, Disconnected, lock_device, unlock_device  # noqa: E402

OWNER = os.environ.get("DEVICE_OWNER", "measure-app")
FOLDER = f"/data/local/tmp/malgyeol/{OWNER}"
PACKAGE = "app.malgyeol"
DRIVER = "app.malgyeol.driver"
OUTSIDE = f"/sdcard/Android/data/{PACKAGE}/files"
# 앱에 들어 있는 라이브러리의 수신기. adb 셸만 부를 수 있고, 이 일은 표시 파일 하나를 쓸 뿐이다.
WAKE = (
    f"am broadcast --include-stopped-packages -n {PACKAGE}/androidx.profileinstaller.ProfileInstallReceiver"
    " -a androidx.profileinstaller.action.SKIP_FILE >/dev/null"
)
MODELS = {"asr-q8_0": 2, "diar-bf16": 3, "asr-npu-w8": 4}  # 앱의 설치 작업 번호
NPU_CHECK = "npu-check.json"  # 결과 폴더에 마지막으로 적는 파일
SAMPLED = ["samples.tsv", "cores.tsv", "memory.tsv", "evictions.tsv", "conditions.txt"]
STOPPED = ("FAILED", "CANCELLED")
PATIENCE_SECONDS = 600  # 이만큼 닿지 않으면 기다리기를 그만둔다. 기기의 처리는 계속된다
CORES = 8


# ---- 앱에 시키기 ----


def in_use(device: Device) -> bool:
    """사용자가 앱을 보고 있거나 앱이 녹음하거나 처리하는 중이다."""
    adj = device.shell(f"cat /proc/$(pidof {PACKAGE})/oom_score_adj 2>/dev/null")
    return adj == "0" or device.shell(f"dumpsys activity services {PACKAGE} | grep -c 'isForeground=true'") != "0"


def put(device: Device, apk: Path) -> None:
    # 다른 사용자(보안 폴더 따위)에는 깔지 않는다.
    said = subprocess.run([*device.adb, "install", "-r", "--user", "0", apk], capture_output=True, text=True, check=False)
    if "Success" not in said.stdout:
        sys.exit(f"{apk.name}: {(said.stdout + said.stderr).strip()[-300:]}")
    print(f"{apk.name}: 깔았다")


@contextlib.contextmanager
def driver(device: Device) -> Iterator[None]:
    """측정 도구를 쓰는 동안만 깔아 둔다. 깔거나 지우면 그것을 실은 앱도 함께 끝나므로, 앱이 일하는 동안에는 그대로 둔다."""
    if not (device.shell(f"pm list packages --user 0 {DRIVER}") and in_use(device)):
        built = subprocess.run([ROOT / "scripts/android/driver/build.sh"], check=True, capture_output=True, text=True)
        put(device, Path(built.stdout.split()[-1]))
    try:
        yield
    finally:
        remove_driver(device)


def remove_driver(device: Device) -> None:
    if not device.shell(f"pm list packages --user 0 {DRIVER}"):
        return
    if in_use(device):
        return print("앱을 쓰는 중이라 측정 도구를 남겨 둔다. 끝난 뒤 clean 을 돌린다")
    subprocess.run([*device.adb, "uninstall", DRIVER], check=True, capture_output=True)


def ask(device: Device, action: str, restart: bool = False, **arguments: str) -> str:
    """앱 안에서 측정 도구를 한 번 돌린다. [restart] 가 아니면 떠 있는 앱을 다시 띄우지도 끝내지도 않는다."""
    request = f"{FOLDER}/request-{os.getpid()}"
    lines = shlex.join(f"{key}={value}" for key, value in {"do": action, **arguments}.items())
    # 뒤에서 쉬는 앱은 시스템이 10초쯤 뒤에 얼려, 부름에 답하지 못하고 하던 일도 멈춘다. 방송을 받으면 잠깐 녹는다.
    said = device.shell(
        f"mkdir -p {FOLDER}; printf '%s\\n' {lines} >{request}; chmod 644 {request};"
        f" {WAKE}; while sleep 4; do {WAKE}; done & awake=$!;"
        f" am instrument {'' if restart else '--no-restart'} -w -r -e request {request} {DRIVER}/.Driver;"
        f" kill $awake; rm -f {request}"
    )
    result = re.search(r"INSTRUMENTATION_RESULT: said=(.*)\nINSTRUMENTATION_CODE: (-?\d+)", said, re.DOTALL)
    if result is None:
        raise RuntimeError(f"측정 도구가 답하지 않는다: {said[-300:]}")
    if result.group(2) != "-1":
        raise RuntimeError(result.group(1).strip())
    return result.group(1).strip()


def wake(device: Device) -> None:
    """화면 없이 앱의 프로세스를 띄운다."""
    if not device.shell(f"pidof {PACKAGE}"):
        device.shell(WAKE)
        time.sleep(3)


def refuse_if_in_use(device: Device) -> None:
    """앱을 끝내거나 덮어 깔기 앞에 부른다. 사용자가 쓰거나 처리하는 중이면 여기서 그만둔다."""
    if in_use(device):
        sys.exit("앱을 쓰고 있거나 처리하는 중이다. 끝난 뒤에 같은 명령을 다시 돌린다")


def install(device: Device, apk: Path) -> None:
    refuse_if_in_use(device)
    put(device, apk)


def install_models(device: Device, files: list[str]) -> None:
    catalog = {spec["file"]["size"]: spec for spec in json.loads(pipeline.CATALOG.read_text())}
    wanted = []
    for file in files:
        size = device.size(file)
        if size not in catalog or catalog[size]["id"] not in MODELS:
            sys.exit(f"{file} 은 {size} 바이트라 이 앱의 모델이 아니다")
        wanted.append((catalog[size], file))
    # 사람이 연 적이 없는 앱의 작업은 시스템이 한없이 미룬다. 앱을 새로 띄우는 부름은 시스템이 「썼다」고 적어 10분쯤 풀린다.
    refuse_if_in_use(device)
    ask(device, "models", restart=True)
    wake(device)
    for spec, file in wanted:
        model = spec["id"]
        if is_installed(device, spec):
            print(f"{model}: 이미 있다")
            continue
        started = time.monotonic()
        ask(device, "install", model=model, job=str(MODELS[model]), file=file)
        while not is_installed(device, spec):
            if time.monotonic() - started > 1200:
                sys.exit(f"설치가 끝나지 않는다: {ask(device, 'models')}")
            wake(device)
            time.sleep(5)
        print(f"{model}: 앱이 확인하고 설치했다, {time.monotonic() - started:.0f}초")
    for spec, _ in wanted:
        check_model(device, spec)


def folder_of(spec: dict) -> str:
    return f"{spec['id']}/{spec['file']['sha256'][:12]}/"


def is_installed(device: Device, spec: dict) -> bool:
    """증서가 있고 파일이 모두 제 크기다. 도중에 파일을 잃은 모델은 증서가 남아 있어도 앱이 쓰지 않는다."""
    files = dict(line.rsplit(" ", 1) for line in ask(device, "models").splitlines())
    sizes = {name.removeprefix(folder_of(spec)): int(size) for name, size in files.items() if name.startswith(folder_of(spec))}
    return "receipt.json" in sizes and all(sizes.get(name) == size for name, size in contents(spec).items())


def contents(spec: dict) -> dict[str, int]:
    """모델 폴더 안의 파일과 크기. 이어 붙이는 차례다."""
    name = spec["file"]["name"]
    return {f"{name}/{part['name']}": part["size"] for part in spec.get("parts", [])} or {name: spec["file"]["size"]}


def check_model(device: Device, spec: dict) -> None:
    """앱 안의 파일을 다시 읽어 고정한 해시와 견준다."""
    found = ask(device, "digest", files=",".join(folder_of(spec) + name for name in contents(spec)))
    if found != spec["file"]["sha256"]:
        sys.exit(f"{spec['id']}: 앱 안의 파일이 고정한 것과 다르다: {found}")
    print(f"{spec['id']}: 앱 안의 파일이 고정한 SHA-256 과 같다 {found}")


def read_fields(data: bytes) -> list[tuple[int, int | bytes]]:
    """protobuf 한 덩이의 칸 번호와 값. DataStore 의 설정 파일에 나오는 두 가지 꼴(수, 길이가 앞에 붙은 것)만 읽는다."""
    fields, at = [], 0

    def number() -> int:
        nonlocal at
        value = shift = 0
        while True:
            byte = data[at]
            at += 1
            value |= (byte & 0x7F) << shift
            shift += 7
            if byte < 0x80:
                return value

    while at < len(data):
        key = number()
        value: int | bytes = number()
        if key & 7 == 2:
            value, at = data[at : at + value], at + value
        fields.append((key >> 3, value))
    return fields


def npu_check(device: Device) -> dict[str, object]:
    """앱이 NPU 를 확인하고 적어 둔 것(NpuCheckBook). [written] 이 그대로면 그사이에 다시 확인하지 않았다."""
    written, _, encoded = ask(device, "npucheck").partition(" ")
    if not written:
        return {}
    found: dict[str, object] = {"written": int(written)}
    for _, entry in read_fields(base64.b64decode(encoded)):
        name, value = (field for _, field in read_fields(entry))
        ((kind, held),) = read_fields(value)
        found[name.decode()] = bool(held) if kind == 1 else held.decode() if kind == 5 else held
    return found


# ---- 재기 ----


def send(device: Device, out: Path, sources: list[Path]) -> str:
    """앱이 녹음한 것과 같은 48kHz 16비트 파일을 만들어 기기에 둔다. 기기의 자리를 돌려준다."""
    recording = out / "recording48k.wav"
    if not recording.exists():
        pipeline.write_recording(sources, recording)
    remote = f"{FOLDER}/{out.name}.wav"
    with recording.open("rb") as file:
        digest = hashlib.file_digest(file, "sha256").hexdigest()
    if device.hash(remote) != digest:
        subprocess.run([*device.adb, "push", recording, remote], check=True, capture_output=True)
        if device.hash(remote) != digest:
            raise Disconnected("녹음을 다 보내지 못했다")
    device.shell(f"chmod 644 {remote}")
    return remote


def is_halted(device: Device, run: str) -> bool:
    """안전선에 멈췄다. sample_app.sh 가 적는다."""
    return bool(device.shell(f"ls {run}/halted 2>/dev/null"))


def start_sampler(device: Device, run: str) -> None:
    """돌고 있거나 안전선에 멈췄으면 그대로 둔다."""
    alive = device.shell(f"grep -q sample_app.sh /proc/$(cat {run}/pid 2>/dev/null || echo 0)/cmdline 2>/dev/null && echo 산다")
    if not alive and not is_halted(device, run):
        device.start(f"sh {FOLDER}/sample_app.sh {run}")


def count_from_now(device: Device, run: str) -> None:
    """시스템이 끝낸 앱을 지금부터 세게 한다. 이미 세고 있으면 그대로 둔다. 앞의 준비에서 끝난 것은 적어만 둔다."""
    device.shell(
        f"cd {run} && [ ! -f since ] && date '+%m-%d %H:%M:%S.000' >since && . {FOLDER}/device_state.sh && set -- $(recent_evictions)"
        ' && echo "세기 앞 2분: 시스템이 프로세스 $1개를 끝냈다. 가장 낮은 adj $2" >>conditions.txt'
    )


def wait_until_ready(device: Device, need_mb: int) -> None:
    """시작해도 되는 때를 기다린다. 잠금도 측정 도구도 없이 기다린다. 도는 동안의 안전선은 sample_app.sh 가 지킨다.

    사용자가 폰을 쓰는 동안에는 시스템이 뒤의 앱을 쉴 새 없이 끝낸다. 그때 재면 값도 흐려지고 안전선도 곧바로 걸린다.
    """
    device.push(ROOT / "scripts/asr/device_state.sh", f"{FOLDER}/device_state.sh")
    lock = os.environ.get("DEVICE_LOCK")
    said, ready_since = None, None
    while True:
        try:
            available, level, heat, evicted, screen = device.shell(
                f". {FOLDER}/device_state.sh; read_thermal; set -- $(recent_evictions);"
                " echo $(field MemAvailable /proc/meminfo) $(battery level) $heat $1 $(cmd deviceidle get screen)"
            ).split()
            busy = in_use(device)
        except Disconnected:
            time.sleep(60)
            continue
        if int(level) < 30:
            sys.exit(f"배터리가 {level}% 라 시작하지 않는다")
        why = [
            f"여유 메모리가 {need_mb} MB 에 못 미침" if int(available) < need_mb else "",
            f"Thermal Status {heat}" if int(heat) >= 2 else "",
            "사용자가 폰을 쓰는 중" if screen == "true" or busy else "",
            "2분 사이에 시스템이 앱을 여럿 끝냄" if int(evicted) > 5 else "",
            "다른 작업이 폰을 쓰는 중" if lock and Path(lock).exists() and (Path(lock) / "owner").read_text().strip() != OWNER else "",
        ]
        now = ", ".join(filter(None, why))
        if now != said:
            print(f"{time.strftime('%H:%M:%S')} {now or '잠잠해졌다'}: 여유 메모리 {available} MB, 배터리 {level}%, 끝난 앱 {evicted}개", flush=True)
            said, ready_since = now, time.monotonic()
        # 화면을 잠깐 끈 것일 수 있다. 2분 이어서 잠잠할 때 시작한다.
        if not now and time.monotonic() - ready_since > 120:
            return
        time.sleep(20)


def begin(device: Device, name: str, run: str, remote: str, recording: Path, language: str) -> str:
    """녹음을 앱에 두고 처리를 시킨다. 이미 두었으면 저장한 자리부터 잇는다."""
    wake(device)
    count_from_now(device, run)
    try:
        return ask(device, "start", id=name, language=language)
    except RuntimeError as error:
        if "아직 없다" not in str(error):
            raise
    with wave.open(str(recording)) as sound:
        millis = sound.getnframes() * 1000 // sound.getframerate()
    ask(device, "add", id=name, file=remote, millis=str(millis))
    return ask(device, "start", id=name, language=language)


def states(device: Device, name: str) -> dict[str, list[str]]:
    """단계마다 마지막으로 적힌 줄."""
    lines = device.shell(f"tail -n 40 {OUTSIDE}/{name}.tsv 2>/dev/null").splitlines()
    # 마지막 줄 끝의 빈칸은 잘려 온다.
    return {cells[1]: [*cells, "", ""] for cells in (line.split("\t") for line in lines) if len(cells) >= 5}


def is_stopped(now: dict[str, list[str]]) -> bool:
    return any(cells[2] in STOPPED for cells in now.values())


def follow(device: Device, name: str, run: str, restart: Callable[[], object]) -> str:
    """끝까지 지켜본다. 앱이 죽었으면 적고 [restart] 로 다시 시킨다."""
    silent_since, said, was_halted = None, "", False
    while True:
        try:
            now = states(device, name)
            alive = bool(device.shell(f"pidof {PACKAGE}"))
            if now.get("DIARIZE", [""] * 3)[2] != "DONE":
                start_sampler(device, run)
            silent_since = None
        except Disconnected:
            silent_since = silent_since or time.monotonic()
            if time.monotonic() - silent_since > PATIENCE_SECONDS:
                raise
            time.sleep(10)
            continue
        if now.get("DIARIZE", [""] * 3)[2] == "DONE":
            return "끝"
        if was_halted and not is_stopped(now):
            # 안전선이 보낸 것이 다른 부름과 겹쳐 사라졌을 수 있다. 재는 쪽이 끝났으니 지켜 주는 것 없이 돌게 두지 않는다.
            with contextlib.suppress(RuntimeError):
                ask(device, "cancel", id=name)
        was_halted = is_halted(device, run)
        if is_stopped(now):
            return "\t".join(next(cells for cells in now.values() if cells[2] in STOPPED))
        if not alive:
            exit_info = device.shell(f"dumpsys activity exit-info {PACKAGE} | grep -m 3 -E 'timestamp|reason|description'")
            seen = " | ".join(f"{c[1]} {c[2]} {c[3]}" for c in now.values())
            note = shlex.quote(f"앱이 죽었다: {' '.join(exit_info.split())} ({seen})")
            device.shell(f"echo {note} >>{run}/conditions.txt")
            restart()
        line = " | ".join(f"{c[1]} {c[2]} {int(c[3]) / 960_000:.1f}/{int(c[4]) / 960_000:.1f}분 {c[5]}" for c in now.values())
        if line != said:
            print(time.strftime("%H:%M:%S "), line, flush=True)
            said = line
        time.sleep(20)


def note_speech(device: Device, name: str, path: Path) -> None:
    """앱이 엔진에 넣은 16kHz 파일의 해시. 처리하는 동안만 있는 파일이라 도는 동안 적어 둔다."""
    ended = ("DONE", *STOPPED)
    while not path.exists() and states(device, name).get("DIARIZE", [""] * 3)[2] not in ended:
        try:
            path.write_text(ask(device, "speech", id=name) + "\n")
        except RuntimeError:
            time.sleep(5)  # 아직 바꾸는 중이다


def break_npu_model(device: Device, name: str) -> None:
    """첫 조각이 저장된 뒤 NPU 모델의 파일 하나를 없앤다. 다음 묶음이 실패하고 앱이 CPU 로 이어야 한다."""
    while (row := states(device, name).get("TRANSCRIBE", [""] * 4))[2] in ("", "QUEUED", "RUNNING") and int(row[3] or 0) == 0:
        time.sleep(1)
    if row[2] != "RUNNING":
        print(f"망가뜨리기 전에 {row[2]} 로 끝났다. 모델은 그대로다", flush=True)
        return
    print(ask(device, "break"), "models 로 다시 설치한다", sep=". ", flush=True)


def prepare_run(device: Device, name: str) -> str:
    run = f"{FOLDER}/{name}"
    device.shell(f"mkdir -p {run}")
    device.push(ROOT / "scripts/asr/device_state.sh", f"{FOLDER}/device_state.sh")
    device.push(ROOT / "scripts/android/sample_app.sh", f"{FOLDER}/sample_app.sh")
    return run


def collect(device: Device, run: str, out: Path) -> None:
    device.shell(f"touch {run}/stop")
    for _ in range(60):
        if not device.shell(f"ls {run}/pid 2>/dev/null"):
            break
        time.sleep(1)
    for file in SAMPLED:
        if device.shell(f"ls {run}/{file} 2>/dev/null"):
            device.pull(f"{run}/{file}", out / file)


def is_over(out: Path) -> bool:
    """결과를 다 가져왔다. 녹음은 지웠으므로 같은 명령이 새 시험을 시작하고 옛 값과 섞인다."""
    return (out / NPU_CHECK).exists()


def measure(device: Device, out: Path, sources: list[Path], language: str, keep: bool, breaks: bool) -> str:
    """어떻게 끝났는지 돌려준다. 끝까지 했을 때만 「끝」이다."""
    out.mkdir(parents=True, exist_ok=True)
    name = f"measure-{out.name}"
    remote = send(device, out, sources)
    lock = lock_device(OWNER)
    run = prepare_run(device, out.name)
    start = partial(begin, device, name, run, remote, out / "recording48k.wav", language)
    if not states(device, name):
        start_sampler(device, run)
        time.sleep(15)  # 시작하기 전의 모습을 함께 남긴다
        if is_halted(device, run):
            unlock_device(lock)
            sys.exit("시키기 전에 안전선에 걸렸다. 시험하지 않았다")
        print(start(), flush=True)
    else:
        count_from_now(device, run)  # 기기의 폴더를 그사이 지웠어도 세지 않고 두지 않는다
    if breaks:
        break_npu_model(device, name)
    note_speech(device, name, out / "speech16k.sha256")
    ended = follow(device, name, run, start)
    print(ended, flush=True)
    time.sleep(15)  # 끝난 뒤 메모리가 돌아오는 모습
    collect(device, run, out)
    ask(device, "export", id=name)
    device.pull(f"{OUTSIDE}/{name}.db", out / "result.db")
    device.pull(f"{OUTSIDE}/{name}.tsv", out / "progress.tsv")
    (out / NPU_CHECK).write_text(json.dumps(npu_check(device), ensure_ascii=False) + "\n")
    if not keep:
        forget(device, out.name)
    unlock_device(lock)
    report(out)
    return ended


def forget(device: Device, name: str) -> None:
    """내가 넣은 녹음 하나와 그 결과, 임시 파일을 지운다."""
    ask(device, "remove", id=f"measure-{name}")
    device.shell(f"rm -rf {FOLDER}/{name} {FOLDER}/{name}.wav")


def idle(device: Device, out: Path, minutes: float) -> None:
    out.mkdir(parents=True, exist_ok=True)
    lock = lock_device(OWNER)
    refuse_if_in_use(device)
    run = prepare_run(device, out.name)
    count_from_now(device, run)
    start_sampler(device, run)
    deadline = time.monotonic() + minutes * 60
    while time.monotonic() < deadline:
        time.sleep(20)
        try:
            start_sampler(device, run)
        except Disconnected:
            pass
    collect(device, run, out)
    device.shell(f"rm -rf {run}")
    unlock_device(lock)
    report(out)


# ---- 읽기 ----


class Span(NamedTuple):
    """상태 하나가 이어진 동안."""

    stage: str
    state: str
    begin: float
    end: float
    samples: int  # 끝날 때까지 저장한 표본
    total: int
    why: str


def read_table(path: Path) -> list[dict[str, str]]:
    head, *lines = path.read_text().splitlines()
    names = head.split("\t")
    return [dict(zip(names, line.split("\t"), strict=True)) for line in lines if line.count("\t") == len(names) - 1]


def numbers(rows: list[dict[str, str]], key: str) -> list[float]:
    return [float(row[key]) for row in rows if row.get(key)]


def share(rows: list[dict[str, str]], key: str) -> str:
    """0 과 1 로 적힌 칸이 1 이던 몫."""
    values = numbers(rows, key)
    return f"{sum(values) / len(values):.0%}" if values else "N/A"


def read_progress(path: Path) -> list[tuple[float, str, str, int, int, str, str]]:
    rows = []
    for line in path.read_text().splitlines():
        cells = line.split("\t") + [""] * 2
        rows.append((float(cells[0]), cells[1], cells[2], int(cells[3]), int(cells[4]), cells[5], cells[6]))
    return rows


def spans(rows: list, stage: str) -> list[Span]:
    out: list[Span] = []
    for at, name, state, samples, total, why, _ in rows:
        if name != stage:
            continue
        if out and out[-1].state == state and out[-1].why == why:
            out[-1] = out[-1]._replace(end=at, samples=samples, total=total)
        else:
            if out:
                out[-1] = out[-1]._replace(end=at)
            out.append(Span(stage, state, at, at, samples, total, why))
    return out


def report(out: Path) -> None:
    print("== " + out.name)
    print((out / "conditions.txt").read_text().strip())
    rows = read_table(out / "samples.tsv")
    if (out / "progress.tsv").exists():
        progress = read_progress(out / "progress.tsv")
        for stage in ("TRANSCRIBE", "DIARIZE"):
            report_stage(out, stage, spans(progress, stage), progress, rows)
    report_memory(out, rows)
    evictions = [line.split("\t") for line in (out / "evictions.tsv").read_text().splitlines()] if (out / "evictions.tsv").exists() else []
    lowest = min((int(cells[2]) for cells in evictions), default=None)
    if (out / NPU_CHECK).exists():
        print_npu_check(json.loads((out / NPU_CHECK).read_text()))
    began = [line for line in (out / "conditions.txt").read_text().splitlines() if line.startswith("시작")]
    if len(began) > 1:
        print(f"재는 쪽만 {len(began) - 1}번 새로 시작했다(adbd 가 다시 뜨면 함께 죽는다)")
    print(f"다른 프로세스: 세는 동안 시스템이 {sum(int(c[1]) for c in evictions)}건 끝냄, 가장 낮은 adj {lowest}")


def report_stage(out: Path, stage: str, parts: list[Span], progress: list, rows: list[dict[str, str]]) -> None:
    active = [part for part in parts if part.state in ("RUNNING", "PAUSED")]
    if not active:
        return print(f"{stage}: 돌지 않았다")
    begin, end, last = active[0].begin, active[-1].end, active[-1]
    # 앱은 도는 중에 뜨거워 쉬는 것을 1분 넘게 이어질 때만 적는다. 짧은 것과 앞의 1분은 여기 없고 진단 화면에 있다.
    paused = sum(part.end - part.begin for part in active if part.state == "PAUSED")
    # 도중에 멈춘 것은 저장한 데까지만 센다.
    audio, wall = (last.total if parts[-1].state == "DONE" else last.samples) / 16_000, end - begin
    if not audio:
        return print(f"{stage}: 저장한 것 없이 끝났다({last.why})")
    during = [row for row in rows if begin <= float(row["uptime"]) <= end]
    opened = next((row[0] for row in progress if row[1] == stage and row[2] == "RUNNING" and row[6]), None)
    first = next((row[0] for row in progress if row[1] == stage and row[3] > 0), None)
    print(f"{stage}: 음성 {audio:.1f}초, 걸린 시간 {wall:.0f}초(쉰다고 적은 것 {paused:.0f}초), RTF {wall / audio:.3f}, {audio / wall:.2f}배"
          + (f", 그것을 빼면 {audio / (wall - paused):.2f}배" if paused else ""))
    queued = next((part for part in parts if part.state == "QUEUED"), None)
    if stage == "TRANSCRIBE" and queued:
        print(f"  표본율 바꾸기 {begin - queued.begin:.1f}초")
    print(f"  모델을 열기까지 {opened - begin:.1f}초, 첫 조각까지 {first - begin:.1f}초" if opened and first else "  첫 조각 시각을 모른다")
    for part in active:
        if part.state == "PAUSED":
            print(f"  쉼 {part.why}: 시작 뒤 {part.begin - begin:.0f}초부터 {part.end - part.begin:.0f}초 동안, 저장한 자리 {part.samples / 16_000:.0f}초")
    if len(during) < 3:
        return print("  표본이 모자라 메모리와 온도는 이 단계만 따로 말할 수 없다")
    ticks = [(float(row["uptime"]), row["engine"], int(row["ticks"])) for row in during if row["ticks"]]
    pairs = [(a, b) for a, b in zip(ticks, ticks[1:]) if a[1] == b[1]]
    cpu = sum(b[2] - a[2] for a, b in pairs) / sum(b[0] - a[0] for a, b in pairs) if pairs else 0  # 1초에 100이 코어 하나
    skin, level, charge = (numbers(during, key) for key in ("skin", "level", "charge"))
    warmth = f"{skin[0]:.1f} -> 최고 {max(skin):.1f}도" if skin else "온도 N/A(기기가 알려 주지 않는다)"
    print(
        f"  엔진 RSS 최고 {max(numbers(during, 'rss'), default=0):.0f}MB(익명 {max(numbers(during, 'anon'), default=0):.0f}MB),"
        f" swap 최고 {max(numbers(during, 'swap'), default=0):.0f}MB, 앱 본체 RSS 최고 {max(numbers(during, 'app_rss'), default=0):.0f}MB,"
        f" 여유 메모리 최저 {min(numbers(during, 'available')):.0f}MB\n"
        f"  CPU {cpu:.0f}%(코어 하나가 100%, 기기 전체 {CORES * 100}%),"
        f" adj 엔진 {sorted(set(numbers(during, 'engine_adj')))} 본체 {sorted(set(numbers(during, 'app_adj')))}\n"
        f"  표면 {warmth}, Thermal Status 최고 {max(numbers(during, 'thermal')):.0f},"
        f" 배터리 {level[0]:.0f} -> {level[-1]:.0f}% ({(charge[0] - charge[-1]) / 1000:.0f}mAh), 충전 중이던 시간 {share(during, 'charging')},"
        f" 화면이 켜져 있던 시간 {share(during, 'screen')}"
    )
    if stage == "TRANSCRIBE" and (out / "result.db").exists():
        print_devices(out / "result.db")
    print_course(stage, progress, during)
    return None


def print_npu_check(check: dict[str, object]) -> None:
    if not check:
        return print("NPU 확인: 한 적이 없다")
    verdict = {True: "맞는 답을 냈다", False: "틀린 답을 냈다"}.get(check.get("is_right"), f"답을 보지 못했다(실패 {check.get('failures', 0)}번)")
    written = time.strftime("%m-%d %H:%M:%S", time.localtime(int(check["written"]) / 1000))
    return print(f"NPU 확인: {verdict}. {check.get('detail', '')} ({written} 에 적음)")


def print_devices(path: Path) -> None:
    """앱이 구간마다 적은 장치. 고른 장치가 아니라 엔진이 알린 것이다."""
    with contextlib.closing(sqlite3.connect(path)) as db:
        devices = db.execute("SELECT device, COUNT(*), SUM(end_sample - begin_sample) FROM transcript_pieces GROUP BY device").fetchall()
        npu, failures = db.execute("SELECT npu_model_sha256, npu_failures FROM processing_runs WHERE stage = 'TRANSCRIBE'").fetchone()
    print("  돌린 장치: " + ", ".join(f"{device or '모름'} {count}구간 {samples / 16_000:.0f}초" for device, count, samples in devices)
          + f", NPU 모델 {(npu or '없음')[:12]}, 이어서 실패한 횟수 {failures}")


def print_course(stage: str, progress: list, rows: list[dict[str, str]], every: float = 300) -> None:
    """시간이 지나며 얼마나 느려지는지. 쉰 시간도 걸린 시간에 들어 있다."""
    points = [(at, samples) for at, name, state, samples, *_ in progress if name == stage and state != "QUEUED"]
    print("  | 지난 시간 | 음성 | 배속 | 표면 온도 | Thermal Status | 최고 클럭(MHz) | 배터리 | 충전 | 화면 켜짐 |\n  |---|---|---|---|---|---|---|---|---|")
    origin, mark = points[0], points[0]
    for point in points[1:]:
        if point[0] - mark[0] < every and point != points[-1]:
            continue
        near = [row for row in rows if mark[0] <= float(row["uptime"]) <= point[0]]
        if near and point[0] > mark[0]:
            audio = (point[1] - mark[1]) / 16_000
            skin = numbers(near, "skin")
            warmth = f"{sum(skin) / len(skin):.1f}도" if skin else "N/A"
            print(f"  | {point[0] - origin[0]:.0f}초 | {audio:.0f}초 | {audio / (point[0] - mark[0]):.2f}배 | {warmth}"
                  f" | {max(numbers(near, 'thermal')):.0f} | {near[-1]['max_mhz'].strip(',')} | {near[-1]['level']}%"
                  f" | {share(near, 'charging')} | {share(near, 'screen')} |")
        mark = point


def report_memory(out: Path, rows: list[dict[str, str]]) -> None:
    path = out / "memory.tsv"
    if path.exists():
        cells = [line.split("\t") for line in path.read_text().splitlines()]
        pss, native = ([int(row[at]) for row in cells if row[at]] for at in (1, 2))
        print(f"엔진 PSS 최고 {max(pss) / 1024:.0f}MB, native heap PSS 최고 {max(native) / 1024:.0f}MB ({len(pss)}번 잼)")
    if (out / "cores.tsv").exists():
        print("엔진이 쓸 수 있는 코어: " + ", ".join(line.split("\t", 1)[1].replace("\t", " ") for line in (out / "cores.tsv").read_text().splitlines()))
    print(f"여유 메모리 {numbers(rows, 'available')[0]:.0f} -> 최저 {min(numbers(rows, 'available')):.0f}MB")


# ---- 견주기 ----


def compare(out: Path, speech: Path, language: str) -> int:
    """[speech] 는 같은 녹음에서 앱이 만든 16kHz 파일이어야 한다. 에뮬레이터에서 꺼낸 것을 쓰고 해시로 확인한다."""
    wanted = (out / "speech16k.sha256").read_text().strip()
    with speech.open("rb") as file:
        found = hashlib.file_digest(file, "sha256").hexdigest()
    if wanted != found:
        sys.exit(f"기기가 엔진에 넣은 소리와 다르다: {wanted[:12]} != {found[:12]}")
    cached = speech.with_suffix(".pc-asr.json")
    if cached.exists():
        pc = {"asr": json.loads(cached.read_text()), "probabilities": pipeline.diarize_on_pc(speech)}
    else:
        pc = pipeline.run_on_pc(speech, speech.parent, pipeline.Choice(language, None))
        (speech.parent / "pc-asr.json").rename(cached)
    checks = pipeline.Checks()
    pipeline.compare_with_pc(checks, pipeline.read_result(out / "result.db"), pc, terms=[])
    return checks.failed


def clean(device: Device) -> None:
    left = device.shell(f"ls {FOLDER} 2>/dev/null").split()
    print("지울 것:", *left)
    device.shell(f"rm -rf {FOLDER}")
    remove_driver(device)
    print("앱과 모델은 그대로 있다")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("install").add_argument("apk", type=Path)
    commands.add_parser("models").add_argument("files", nargs="+")
    run = commands.add_parser("run")
    run.add_argument("out", type=Path)
    run.add_argument("audio", nargs="+", type=Path)
    run.add_argument("--language", default="ko")
    run.add_argument("--keep", action="store_true", help="처리한 녹음을 앱에 남긴다")
    run.add_argument("--need-mb", type=int, default=3500, help="시작할 때 있어야 하는 여유 메모리. NPU 로 하면 2500")
    run.add_argument("--break-npu", action="store_true", help="NPU 로 하는 도중에 모델을 망가뜨려 CPU 로 이어지는지 본다")
    alone = commands.add_parser("idle")
    alone.add_argument("out", type=Path)
    alone.add_argument("--minutes", type=float, default=10)
    commands.add_parser("report").add_argument("out", type=Path)
    against = commands.add_parser("compare")
    against.add_argument("out", type=Path)
    against.add_argument("speech", type=Path)
    against.add_argument("--language", default="ko")
    commands.add_parser("count")
    commands.add_parser("clean")
    args = parser.parse_args()
    if "out" in args and not re.fullmatch(r"[a-z0-9]+", args.out.name):
        parser.error("결과 폴더의 이름은 영문 소문자와 숫자로만 짓는다")
    os.environ.setdefault("DEVICE_DIR", FOLDER)

    if args.command == "report":
        return report(args.out)
    if args.command == "compare":
        sys.exit(compare(args.out, args.speech, args.language) != 0)
    device = Device.from_env()
    try:
        match args.command:
            case "install": install(device, args.apk)
            case "idle": idle(device, args.out, args.minutes)
            case "clean": clean(device)
            case _:
                if args.command == "run" and is_over(args.out):
                    sys.exit("이미 끝난 시험이다. report 로 보거나, 새로 하려면 다른 결과 폴더를 준다")
                if args.command == "run" and not states(device, f"measure-{args.out.name}"):
                    wait_until_ready(device, args.need_mb)
                with driver(device):
                    match args.command:
                        case "models": install_models(device, args.files)
                        case "run": ended = measure(device, args.out, args.audio, args.language, args.keep, args.break_npu)
                        case "count": print(ask(device, "count"))
                if args.command == "run" and ended != "끝":
                    sys.exit("끝까지 하지 못했다. 통과가 아니다")
    except Disconnected as error:
        print(f"연결이 끊겼다. 기기의 처리는 계속된다. 다시 붙은 뒤 같은 명령을 돌린다: {error}", file=sys.stderr)
        sys.exit(DISCONNECTED)


if __name__ == "__main__":
    main()
