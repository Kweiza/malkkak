#!/usr/bin/env python3
"""NPU 시험에 쓰는 QNN · ONNX Runtime 묶음을 고정한 판으로 받아 푼다.

  python3 scripts/npu/fetch_assets.py            # 받고 푼다
  python3 scripts/npu/fetch_assets.py --verify   # 받지 않고 SHA-256 만 확인

third_party/qnn 아래에 둔다. QNN 라이브러리는 단독으로 다시 배포할 수 없으므로 저장소나 모델 묶음에 넣지 않는다.
모두 계정이나 약관 동의 화면 없이 받는 공개 배포처(Maven Central, PyPI)다.
"""

import argparse
import json
import sys
import urllib.request
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "asr"))
from fetch_assets import ROOT, fetch_file  # noqa: E402

FOLDER = ROOT / "third_party/qnn"


def direct_url(url: str, name: str) -> str:
    """PyPI 의 파일 주소는 판마다 다른 해시 경로라 목록에서 찾는다."""
    if not url.startswith("https://pypi.org/pypi/"):
        return url
    with urllib.request.urlopen(url) as listing:
        return next(file["url"] for file in json.load(listing)["urls"] if file["filename"] == name)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--verify", action="store_true")
    args = parser.parse_args()
    ok = True
    for name, asset in json.loads(Path(__file__).with_name("assets.lock.json").read_text()).items():
        dest = FOLDER / "dist" / name
        url = asset["url"] if args.verify or dest.exists() else direct_url(asset["url"], name)
        fetched = fetch_file(url, dest, asset["sha256"], args.verify)
        if fetched and "unpack" in asset and not args.verify:
            with zipfile.ZipFile(dest) as archive:
                archive.extractall(FOLDER / asset["unpack"])
        ok &= fetched
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
