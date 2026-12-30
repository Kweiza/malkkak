#!/usr/bin/env python3
"""다 만든 APK 에 든 라이브러리를 본다.

- NPU 라이브러리가 고정한 것과 바이트까지 같은가. Gradle 이 다듬거나 다른 판을 실으면 여기서 드러난다.
- 압축해 실었는가. 압축한 것만 깔 때 파일로 풀리고, DSP 는 APK 안의 라이브러리를 읽지 못한다.
- NDK 가 기본으로 넣는 보호(스택 보호, _FORTIFY_SOURCE)가 빠지지 않았는가. 빌드 옵션을 덮어쓰면 말없이 빠진다.

  python3 scripts/npu/check_apk.py <APK>
"""

import hashlib
import json
import re
import sys
import zipfile
from pathlib import Path, PurePosixPath

# 스택 보호가 없는 채로 받아 쓰는 것. 우리가 만드는 것은 여기에 넣지 않는다.
UNPROTECTED = {
    "libQnnHtpV75Skel.so": "휴대폰의 DSP 에서 돈다. NDK 로 만드는 것이 아니다",
    "libsqliteJni.so": "AndroidX SQLite 2.7.1 의 배포본이 이렇게 나온다. 2.8.0-rc01 에는 들어 있다",
}
# 우리가 만들고 _FORTIFY_SOURCE 의 흔적(__memcpy_chk 따위)이 있어야 하는 것. 우리의 나머지는 그것으로 바뀔 함수를 부르지 않는다.
FORTIFIED = {"libmalgyeol_engine.so", "libmalgyeol_npu.so", "libmalgyeol_words.so", "libonnxruntime.so"}


def protection_problem(name: str, library: bytes) -> str | None:
    """다듬은 라이브러리에는 밖에서 가져오는 함수의 이름이 남아 있어 그것으로 안다."""
    has_stack_guard = b"\0__stack_chk_fail\0" in library
    if has_stack_guard and name in UNPROTECTED:
        return "이제 스택 보호가 들어 있다. UNPROTECTED 에서 뺀다"
    if not has_stack_guard and name not in UNPROTECTED:
        return "스택 보호가 없다. 빌드 옵션이 빠졌거나, 지킬 함수가 하나도 없을 만큼 작다"
    if name in FORTIFIED and not re.search(rb"\0__\w+_chk\0", library):
        return "_FORTIFY_SOURCE 가 빠졌다"
    return None


def main() -> None:
    lock = json.loads(Path(__file__).with_name("libraries.lock.json").read_text())
    expected = {f"lib/arm64-v8a/{PurePosixPath(path).name}": sha256 for path, sha256 in lock.items()}
    with zipfile.ZipFile(sys.argv[1]) as apk:
        loose = [i.filename for i in apk.infolist() if i.filename.endswith(".so") and i.compress_type == zipfile.ZIP_STORED]
        libraries = {path: apk.read(path) for path in apk.namelist() if path.endswith(".so")}
    names = {path: PurePosixPath(path).name for path in libraries}
    packed = {path: hashlib.sha256(data).hexdigest() for path, data in libraries.items() if names[path].startswith(("libQnn", "libonnxruntime"))}
    problems = [
        f"고정한 것과 다름: {path}\n  고정 {expected.get(path, '없음')}\n  APK  {packed.get(path, '없음')}"
        for path in sorted(expected.keys() | packed.keys())
        if expected.get(path) != packed.get(path)
    ]
    problems += [f"풀리지 않음: {path}" for path in loose]
    problems += [f"{path}: {problem}" for path, data in libraries.items() if (problem := protection_problem(names[path], data))]
    problems += [f"없음: {name}" for name in sorted(FORTIFIED - set(names.values()))]
    if problems:
        raise SystemExit("\n".join(problems))
    received = sorted(UNPROTECTED.keys() & set(names.values()))
    print(f"NPU 라이브러리 {len(packed)}개가 고정한 것과 같다")
    print(f"라이브러리 {len(libraries)}개 가운데 {len(libraries) - len(received)}개에 스택 보호가 있다")
    for name in received:
        print(f"  없는 것: {name}. {UNPROTECTED[name]}")


if __name__ == "__main__":
    main()
