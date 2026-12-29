#!/usr/bin/env python3
"""Android 기기에서 mg-asr 를 돌리며 메모리 · GPU 사용률 · 온도를 함께 잰다.

  ADB_SERIAL=<기기> python3 scripts/asr/run_on_device.py vulkan 모델.gguf WAV목록 결과폴더 [-- --threads 4]

먼저 scripts/asr/build_android.sh 로 빌드한다. 모델은 기기에 없을 때만 보낸다(--direct 면 기기가 직접 받는다).

측정은 기기 안에서 연결과 무관하게 돌고 결과를 기기에 파일로 남긴다(measure.sh). 연결이 끊기면 종료 코드
75 로 끝난다. 다시 붙은 뒤 같은 명령을 돌리면 도는 중이면 기다리고, 죽었으면 남은 파일만 이어서 하고,
끝났으면 결과를 가져온다. 결과 폴더의 이름이 기기 쪽 실행 폴더의 이름이다.

DEVICE_LOCK=<폴더> 를 주면 그 폴더를 만들어 기기를 혼자 쓴다고 알리고, 결과를 다 가져온 뒤 지운다.

셸에서 띄운 프로세스는 앱과 달리 lmkd 의 관리 밖이다. 여기서 안 죽었다고 앱도 안 죽는다는 뜻이 아니다.
"""

from __future__ import annotations

import argparse
import os
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from statistics import mean

import push_model
from device import DISCONNECTED, FOLDER, Device, Disconnected
from samples import read_samples

ROOT = Path(__file__).resolve().parents[2]
RESULTS = ["out.jsonl", "stopped.jsonl", "err.txt", "samples.tsv", "conditions.txt", "exit_code"]
OWNER = "mg-asr-engine"
PATIENCE_SECONDS = 120  # 이만큼 닿지 않으면 기다리기를 그만둔다. 기기의 측정은 계속된다
MAX_STARTS = 5


def ndk_strip() -> str:
    sdk = Path(os.environ.get("ANDROID_HOME", Path.home() / "Library/Android/sdk"))
    ndk = Path(os.environ.get("ANDROID_NDK_HOME", sdk / "ndk/27.1.12297006"))
    return str(next(ndk.glob("toolchains/llvm/prebuilt/*/bin/llvm-strip")))


def push_binaries(device: Device, build: str) -> str:
    folder = f"{FOLDER}/{build}"
    device.shell(f"mkdir -p {folder}")
    with tempfile.TemporaryDirectory() as stage:
        for name in ("mg-asr", "libmalgyeol_asr.so"):
            stripped = Path(stage) / name
            built = ROOT / f"native/asr/build/android-{build}" / name
            subprocess.run([ndk_strip(), "-o", str(stripped), str(built)], check=True)
            device.push(stripped, f"{folder}/{name}")
    device.shell(f"chmod 755 {folder}/mg-asr")
    return folder


def push_list(device: Device, wavs: list[Path], run: str) -> None:
    device.shell(f"mkdir -p {FOLDER}/wav {run}")
    for wav in wavs:
        device.push(wav, f"{FOLDER}/wav/{wav.name}")
    with tempfile.NamedTemporaryFile("w") as file:
        file.writelines(f"{FOLDER}/wav/{wav.name}\n" for wav in wavs)
        file.flush()
        device.push(Path(file.name), f"{run}/list")


def run_to_the_end(device: Device, run: str, command: str) -> int:
    """끝날 때까지 기다린다. 측정이 기기에서 죽었으면 남은 것부터 다시 띄운다."""
    started, silent_since = 0, None
    while True:
        try:
            state = device.shell(
                f"if grep -q measure.sh /proc/$(cat {run}/pid 2>/dev/null || echo 0)/cmdline 2>/dev/null; then echo 도는중; "
                f"elif [ -f {run}/exit_code ]; then cat {run}/exit_code; else echo 없음; fi"
            )
            silent_since = None
            if state == "없음" or (state != "도는중" and state != "0" and started == 0):
                if started == MAX_STARTS:
                    sys.exit(f"기기에서 {MAX_STARTS}번 죽었다. {run} 에 남은 것을 본다")
                started += 1
                print(f"기기에서 시작한다({started}번째)", file=sys.stderr)
                device.start(command)
            elif state != "도는중":
                return int(state)
        except Disconnected:
            silent_since = silent_since or time.monotonic()
            if time.monotonic() - silent_since > PATIENCE_SECONDS:
                raise
        time.sleep(3)


def summarize(out: Path) -> None:
    print((out / "conditions.txt").read_text().strip(), flush=True)
    errors = [line for line in (out / "err.txt").read_text().replace("\r", "\n").splitlines() if "조각" not in line]
    print("\n".join(errors[-6:]))
    samples = read_samples(out / "samples.tsv")
    if samples:
        first, last = samples[0], samples[-1]
        skin = [s.skin_celsius for s in samples if s.skin_celsius is not None]
        print(
            f"{last.uptime - first.uptime:.0f}초, 표본 {len(samples)}개. 최고 RSS {max(s.rss for s in samples):.0f} MB"
            f"(GPU 메모리 {max(s.gpu for s in samples):.0f} MB 를 품는다), swap {max(s.swap for s in samples):.0f} MB\n"
            f"여유 메모리 {first.available:.0f} -> 최저 {min(s.available for s in samples):.0f} MB, "
            f"GPU 사용률 평균 {mean(s.gpu_busy for s in samples):.0f}%, GPU 최고 {max(s.gpu_celsius for s in samples):.1f}도, "
            f"표면 {f'{skin[0]:.1f} -> 최고 {max(skin):.1f}도' if skin else '안 잼'}, "
            f"Thermal Status 최고 {max(s.thermal_status for s in samples):.0f}",
            flush=True,
        )
    if (out / "out.jsonl").stat().st_size:
        bench = ROOT / "bench/asr"
        speed = ["uv", "run", "-q", "--project", str(bench), "python", str(bench / "speed.py")]
        subprocess.run([*speed, f"{out.name}={out / 'out.jsonl'}"], check=False)


def lock_device() -> Path | None:
    if "DEVICE_LOCK" not in os.environ:
        return None
    lock = Path(os.environ["DEVICE_LOCK"])
    owner = lock / "owner"
    try:
        lock.mkdir()
    except FileExistsError:
        if not owner.exists() or owner.read_text().strip() != OWNER:
            sys.exit(f"다른 작업이 기기를 쓰고 있다: {lock}")
    owner.write_text(OWNER + "\n")
    (lock / "measuring").write_text("속도를 재는 중\n")
    return lock


def unlock_device(lock: Path | None) -> None:
    if lock is not None:
        (lock / "measuring").unlink()
        (lock / "owner").unlink()
        lock.rmdir()


def measure(args: argparse.Namespace) -> int:
    code = args.out / "exit_code"
    if code.exists() and code.read_text().strip() == "0":
        summarize(args.out)
        return 0
    device = Device.from_env()
    wavs = [Path(line) for line in args.list.read_text().splitlines() if line]
    run = f"{FOLDER}/runs/{args.out.name}"
    library = push_binaries(device, args.build or args.backend)
    model = push_model.place(device, args.model, FOLDER, args.direct)
    push_list(device, wavs, run)
    device.push(ROOT / "scripts/asr/measure.sh", f"{FOLDER}/measure.sh")

    lock = lock_device()
    options = " ".join(args.options)
    exit_code = run_to_the_end(device, run, f"sh {FOLDER}/measure.sh {run} {library} {args.backend} {model} {options}")
    args.out.mkdir(parents=True, exist_ok=True)
    for name in RESULTS:
        device.pull(f"{run}/{name}", args.out / name)
    if exit_code == 0:  # 다 가져온 뒤에만 치운다. 실패했으면 이어 할 수 있게 둔다
        device.shell(f"rm -r {run}")
    unlock_device(lock)
    summarize(args.out)
    return exit_code


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("backend", choices=["cpu", "vulkan"])
    parser.add_argument("model", type=Path)
    parser.add_argument("list", type=Path)
    parser.add_argument("out", type=Path)
    parser.add_argument("options", nargs="*", help="-- 뒤에 mg-asr 옵션")
    parser.add_argument("--direct", action="store_true")
    parser.add_argument("--build", help="build_android.sh 의 종류. 없으면 backend 와 같다(예: vulkan-unsafe)")
    try:
        code = measure(parser.parse_args())
    except Disconnected as error:
        print(f"연결이 끊겼다. 기기의 측정은 계속된다. 다시 붙은 뒤 같은 명령을 돌린다: {error}", file=sys.stderr)
        sys.exit(DISCONNECTED)
    sys.exit(code)


if __name__ == "__main__":
    main()
