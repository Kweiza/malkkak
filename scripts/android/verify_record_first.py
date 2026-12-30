# /// script
# requires-python = ">=3.12"
# dependencies = ["numpy==2.4.2", "soxr==1.2.0"]
# ///
"""전사와 화자 분리가 계산하는 도중에 녹음을 시작해, 녹음이 소리를 놓치지 않는지 본다.

    uv run scripts/android/verify_record_first.py -s <serial> [--times 7] [--seconds 12] [--starve <에뮬레이터 PID>] a.wav [b.wav ...]

먼저 WAV 를 이은 녹음을 한 번에 처리해 둔다. 다시 처리하면서 단계마다 --times 번, 엔진이 계산하는 때를 골라 녹음을 시작하고
--seconds 초 뒤에 끝낸다. 넷을 본다.

  1. 앱이 녹음에 「기기가 밀려 놓친 소리」를 적지 않았다.
  2. 파일의 길이가 시스템이 적어 둔 마이크를 쓴 시간과 SHORT 초 넘게 다르지 않다. 앱의 셈이 틀려도 드러난다.
  3. 엔진 프로세스가 곧바로 없어지고, 녹음이 끝나면 아무것도 누르지 않아도 다시 뜬다.
  4. 끝까지 간 결과가 한 번에 처리한 것과 같다.

누른 때부터 마이크가 열릴 때까지와 엔진이 없어질 때까지의 시간도 적는다. 처리하지 않을 때 녹음한 값을 옆에 둔다.

  --starve    에뮬레이터를 가장 낮은 우선순위로 내리고, 녹음하는 동안 같은 우선순위의 빈 계산 --rivals 개와 CPU 를 다투게 한다.
              바쁜 컴퓨터의 에뮬레이터를 흉내 낸다. 이때 안에서 계산이 돌면 오디오 드라이버가 소리를 잃는다. 다른 일은 이 우선순위에
              밀리지 않는다. 한번 내린 우선순위는 에뮬레이터를 다시 켜야 돌아온다.
  --no-compare  녹음만 본다. 끝까지 처리하지 않는다.

앱의 자료(app.malgyeol.debug)를 비운다. 에뮬레이터에서만 쓴다.
"""

from __future__ import annotations

import argparse
import re
import subprocess
import sys
import tempfile
import time
from collections.abc import Callable, Iterator
from contextlib import contextmanager
from pathlib import Path
from statistics import median
from typing import NamedTuple

from verify_pipeline import (
    PACKAGE, Checks, Choice, Device, Progress, compare_runs, dump, install_models, is_done, process_whole, start, start_over,
    write_recording,
)

ENGINE = f"{PACKAGE}:engine"
TAG = "RecordFirst"
RECORD = "녹음 시작"  # 홈 화면
DETAIL = "A-B"  # 녹음 하나의 화면
KOREAN = Choice("ko", None)
STAGES = {"TRANSCRIBE": "전사 중", "DIARIZE": "화자 분리 중"}
SHORT = 0.3
STOPS_WITHIN = 2.0
RESUMES_WITHIN = 10.0
LEAST = 3  # 화자 분리는 빨라서 --times 번을 채우기 전에 끝날 수 있다
STARVED = 5  # CPU 를 다투게 하면 앱이 하는 일도 늦어진다. 시간의 기준을 이만큼 늘린다.


class Trial(NamedTuple):
    opened: float  # 누른 때부터 마이크가 열릴 때까지(초)
    stopped: float | None  # 누른 때부터 엔진 프로세스가 없어질 때까지. 없어지지 않았으면 None
    resumed: float | None  # 마이크를 닫은 때부터 엔진 프로세스가 다시 뜰 때까지. 다시 뜨지 않았으면 None
    lost: list[int]  # 앱이 적은 놓친 소리(ms)
    seconds: float  # 파일의 길이
    short: float  # 마이크를 쓴 시간에서 파일의 길이를 뺀 것


class Buttons(NamedTuple):
    record: tuple[int, int]
    stop: tuple[int, int]


def tap(device: Device, spot: tuple[int, int]) -> None:
    device.adb("shell", f"input tap {spot[0]} {spot[1]}")


def go_home(device: Device) -> None:
    """녹음을 끝내거나 전사를 시작한 뒤에는 그 녹음의 화면이다. 전환이 끝나기 전에 누른 것은 버려지므로 화면이 바뀐 것을 보고 움직인다."""
    device.locate(DETAIL, 90)
    device.shell("input keyevent KEYCODE_BACK")
    device.locate(RECORD, 90)
    time.sleep(1)


def is_computing(device: Device) -> bool:
    """0.5초 동안 엔진이 CPU 를 코어 하나 넘게 썼다."""
    pid = device.pid(ENGINE)
    if not pid:
        return False
    read = f"cut -d' ' -f14,15 /proc/{pid}/stat 2>/dev/null"
    ticks = [int(x) for x in device.shell(f"{read}; sleep 0.5; {read}").split()]
    return len(ticks) == 4 and sum(ticks[2:]) - sum(ticks[:2]) > 60


def device_seconds(device: Device, command: str) -> list[float]:
    return [float(x) for x in re.findall(r"^\s*(\d{10}\.\d+)", device.shell(command), re.M)]


def microphone_used(device: Device, after: float) -> tuple[float, float]:
    """시스템이 적어 둔, 우리 앱이 [after] 뒤로 마이크를 연 때와 닫은 때."""
    now, *lines = device.shell(f"date '+%s.%N %H:%M:%S:%N'; dumpsys audio | grep -E 'rec (start|update|stop)' | grep {PACKAGE}").splitlines()
    epoch, local = now.split()
    midnight = float(epoch) - _of_day(local)
    waits = [(midnight + _of_day(line.split()[1]) - after) % 86_400 for line in lines]
    used = [after + wait for wait in waits if wait < 3_600]
    return used[0], used[-1]


def process_events(device: Device, event: str, after: float) -> list[float]:
    return [at for at in device_seconds(device, f"logcat -d -b events -v epoch -s {event} | grep {ENGINE}") if at >= after]


def _of_day(text: str) -> float:
    hours, minutes, seconds, fraction = text.split(":")
    return int(hours) * 3600 + int(minutes) * 60 + int(seconds) + float(f"0.{fraction}")


@contextmanager
def crowd(count: int) -> Iterator[None]:
    rivals = [subprocess.Popen(["nice", "-n", "20", "yes"], stdout=subprocess.DEVNULL) for _ in range(count)]
    try:
        yield
    finally:
        for rival in rivals:
            rival.kill()
        for rival in rivals:
            rival.wait()


def recorded(device: Device) -> list[list[str]]:
    """마이크로 녹음한 것만. 그사이에 가져온 파일도 녹음의 자리에 생긴다."""
    rows = device.query("select id, state, duration_ms, capture_profile from recordings")
    return [row for row in rows if not row[3].startswith("import=")]


def record(device: Device, buttons: Buttons, seconds: float, rivals: int, leave: Callable[[Device], None] = go_home) -> Trial:
    """홈 화면에서 녹음을 시작하고 끝낸 뒤 [leave] 로 그 녹음의 화면을 떠난다."""
    known = {row[0] for row in recorded(device)}
    with crowd(rivals):
        device.adb("shell", f"log -t {TAG} tap; input tap {buttons.record[0]} {buttons.record[1]}")
        time.sleep(seconds)
        tap(device, buttons.stop)
        for _ in range(100):
            rows = [row for row in recorded(device) if row[0] not in known]
            if rows and rows[0][1] == "SAVED":
                break
            time.sleep(0.3)
        else:
            sys.exit(f"녹음이 저장되지 않았다: {rows}")
    leave(device)
    tapped = device_seconds(device, f"logcat -d -v epoch -s {TAG}:I")[-1]
    opened, closed = microphone_used(device, tapped)
    died = process_events(device, "am_proc_died", tapped)
    deadline = time.time() + 60
    while died and not (born := process_events(device, "am_proc_start", closed)) and time.time() < deadline:
        time.sleep(1)
    gaps = device.query("select recording_id, lost_ms, kind from recording_gaps")
    lost = [int(ms) for owner, ms, kind in gaps if owner == rows[0][0] and kind == "OVERRUN"]
    length = int(rows[0][2]) / 1000
    return Trial(
        opened - tapped, died[0] - tapped if died else None, born[0] - closed if died and born else None,
        lost, length, closed - opened - length,
    )


def find_buttons(device: Device) -> Buttons:
    """처리하지 않을 때 한 번 녹음하며 단추 자리를 외운다. 바쁠 때 화면을 읽으면 그것이 CPU 를 쓴다."""
    spot = device.locate(RECORD, 90)
    tap(device, spot)
    stop = device.locate("끝내기", 90)
    tap(device, stop)
    go_home(device)
    return Buttons(spot, stop)


def await_computing(device: Device, progress: Progress, stage: str, goal: int) -> int | None:
    """엔진이 [goal] 표본 뒤를 계산할 때까지 기다려 저장한 자리를 돌려준다. 그 전에 단계가 끝났으면 None."""
    deadline = time.time() + 900
    while time.time() < deadline:
        state, saved, _ = progress.look()[stage]
        if state == "DONE":
            return None
        if state == "RUNNING" and saved >= goal and is_computing(device):
            return saved
    sys.exit(f"{STAGES[stage]} 끼어들 자리가 오지 않는다: {progress.look()}")


def interrupt(device: Device, checks: Checks, buttons: Buttons, args, progress: Progress) -> dict[str, list[Trial]]:
    trials: dict[str, list[Trial]] = {stage: [] for stage in STAGES}
    for stage, title in STAGES.items():
        saved = 0
        for number in range(1, args.times + 1):
            # 두 번에 한 번은 조각을 더 끝낸 뒤에 끼어든다. 같은 조각을 되풀이해 버리는 것과 여러 자리에서 잇는 것을 모두 본다.
            saved = await_computing(device, progress, stage, saved + 1 if number % 2 == 0 else saved)
            if saved is None:
                break
            trial = record(device, buttons, args.seconds, args.rivals)
            trials[stage].append(trial)
            slack = STARVED if args.rivals else 1
            checks.check(
                f"{title} {number}",
                not trial.lost and trial.short < SHORT
                and trial.stopped is not None and trial.stopped < STOPS_WITHIN * slack
                and trial.resumed is not None and trial.resumed < RESUMES_WITHIN * slack,
                f"자리 {saved / 16_000:.0f}초, 마이크 {trial.opened:.2f}초, "
                + ("엔진이 계속 돎" if trial.stopped is None else f"엔진은 {trial.stopped:.2f}초 뒤 없어짐")
                + (", 다시 뜨지 않음" if trial.resumed is None else f", 끝나고 {trial.resumed:.2f}초 뒤 다시 뜸")
                + f", 녹음 {trial.seconds:.1f}초, 앱이 적은 놓친 곳 {len(trial.lost)}({sum(trial.lost) / 1000:.1f}초), 모자란 길이 {trial.short:.2f}초",
                words=("좋음", "나쁨"),
            )
            state = device.query("select state, coalesce(pause_reason, 0), coalesce(error_code, 0) from processing_runs")
            assert all(row[0] != "FAILED" for row in state), f"비켜 준 것을 실패로 적었다: {state}"
        if len(trials[stage]) < min(LEAST, args.times):
            sys.exit(f"{title}에 {len(trials[stage])}번밖에 끼어들지 못했다. 더 긴 소리로 한다.")
    return trials


def summary(title: str, trials: list[Trial]) -> None:
    def spread(name: str, values: list[float | None]) -> str:
        known = [value for value in values if value is not None]
        return f", {name} 가운데값 {median(known):.2f}초 최대 {max(known):.2f}초" if known else ""

    lost = [ms for trial in trials for ms in trial.lost]
    print(
        f"  {title}: {len(trials)}번, 앱이 적은 놓친 곳 {len(lost)}({sum(lost) / 1000:.1f}초)"
        + spread("모자란 길이", [t.short for t in trials])
        + spread("마이크가 열릴 때까지", [t.opened for t in trials])
        + spread("엔진이 없어질 때까지", [t.stopped for t in trials])
        + spread("녹음 뒤 엔진이 다시 뜰 때까지", [t.resumed for t in trials]),
        flush=True,
    )


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("-s", dest="serial", required=True)
    parser.add_argument("--times", type=int, default=7)
    parser.add_argument("--seconds", type=float, default=12)
    parser.add_argument("--starve", type=int, metavar="PID")
    parser.add_argument("--rivals", type=int, default=40)
    parser.add_argument("--no-compare", action="store_true")
    parser.add_argument("audio", nargs="+", type=Path)
    args = parser.parse_args()
    if args.starve:
        subprocess.run(["renice", "20", "-p", str(args.starve)], check=True, capture_output=True)
    else:
        args.rivals = 0

    device = Device(args.serial)
    checks = Checks()
    with tempfile.TemporaryDirectory() as scratch:
        folder = Path(scratch)
        recording = folder / "recording48k.wav"
        print(f"== {write_recording(args.audio, recording):.0f}초 녹음", flush=True)
        install_models(device)
        for permission in ("RECORD_AUDIO", "POST_NOTIFICATIONS"):  # 새로 깐 앱이면 권한을 묻는 창이 단추를 가린다
            device.shell(f"pm grant {PACKAGE} android.permission.{permission}")
        if not args.no_compare:
            whole, _ = process_whole(device, recording, folder, KOREAN)
            print("  한 번에 처리했다", flush=True)

        start_over(device)
        device.wake()
        device.open()
        buttons = find_buttons(device)
        alone = [record(device, buttons, args.seconds, args.rivals) for _ in range(3)]

        print("== 처리하는 도중에 녹음하기", flush=True)
        progress = start(device, recording, KOREAN)
        device.wake()
        go_home(device)
        trials = interrupt(device, checks, buttons, args, progress)
        print("== 모아 보기", flush=True)
        summary("처리하지 않을 때", alone)
        for stage, title in STAGES.items():
            summary(title, trials[stage])
        if not args.no_compare:
            progress.wait(is_done, "끝")
            print("== 한 번에 처리한 것과 견주기", flush=True)
            compare_runs(checks, whole, dump(device, folder / "interrupted"))
    print("통과" if checks.failed == 0 else f"어긋난 것 {checks.failed}가지")
    sys.exit(checks.failed != 0)


if __name__ == "__main__":
    main()
