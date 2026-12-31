#!/usr/bin/env python3
"""다 만든 APK 를 남에게 주기 전에 본다.

- NPU 라이브러리가 고정한 것과 바이트까지 같은가. Gradle 이 다듬거나 다른 판을 실으면 여기서 드러난다.
- 압축해 실었는가. 압축한 것만 깔 때 파일로 풀리고, DSP 는 APK 안의 라이브러리를 읽지 못한다.
- NDK 가 기본으로 넣는 보호(스택 보호, _FORTIFY_SOURCE)가 빠지지 않았는가. 빌드 옵션을 덮어쓰면 말없이 빠진다.
- 빌드한 컴퓨터의 홈 폴더 경로나 이 맥의 금지 목록에 있는 말이 남지 않았는가. 라이브러리만이 아니라 모든 파일을 본다.

  python3 scripts/npu/check_apk.py <APK>
"""

import hashlib
import json
import re
import sys
import zipfile
from pathlib import Path, PurePosixPath

ON_DSP = "휴대폰의 DSP 에서 돈다. NDK 로 만드는 것이 아니다"
# 스택 보호가 없는 채로 받아 쓰는 것. 우리가 만드는 것은 여기에 넣지 않는다.
UNPROTECTED = {
    "libQnnHtpV75Skel.so": ON_DSP,
    "libQnnHtpV79Skel.so": ON_DSP,
    "libQnnHtpV81Skel.so": ON_DSP,
    "libsqliteJni.so": "AndroidX SQLite 2.7.1 의 배포본이 이렇게 나온다. 2.8.0-rc01 에는 들어 있다",
}
# 우리가 만들고 _FORTIFY_SOURCE 의 흔적(__memcpy_chk 따위)이 있어야 하는 것. 우리의 나머지는 그것으로 바뀔 함수를 부르지 않는다.
FORTIFIED = {"libmalgyeol_engine.so", "libmalgyeol_npu.so", "libmalgyeol_words.so", "libonnxruntime.so"}

# 밖에 나가면 안 되는 말(사람, 기기, 비공개 이름)의 정규식. 이 맥에만 있다. 걸려도 그 말은 찍지 않고 줄 번호로만 부른다.
DENY_PATTERNS = Path.home() / "Developments/.private-dev/deny-patterns"


def private_words() -> dict[str, str]:
    """부르는 이름 -> 정규식. 금지 목록은 `종류: 정규식` 줄들이고 대소문자를 가리지 않는다."""
    # 우리 패키지에도 /feature/home/ 이 있다. 앞이 글자면 경로의 처음이 아니다
    words = {"홈 폴더 경로": re.escape(str(Path.home())) + r"|(?<![A-Za-z0-9_])/(?:Users|home)/[^/\s\0]+/"}
    lines = DENY_PATTERNS.read_text().splitlines() if DENY_PATTERNS.is_file() else []
    for number, line in enumerate(map(str.strip, lines), 1):
        if not line or line.startswith("#"):
            continue
        kind, _, pattern = line.partition(":")
        pattern = pattern.strip() or kind
        words[f"금지 목록 {number}째 줄"] = f"(?i:{pattern})"
        try:
            re.compile(words[f"금지 목록 {number}째 줄"])
        except re.error:
            raise SystemExit(f"금지 목록 {number}째 줄의 정규식이 틀렸다") from None
    return words


def readable(data: bytes) -> str:
    """영어와 한글로 읽히는 토막들. 컴파일한 XML 의 글은 UTF-16 이다. 안에서 다시 압축한 것은 보지 못한다."""
    hangul, hangul16 = rb"[\xea-\xed][\x80-\xbf]{2}", rb"[\x00-\xff][\xac-\xd7]"
    utf8 = set(re.findall(rb"(?:[\x20-\x7e]|%b){4,}|(?:%b){2,}" % (hangul, hangul), data))
    utf16 = set(re.findall(rb"(?:[\x20-\x7e]\0|%b){4,}|(?:%b){3}" % (hangul16, hangul16), data))
    runs = [run.decode("utf-8", "replace") for run in utf8] + [run.decode("utf-16-le") for run in utf16]
    # dex 와 자원은 글 앞에 길이를 한두 바이트 적는다. 그것이 글자로 읽히면 첫 낱말에 붙으므로 뗀 것도 본다
    runs += [run[skip:] for run in runs for skip in (1, 2) if ord(run[0]) == len(run) - skip]
    # 영어 이름에 조사가 붙으면 \b 가 낱말이 끝난 것을 모른다. 띄운 것도 본다
    runs += [re.sub("(?<=[A-Za-z0-9_])(?=[가-힣])", " ", run) for run in runs if re.search("[A-Za-z0-9_][가-힣]", run)]
    return "\0\n".join(runs)  # 토막 사이는 . 도 \s 도 넘지 못한다


def private_problems(contents: dict[str, bytes], words: dict[str, str], any_word: re.Pattern) -> list[str]:
    problems = []
    for path, data in contents.items():
        text = f"{path}\0\n{readable(data)}"
        if any_word.search(text):
            problems.append(f"{path}: " + ", ".join(name for name, pattern in words.items() if re.search(pattern, text)))
    return problems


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
        contents = {path: apk.read(path) for path in apk.namelist()}
    libraries = {path: data for path, data in contents.items() if path.endswith(".so")}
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
    words = private_words()
    any_word = re.compile("|".join(f"(?:{pattern})" for pattern in words.values()))
    problems += private_problems(contents, words, any_word)
    if problems:
        raise SystemExit(any_word.sub("***", "\n".join(problems)))  # 파일 이름에 든 말도 가린다
    received = sorted(UNPROTECTED.keys() & set(names.values()))
    print(f"NPU 라이브러리 {len(packed)}개가 고정한 것과 같다")
    print(f"라이브러리 {len(libraries)}개 가운데 {len(libraries) - len(received)}개에 스택 보호가 있다")
    for name in received:
        print(f"  없는 것: {name}. {UNPROTECTED[name]}")
    if len(words) > 1:
        print(f"파일 {len(contents)}개에 홈 폴더 경로와 금지 목록 {len(words) - 1}줄의 말이 없다")
    else:
        print(f"파일 {len(contents)}개에 홈 폴더 경로가 없다. 금지 목록은 이 컴퓨터에 없어 보지 않았다")


if __name__ == "__main__":
    main()
