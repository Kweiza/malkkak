#!/usr/bin/env python3
"""전사 엔진이 쓰는 모델 · 평가 자료 · 외부 소스를 고정한 revision 으로 받는다.

  python3 scripts/asr/fetch_assets.py              # 전부
  python3 scripts/asr/fetch_assets.py official-model gguf-q8
  python3 scripts/asr/fetch_assets.py --verify     # 받지 않고 SHA-256 만 확인

목록과 해시는 assets.lock.json 에 있다. 압축은 풀지 않는다(쓰는 스크립트가 푼다). 저장소가 모두 공개라 로그인 토큰을 쓰지 않는다.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import subprocess
import sys
from pathlib import Path

LOCK = Path(__file__).with_name("assets.lock.json")
ROOT = Path(os.environ.get("MALGYEOL_HOME", Path.home() / "Developments/malgyeol"))


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        while block := handle.read(1 << 22):
            digest.update(block)
    return digest.hexdigest()


def fetch_file(url: str, dest: Path, expected: str, verify_only: bool) -> bool:
    if dest.exists() and sha256(dest) == expected:
        print(f"확인  {dest}")
        return True
    if verify_only:
        print(f"불일치 또는 없음  {dest}", file=sys.stderr)
        return False
    dest.parent.mkdir(parents=True, exist_ok=True)
    partial = dest.with_name(dest.name + ".part")
    subprocess.run(
        ["curl", "-fsSL", "--retry", "5", "-C", "-", "-o", str(partial), url], check=True
    )
    actual = sha256(partial)
    if actual != expected:
        partial.unlink()
        print(f"SHA-256 이 다르다  {dest}\n  기대 {expected}\n  실제 {actual}", file=sys.stderr)
        return False
    partial.replace(dest)
    print(f"받음  {dest}")
    return True


def fetch_git(url: str, dest: Path, commit: str, verify_only: bool) -> bool:
    if not dest.exists():
        if verify_only:
            print(f"없음  {dest}", file=sys.stderr)
            return False
        subprocess.run(["git", "clone", "-q", url, str(dest)], check=True)
        subprocess.run(["git", "-C", str(dest), "checkout", "-q", commit], check=True)
    head = subprocess.check_output(["git", "-C", str(dest), "rev-parse", "HEAD"], text=True).strip()
    if head != commit:
        print(f"commit 이 다르다  {dest}\n  기대 {commit}\n  실제 {head}", file=sys.stderr)
        return False
    print(f"확인  {dest} @ {commit[:12]}")
    return True


def main() -> int:
    groups = json.loads(LOCK.read_text())
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawTextHelpFormatter)
    parser.add_argument("groups", nargs="*", help=f"비우면 전부: {', '.join(groups)}")
    parser.add_argument("--verify", action="store_true", help="받지 않고 확인만 한다")
    args = parser.parse_args()

    ok = True
    for name in args.groups or groups:
        if name not in groups:
            parser.error(f"모르는 묶음: {name}")
        group = groups[name]
        dest = ROOT / group["dest"]
        if "commit" in group:
            ok &= fetch_git(group["url"], dest, group["commit"], args.verify)
            continue
        for rel, expected in group["files"].items():
            # 판 번호가 없는 곳은 해시만으로 고정한다
            base = f"{group['url']}/resolve/{group['revision']}" if "revision" in group else group["url"]
            url = f"{base}/{rel}"
            target = dest / (Path(rel).name if group.get("flatten") else rel)
            ok &= fetch_file(url, target, expected, args.verify)
    return 0 if ok else 1


if __name__ == "__main__":
    sys.exit(main())
