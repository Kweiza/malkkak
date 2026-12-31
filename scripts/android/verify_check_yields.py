# /// script
# requires-python = ">=3.12"
# dependencies = ["numpy==2.4.2", "soxr==1.2.0"]
# ///
"""모델 파일을 확인하거나 받는 도중, 파일을 가져오는 도중에 녹음을 시작해, 하던 일은 비켜 주고 녹음은 소리를 놓치지 않는지 본다.

    uv run scripts/android/verify_check_yields.py -s <serial> check|download|import [--times 2] [--seconds N]

  check     설정 > 모델 관리에서 「파일 확인」을 누르고 곧바로 홈으로 나와 녹음한다. 넷을 본다.
              1. 앱이 녹음에 「기기가 밀려 놓친 소리」를 적지 않았다.
              2. 파일의 길이가 시스템이 적어 둔 마이크를 쓴 시간과 0.3초 넘게 다르지 않다.
              3. 녹음하는 동안 앱이 파일을 거의 읽지 않는다. 누르기 전에는 읽고 있었어야 한다.
              4. 녹음이 끝나면 아무것도 누르지 않아도 모델을 처음부터 끝까지 읽고, 모델은 설치된 채로 남는다.
  download  시험 서버(scripts/models/test_server.py, adb reverse tcp:8099 tcp:8099)에서 전사 모델을 받는 도중에 녹음을 시작해 다 받은 뒤까지
            --seconds 초(처음 값 130) 동안 녹음한다. 녹음하는 동안 초당 20MB 를 넘지 않으면서 끝까지 받되 파일을 읽지는 않고, 확인은
            녹음이 끝난 뒤에 해서 설치된다.
            놓친 소리는 위와 같이 본다.
  import    --minutes 분짜리(처음 값 60) 소리와 영상을 번갈아 공유하고, 풀고 있을 때 --seconds 초(처음 값 40) 녹음한다. 녹음하는 동안 앱이
            쓰는 것이 녹음 자신의 것뿐이고, 끝나면 아무것도 누르지 않아도 다시 푸는지 본다. 놓친 소리는 위와 같이 본다.
            --whole 이면 두 파일을 그냥 가져온 것과, 도중에 --times 번 녹음하며 끝까지 가져온 것의 소리가 한 바이트도 다르지 않은지만 본다.
            만든 파일은 --media <폴더>에 두고 다시 쓸 수 있다.

아무 일도 하지 않을 때 같은 길이로 녹음한 것을 사이사이에 끼워 견준다. 오래 녹음할수록 우연히 놓칠 틈도 많다. 컴퓨터가 바쁘면 에뮬레이터는 앱이
아무 일을 하지 않아도 소리를 놓친다. 둘 다 놓쳤으면 앱 탓인지 알 수 없으므로 「판단 못 함」으로 끝낸다(종료 코드 3).
앱의 자료(app.malgyeol.debug)를 고친다. import 는 비운다. 에뮬레이터에서만 쓴다. check 와 download 는 online debug 앱을, import 는 켤 때 안내가 뜨지 않는
offline debug 앱을 깔고 한다.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
from collections.abc import Callable, Iterator
from contextlib import contextmanager
from pathlib import Path
from typing import NamedTuple, NoReturn

import verify_import
from verify_pipeline import ADB, ASR_MODEL, CATALOG, PACKAGE, Checks, Device, install_models
from verify_record_first import DETAIL, RECORD, SHORT, TAG, Buttons, Trial, device_seconds, find_buttons, record, summary, tap

MB = 1_000_000
QUIET = 30 * MB  # 녹음하는 동안 화면과 DB 가 읽는 것은 이보다 훨씬 적다
FASTEST = 21 * MB  # 녹음하는 동안 1초에 받는 양. 앱의 상한 20MB 에 재는 틈의 어긋남을 더했다
SETTLES = 1.0  # 누른 때부터 읽던 블록을 마치고 멈출 때까지 봐주는 시간
MODEL = "asr-q8_0"
PINNED = next(spec for spec in json.loads(CATALOG.read_text()) if spec["id"] == MODEL)["file"]
FOLDER = f"files/models/{MODEL}/{PINNED['sha256'][:12]}"
IMPORTS = "files/imports/*/*/audio.wav"
SOUNDS = " ".join(f"/data/data/{PACKAGE}/{path}" for path in (IMPORTS, "files/recordings/*/audio.wav"))
RECORDS = 96_000  # 녹음이 1초에 스스로 쓰는 양. 48kHz 16비트
IMPORT_RESTS = MB  # 재는 틈과 녹음이 모아 쓰는 것의 어긋남
IMPORT_STUCK = 300.0
IMPORT_RESUMES = 5.0  # 녹음이 끝난 뒤 다시 푸는지 지켜보는 시간


class Sample(NamedTuple):
    at: float
    read: int  # 앱이 지금까지 파일에서 읽은 바이트. 연결에서 온 것은 들지 않는다
    written: int


class Meter:
    """앱 프로세스가 읽고 쓴 바이트를 기기 안에서 0.2초마다 적는다."""

    def __init__(self, device: Device):
        self.device = device
        self.samples: list[Sample] = []

    @contextmanager
    def running(self) -> Iterator[None]:
        pid = self.device.pid(PACKAGE)
        loop = f"while cat /proc/{pid}/io >/dev/null; do echo $(date +%s.%N) $({self.look(pid)}); sleep 0.2; done"
        process = subprocess.Popen([ADB, "-s", self.device.serial, "shell", f"su 0 sh -c '{loop}'"], stdout=subprocess.PIPE, text=True)
        try:
            yield
        finally:
            process.kill()
            lines = re.findall(r"^(\d+\.\d+) rchar: (\d+) wchar: (\d+)$", process.communicate()[0], re.M)
            self.samples = [Sample(float(at), int(read), int(written)) for at, read, written in lines]
            assert self.samples, "앱이 읽고 쓴 양을 재지 못했다"

    def look(self, pid: str) -> str:
        return f'grep -E "^(rchar|wchar)" /proc/{pid}/io'

    def between(self, start: float, end: float) -> Sample:
        """[start] 바로 앞에 잰 것부터 [end] 까지."""
        first = max((s for s in self.samples if s.at <= start), key=lambda s: s.at, default=self.samples[0])
        last = max((s for s in self.samples if s.at <= end), key=lambda s: s.at)
        return Sample(last.at - first.at, last.read - first.read, last.written - first.written)


class SoundMeter(Meter):
    """쓴 양을 소리 파일이 늘어난 것으로 잰다. 앱이 쓴 바이트에는 에뮬레이터가 화면을 그리려고 내보내는 것이 1초에 1MB 넘게 섞인다."""

    def look(self, pid: str) -> str:
        # 다 가져온 것은 녹음의 자리로 옮겨 간다. 함께 세어야 줄어들지 않는다.
        return f"n=0; for s in $(stat -c %s {SOUNDS} 2>/dev/null); do n=$((n+s)); done; echo rchar: 0 wchar: $n"


def loses_nothing(trial: Trial) -> bool:
    return not trial.lost and trial.short < SHORT


def told(trial: Trial) -> str:
    return f"녹음 {trial.seconds:.1f}초, 놓친 곳 {len(trial.lost)}({sum(trial.lost) / 1000:.1f}초), 모자란 길이 {trial.short:.2f}초, 컴퓨터 부하 {os.getloadavg()[0]:.0f}"


def is_installed(device: Device) -> bool:
    return device.app(f"ls {FOLDER}/receipt.json 2>/dev/null") != "" and device.app(f"ls {FOLDER}/doubt 2>/dev/null") == ""


def wait_until_idle(device: Device) -> None:
    """앱이 파일을 그만 읽을 때까지 기다린다. 확인을 다시 시작할 틈은 준다."""
    pid = device.pid(PACKAGE)
    time.sleep(1)
    for _ in range(90):
        first, last = (int(x) for x in re.findall(r"rchar: (\d+)", device.shell(f"su 0 sh -c 'cat /proc/{pid}/io; sleep 1.5; cat /proc/{pid}/io'")))
        if last - first < 2 * MB:
            return
    sys.exit("앱이 파일을 계속 읽는다")


def recorded_at(device: Device, trial: Trial) -> tuple[float, float]:
    """녹음 단추를 누른 때와 마이크를 닫은 때."""
    tapped = device_seconds(device, f"logcat -d -v epoch -s {TAG}:I")[-1]
    return tapped, tapped + trial.opened + trial.seconds + trial.short


def checking(device: Device, checks: Checks, buttons: Buttons, args) -> Callable[[int], Trial]:
    settings = device.locate("설정", 90)
    tap(device, settings)
    models = device.locate("모델 관리", 90)
    tap(device, models)
    button = device.locate("파일 확인", 90)
    device.shell("input keyevent KEYCODE_BACK; sleep 1; input keyevent KEYCODE_BACK; sleep 1")

    def once(number: int) -> Trial:
        meter = Meter(device)
        with meter.running():
            device.shell(f"input tap {settings[0]} {settings[1]}; sleep 1; input tap {models[0]} {models[1]}; sleep 1")
            began = float(device.shell("date +%s.%N"))
            device.shell(f"input tap {button[0]} {button[1]}; sleep 0.3; input keyevent KEYCODE_BACK; sleep 0.4; input keyevent KEYCODE_BACK; sleep 0.4")
            trial = record(device, buttons, args.seconds, rivals=0)
            tapped, closed = recorded_at(device, trial)
            wait_until_idle(device)
        before = meter.between(began, tapped).read
        during = meter.between(tapped + SETTLES, closed)
        after = meter.between(closed, float("inf")).read
        checks.check(
            f"확인하는 도중 {number}",
            loses_nothing(trial) and 0 < before < PINNED["size"] and during.read < QUIET and after >= PINNED["size"] and is_installed(device),
            f"{told(trial)}. 앱이 읽은 양: 누르기 전 {before / MB:.0f}MB, 녹음하는 {during.at:.1f}초 동안 {during.read / MB:.1f}MB, "
            f"끝난 뒤 {after / MB:.0f}MB(모델 {PINNED['size'] / MB:.0f}MB)",
            words=("좋음", "나쁨"),
        )
        return trial

    return once


def downloading(device: Device, checks: Checks, buttons: Buttons, args) -> Callable[[int], Trial]:
    def once(number: int) -> Trial:
        device.stop()
        device.app(f"rm -rf files/models/{MODEL}; printf %s http://127.0.0.1:8099/ > files/model_origin")
        device.open()
        device.tap("Wi-Fi로 받기")
        device.shell("sleep 1; input keyevent KEYCODE_BACK; sleep 1")  # 받는 중이라고 알리는 창을 닫는다
        meter = Meter(device)
        with meter.running():
            trial = record(device, buttons, args.seconds, rivals=0)
            tapped, closed = recorded_at(device, trial)
            wait_until_idle(device)
        during = meter.between(tapped + SETTLES, closed)
        first = meter.between(tapped + SETTLES, tapped + SETTLES + 30)  # 다 받은 뒤까지 넣으면 빨리 받아도 느려 보인다
        speed = first.written / first.at
        after = meter.between(closed, float("inf"))
        checks.check(
            f"받는 도중 {number}", loses_nothing(trial) and during.written > QUIET and speed < FASTEST and during.read < QUIET
            and after.written < QUIET and after.read >= PINNED["size"] and is_installed(device),
            f"{told(trial)}. 녹음하는 {during.at:.1f}초 동안 쓴 것 {during.written / MB:.0f}MB(처음 30초는 초당 {speed / MB:.0f}MB), 파일에서 읽은 것 {during.read / MB:.1f}MB. "
            f"끝난 뒤 쓴 것 {after.written / MB:.0f}MB, 읽은 것 {after.read / MB:.0f}MB(모델 {PINNED['size'] / MB:.0f}MB)",
            words=("좋음", "나쁨"),
        )
        return trial

    return once


def long_cases(minutes: int) -> list[verify_import.Case]:
    return [
        verify_import.Case(f"{minutes}분 소리.m4a", "-i {wav} -c:a aac_at -b:a 128k", mime="audio/mp4"),
        verify_import.Case(
            f"{minutes}분 영상.mp4",
            "-f lavfi -i testsrc=size=1280x720:rate=15 -i {wav} -shortest -c:v h264_videotoolbox -b:v 1200k -c:a aac_at -b:a 128k",
            mime="video/mp4",
        ),
    ]


def push_long(imports: verify_import.Device, folder: Path, minutes: int) -> None:
    folder.mkdir(parents=True, exist_ok=True)
    cases = long_cases(minutes)
    if missing := [case for case in cases if not (folder / case.name).exists()]:
        with tempfile.TemporaryDirectory() as temporary:
            speech = Path(temporary) / "speech.wav"
            verify_import.make_speech(speech, minutes * 60)
            for case in missing:
                shutil.move(verify_import.make(case, speech, Path(temporary)), folder / case.name)
    imports.push(*(folder / case.name for case in cases))


def await_importing(device: Device, imports: verify_import.Device, more: int = 8 * MB) -> None:
    """푸는 일이 한창일 때까지, 곧 [more] 바이트를 더 풀 때까지 기다린다."""
    def written() -> int:
        return sum(map(int, device.app(f"stat -c %s {IMPORTS} 2>/dev/null || true").split()))

    goal, busy_at, deadline = written() + more, time.monotonic(), time.monotonic() + IMPORT_STUCK
    while written() < goal:
        if time.monotonic() > deadline:
            sys.exit("가져오기가 더 나아가지 않는다")
        if imports.importing():
            busy_at = time.monotonic()
        elif time.monotonic() - busy_at > 15:  # 공유한 것이 앱에 닿기까지 틈이 있다
            sys.exit("녹음을 끼워 넣기 전에 가져오기가 끝났다")
        time.sleep(0.2)


def rests(device: Device, trial: Trial, meter: Meter) -> tuple[bool, str]:
    """녹음하는 동안 푸는 일을 쉬고, 녹음이 끝나자 다시 풀었는지."""
    tapped, closed = recorded_at(device, trial)
    during = meter.between(tapped + SETTLES, closed)
    after = meter.between(closed + SETTLES, closed + SETTLES + IMPORT_RESUMES)
    decoded = during.written - during.at * RECORDS
    return (
        decoded < IMPORT_RESTS and after.written > MB,
        f"푼 소리: 녹음하는 {during.at:.1f}초 동안 {max(decoded, 0) / MB:.1f}MB, 끝난 뒤 {after.at:.1f}초 동안 {after.written / MB:.1f}MB",
    )


def importing(device: Device, checks: Checks, buttons: Buttons, args) -> Callable[[int], Trial]:
    imports = args.imports
    cases = long_cases(args.minutes)

    def once(number: int) -> Trial:
        case = cases[(number - 1) % len(cases)]
        imports.share(case)
        await_importing(device, imports)
        meter = SoundMeter(device)
        with meter.running():
            trial = record(device, buttons, args.seconds, rivals=0, leave=lambda _: time.sleep(SETTLES + IMPORT_RESUMES))
        has_rested, wrote = rests(device, trial, meter)
        checks.check(f"{case.name} {number}", loses_nothing(trial) and has_rested, f"{told(trial)}. {wrote}", words=("좋음", "나쁨"))
        start_empty(device, imports)
        return trial

    return once


def go_back(device: Device) -> None:
    """녹음의 화면에서 홈으로. 가져오는 동안 홈은 막대가 움직여 읽을 수 없으므로 화면이 바뀔 틈만 준다."""
    device.locate(DETAIL, 90)
    device.shell("input keyevent KEYCODE_BACK; sleep 2")


def import_whole(device: Device, checks: Checks, buttons: Buttons, args) -> None:
    """두 파일을 그냥 가져온 것과, 도중에 --times 번 녹음하며 가져온 것이 같은지 본다."""
    imports = args.imports
    cases = long_cases(args.minutes)

    def sounds(times: int) -> dict[str, str]:
        start_empty(device, imports)
        imports.share(*cases)
        await_importing(device, imports)
        for number in range(1, times + 1):
            await_importing(device, imports)
            meter = SoundMeter(device)
            with meter.running():
                trial = record(device, buttons, args.seconds, rivals=0, leave=go_back)
                time.sleep(IMPORT_RESUMES)
            has_rested, wrote = rests(device, trial, meter)
            checks.check(f"도중에 녹음 {number}", has_rested, f"{told(trial)}. {wrote}", words=("쉬었음", "쉬지 않음"))
        deadline = time.monotonic() + IMPORT_STUCK + args.minutes * 60  # 아주 바쁜 컴퓨터에서도 소리 길이보다는 빨리 푼다
        while imports.importing():
            if time.monotonic() > deadline:
                sys.exit("가져오기가 끝나지 않는다")
            time.sleep(1)
        rows = imports.recordings()
        return {case.name: device.app(f"sha256sum files/recordings/{rows[Path(case.name).stem]['id']}/audio.wav").split()[0] for case in cases}

    alone, disturbed = sounds(0), sounds(args.times)
    for name, sound in alone.items():
        checks.check(f"{name} 끝까지", disturbed[name] == sound, f"그냥 {sound[:12]}, {args.times}번 쉬며 {disturbed[name][:12]}", words=("같음", "다름"))


def start_empty(device: Device, imports: verify_import.Device) -> None:
    """앞에서 녹음하고 가져온 것을 지우고 홈을 연다."""
    imports.reset(keep_files=True)
    device.open()
    device.locate(RECORD, 90)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("-s", dest="serial", required=True)
    parser.add_argument("what", choices=["check", "download", "import"])
    parser.add_argument("--times", type=int, default=2)
    parser.add_argument("--seconds", type=float)
    parser.add_argument("--minutes", type=int, default=60)
    parser.add_argument("--whole", action="store_true")
    parser.add_argument("--media", type=Path)
    args = parser.parse_args()
    args.seconds = args.seconds or {"check": 8, "download": 130, "import": 40}[args.what]
    device = Device(args.serial)
    checks = Checks()
    device.app("rm -f files/model_origin")
    if args.what == "import":
        args.imports = verify_import.Device(args.serial)
        with tempfile.TemporaryDirectory() as temporary:
            args.imports.reset()
            push_long(args.imports, args.media or Path(temporary), args.minutes)
    elif not is_installed(device):
        install_models(device)
    for permission in ("RECORD_AUDIO", "POST_NOTIFICATIONS"):
        device.shell(f"pm grant {PACKAGE} android.permission.{permission}")
    device.stop()
    device.wake()
    device.open()
    buttons = find_buttons(device)

    if args.whole:
        import_whole(device, checks, buttons, args)
        finish(checks)

    alone: list[Trial] = []

    def record_alone() -> None:
        wait_until_idle(device)
        alone.append(record(device, buttons, args.seconds, rivals=0))
        print(f"  (빈 녹음 {len(alone)}  {told(alone[-1])})", flush=True)

    once = {"check": checking, "download": downloading, "import": importing}[args.what](device, checks, buttons, args)
    trials = []
    record_alone()
    for number in range(1, args.times + 1):
        trials.append(once(number))
        record_alone()
    summary("아무 일도 하지 않을 때", alone)
    summary({"check": "확인하는 도중", "download": "받는 도중", "import": "가져오는 도중"}[args.what], trials)
    if not all(map(loses_nothing, trials)) and not all(map(loses_nothing, alone)):
        print("판단 못 함: 아무 일도 하지 않을 때의 녹음도 소리를 놓쳤다. 컴퓨터가 덜 바쁠 때 다시 한다")
        sys.exit(3)
    finish(checks)


def finish(checks: Checks) -> NoReturn:
    print("통과" if checks.failed == 0 else f"어긋난 것 {checks.failed}가지")
    sys.exit(checks.failed != 0)


if __name__ == "__main__":
    main()
