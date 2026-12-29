#!/usr/bin/env python3
"""다 만든 APK 에 든 NPU 라이브러리가 고정한 것과 바이트까지 같은지 본다. Gradle 이 다듬거나 다른 판을 실으면 여기서 드러난다.

압축해 실었는지도 본다. 압축한 것만 깔 때 파일로 풀리고, DSP 는 APK 안의 라이브러리를 읽지 못한다.

  python3 scripts/npu/check_apk.py <APK>
"""

import hashlib
import json
import sys
import zipfile
from pathlib import Path


def main() -> None:
    lock = json.loads(Path(__file__).with_name("libraries.lock.json").read_text())
    expected = {f"lib/arm64-v8a/{Path(path).name}": sha256 for path, sha256 in lock.items()}
    with zipfile.ZipFile(sys.argv[1]) as apk:
        loose = [i.filename for i in apk.infolist() if i.filename.endswith(".so") and i.compress_type == zipfile.ZIP_STORED]
        packed = {n: hashlib.sha256(apk.read(n)).hexdigest() for n in apk.namelist() if "libQnn" in n or "libonnxruntime" in n}
    wrong = sorted(name for name in expected.keys() | packed.keys() if expected.get(name) != packed.get(name))
    for name in wrong:
        print(f"다름: {name}\n  고정 {expected.get(name, '없음')}\n  APK  {packed.get(name, '없음')}")
    for name in loose:
        print(f"풀리지 않음: {name}")
    if wrong or loose:
        raise SystemExit(1)
    print(f"NPU 라이브러리 {len(packed)}개가 고정한 것과 같다")


if __name__ == "__main__":
    main()
