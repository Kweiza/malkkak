# /// script
# requires-python = ">=3.12"
# dependencies = ["numpy==2.4.2", "soxr==1.2.0"]
# ///
"""전사 모델을 처음 받는 도중에 한 녹음이, 모델이 준비되면 아무것도 누르지 않아도 전사되는지 본다.

    python3 scripts/models/test_server.py --port 8099 &
    adb -s <serial> reverse tcp:8099 tcp:8099
    uv run scripts/android/verify_first_auto.py -s <serial> [--rate 150] [visible behind killed checking off]

경우마다 앱의 자료와 모델을 비우고, 저절로 전사하기를 켜기 전에 하나를 녹음해 둔다. 「항상」으로 켠 뒤 모델을 받기 시작하고, 받는 도중에 하나를
더 녹음한다. 끝낸 녹음이 모델을 기다린다고 적혀 있어야 한다. 그다음은 경우마다 다르다.

  visible   앱을 그대로 둔다.
  behind    곧바로 홈으로 나간다.
  killed    앱 프로세스를 죽였다가 다시 연다.
  checking  다 받은 뒤까지 녹음하고 곧바로 홈으로 나간다. 모델 확인이 녹음 뒤로 밀려, 끝낸 순간에는 받은 모델이 아직 설치되지 않은 때다.
  off       저절로 전사하기를 끈다. 이것만 전사되지 않아야 한다.

어느 경우에도 켜기 전에 한 녹음은 전사되지 않아야 한다. 앱의 자료(app.malgyeol.debug)를 비운다. online debug 앱을 깐 에뮬레이터에서만 쓴다.
"""

from __future__ import annotations

import argparse
import sys
import time
import urllib.request

from verify_check_yields import PINNED, is_installed
from verify_pipeline import PACKAGE, Checks, Device, start_over
from verify_record_first import RECORD, go_home, tap

SERVER = "http://127.0.0.1:8099"
STOP = "끝내기"
WAITING = "전사 모델 기다리는 중"
PATIENCE = 180
DONE = "전사함"
NONE = "모델이 있어도 하지 않음"


def serve(rate: int) -> None:
    urllib.request.urlopen(f"{SERVER}/control?rate={rate}").read()


def received() -> float:
    """전사 모델을 얼마나 받았는가. 1 이면 다 받았다."""
    asked = [line.split() for line in urllib.request.urlopen(f"{SERVER}/requests").read().decode().splitlines()]
    return sum(int(sent) for name, _, sent in asked if name == PINNED["name"]) / PINNED["size"]


def is_received() -> bool:
    return received() >= 1


def record(device: Device, enough) -> str:
    """홈에서 녹음을 시작해 [enough] 가 참이 되면 끝낸다. 그 녹음의 화면에 남는다."""
    known = {row[0] for row in device.query("select id from recordings")}
    tap(device, device.locate(RECORD, 90))
    stop = device.locate(STOP, 90)
    while not enough():
        time.sleep(1)
    tap(device, stop)
    for _ in range(100):
        rows = [row for row in device.query("select id, state from recordings") if row[0] not in known]
        if rows and rows[0][1] == "SAVED":
            return rows[0][0]
        time.sleep(0.2)
    sys.exit("녹음이 저장되지 않았다")


def after(seconds: float):
    until = time.time() + seconds
    return lambda: time.time() > until


def runs(device: Device, recording: str) -> list[tuple[str, str]]:
    """단계마다 상태와 멈춘 까닭."""
    rows = device.query("select recording_id, state, pause_reason from processing_runs order by id")
    return [(state, reason) for owner, state, reason in rows if owner == recording]


def choose_auto(device: Device, choice: str) -> None:
    device.tap("설정")
    device.tap(choice)
    time.sleep(1)
    device.shell("input keyevent KEYCODE_BACK; sleep 1")


def prepare(device: Device, rate: int) -> str:
    """켜기 전에 한 녹음을 남기고, 「항상」으로 켠 뒤 모델을 받기 시작한다."""
    serve(rate)
    start_over(device)
    device.app(f"rm -rf files/models; printf %s {SERVER}/ > files/model_origin")
    device.wake()
    device.open()
    device.locate("Wi-Fi로 받기", 90)
    device.shell("input keyevent KEYCODE_BACK; sleep 1")
    old = record(device, after(3))
    go_home(device)
    choose_auto(device, "항상")
    device.stop()
    device.open()
    device.tap("Wi-Fi로 받기")
    began = time.time()
    while received() == 0:
        if time.time() - began > 60:
            sys.exit("모델을 받기 시작하지 않는다")
        time.sleep(1)
    device.shell("input keyevent KEYCODE_BACK; sleep 1")  # 받는 중이라고 알리는 창을 닫는다
    return old


def watch(device: Device, recording: str) -> str:
    """모델이 설치되고 [recording] 의 처리가 끝나거나 없어질 때까지, 달라질 때마다 적는다."""
    began = time.time()
    last = None
    while time.time() - began < PATIENCE:
        now = (is_installed(device), runs(device, recording), bool(device.pid(f"{PACKAGE}:engine")))
        if now != last:
            print(f"    {time.time() - began:5.0f}초  모델 {'설치됨' if now[0] else '아직'}, 처리 {now[1] or '없음'}, 엔진 {'있음' if now[2] else '없음'}", flush=True)
            last = now
        if now[1] and all(state in ("DONE", "SKIPPED") for state, _ in now[1]):
            return DONE
        if now[0] and not now[1]:
            return NONE
        time.sleep(1)
    return f"{PATIENCE}초 안에 끝나지 않음"


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("-s", dest="serial", required=True)
    parser.add_argument("--rate", type=int, default=150, help="초당 받는 MB")
    cases = ["visible", "behind", "killed", "checking", "off"]
    parser.add_argument("cases", nargs="*", default=cases, choices=cases)
    args = parser.parse_args()
    device = Device(args.serial)
    checks = Checks()
    for permission in ("RECORD_AUDIO", "POST_NOTIFICATIONS"):
        device.shell(f"pm grant {PACKAGE} android.permission.{permission}")
    for case in args.cases:
        print(f"{case}:", flush=True)
        old = prepare(device, args.rate)
        while case == "checking" and received() < 0.8:  # 녹음하는 동안에는 천천히 받는다. 거의 받은 뒤에 시작한다
            time.sleep(1)
        new = record(device, is_received if case == "checking" else after(6))
        first = next((now for _ in range(20) if (now := runs(device, new))), [])
        if case in ("behind", "checking"):
            device.shell("input keyevent KEYCODE_HOME")
        if case == "visible":
            device.locate(WAITING, 30)
        if case == "killed":
            device.shell(f"run-as {PACKAGE} kill -9 {device.pid(PACKAGE)}")
            time.sleep(2)
            device.open()
        if case == "off":
            go_home(device)
            choose_auto(device, "끔")
        ended = watch(device, new)
        checks.check(
            f"{case}: {ended}",
            ended == (NONE if case == "off" else DONE) and first and all(run == ("PAUSED", "MODEL") for run in first),
            f"끝낸 직후 {first}, 마지막 {runs(device, new)}", words=("좋음", "나쁨"),
        )
        checks.check(f"{case}: 켜기 전에 한 녹음은 그대로다", runs(device, old) == [], str(runs(device, old)), words=("좋음", "나쁨"))
    device.app("rm -f files/model_origin")
    print("통과" if checks.failed == 0 else f"어긋난 것 {checks.failed}가지")
    sys.exit(checks.failed != 0)


if __name__ == "__main__":
    main()
