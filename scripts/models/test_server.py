#!/usr/bin/env python3
"""이 컴퓨터의 모델 파일을 모델 저장소처럼 내주고, 가장 새 배포본이 무엇인지 GitHub 처럼 답하는 시험 서버. 고장을 일부러 낼 수 있다.

  python3 scripts/models/test_server.py [--port 8099]

기기에서는 `adb reverse tcp:8099 tcp:8099` 뒤에 http://127.0.0.1:8099/ 로 닿는다. 이 컴퓨터 안에서만 듣는다.
debug 앱은 files/model_origin 에 이 주소가 있으면 여기서 받는다(scripts/android/verify_device.sh --models).
files/release_origin 에 http://127.0.0.1:8099/releases/latest 가 있으면 새 버전을 여기에 묻는다(--update).

고장은 도는 중에 바꾼다. 부를 때마다 앞의 설정을 모두 지우고 새로 건다.
  curl '127.0.0.1:8099/control?rate=20'      초당 20 MB 로 천천히
  curl '127.0.0.1:8099/control?drop=3'       응답마다 3 MB 를 보내고 끊는다
  curl '127.0.0.1:8099/control?flip=50'      50 MB 자리의 비트 하나를 다음 한 번만 뒤집어 보낸다
  curl '127.0.0.1:8099/control?resize=1'     전체 크기를 1 바이트 작게 알린다
  curl '127.0.0.1:8099/control?refuse=404'   모든 요청에 404 로 답한다
  curl '127.0.0.1:8099/control?release=v9.0.0'  가장 새 배포본의 이름. 정하지 않으면 배포본이 없다
  curl '127.0.0.1:8099/control'              고장 없음
  curl '127.0.0.1:8099/requests'             마지막 control 뒤에 온 요청: 「파일 시작자리 보낸바이트」
"""

import argparse
import json
import os
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qsl, urlparse

HOME = Path(os.environ.get("MALGYEOL_HOME", Path.home() / "Developments/malgyeol"))
MB = 1_000_000
STEP = 256 * 1024


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    files: dict[str, Path] = {}
    faults: dict[str, int] = {}
    release: str | None = None
    requests: list[list] = []

    def log_message(self, *_):
        pass

    def answer(self, text: str, code: int = 200) -> None:
        body = text.encode()
        self.send_response(code)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_GET(self) -> None:
        url = urlparse(self.path)
        if url.path == "/control":
            asked = dict(parse_qsl(url.query))
            Handler.release = asked.pop("release", None)
            Handler.faults = {key: int(value) for key, value in asked.items()}
            Handler.requests = []
            return self.answer("ok\n")
        if url.path == "/requests":
            return self.answer("".join(f"{name} {start} {sent}\n" for name, start, sent in Handler.requests))
        if url.path == "/releases/latest":
            return self.send_release()
        path = self.files.get(url.path.rsplit("/", 1)[-1])
        if path is None or "refuse" in Handler.faults:
            return self.answer("", Handler.faults.get("refuse", 404))
        self.send_model(path)

    def send_release(self) -> None:
        # 주소는 일부러 엉뚱한 곳으로 준다. 앱은 이름만 읽고 제가 아는 주소를 열어야 한다.
        code = Handler.faults.get("refuse", 200 if Handler.release else 404)
        body = json.dumps({"html_url": "https://example.com/", "tag_name": Handler.release, "body": "고친 것"})
        Handler.requests.append(["release", 0, len(body.encode())])
        self.answer(body, code)

    def send_model(self, path: Path) -> None:
        faults = Handler.faults
        size = path.stat().st_size - faults.get("resize", 0)
        first, last = self.headers.get("Range", "bytes=0-").removeprefix("bytes=").split("-")
        start, end = int(first), min(size, int(last) + 1 if last else size)
        entry = [path.name, start, 0]
        Handler.requests.append(entry)
        self.send_response(206)
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Range", f"bytes {start}-{end - 1}/{size}")
        self.send_header("Content-Length", str(end - start))
        self.end_headers()
        limit = min(end, start + faults["drop"] * MB) if "drop" in faults else end
        began = time.monotonic()
        try:
            with path.open("rb") as file:
                file.seek(start)
                at = start
                while at < limit:
                    data = file.read(min(STEP, limit - at))
                    flip = faults.get("flip", -1) * MB
                    if at <= flip < at + len(data):
                        data = bytearray(data)
                        data[flip - at] ^= 1
                        del faults["flip"]
                    self.wfile.write(data)
                    at += len(data)
                    entry[2] = at - start
                    if "rate" in faults:
                        time.sleep(max(0, began + (at - start) / (faults["rate"] * MB) - time.monotonic()))
        except (BrokenPipeError, ConnectionResetError):
            pass  # 앱이 멈췄다
        if entry[2] < end - start:
            self.close_connection = True


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--port", type=int, default=8099)
    args = parser.parse_args()
    folders = [HOME / "models/cohere-transcribe-2.0/gguf", HOME / "models/nemotron-3-diarization"]
    Handler.files = {path.name: path for folder in folders if folder.is_dir() for path in folder.iterdir() if path.is_file()}
    ThreadingHTTPServer(("127.0.0.1", args.port), Handler).serve_forever()


if __name__ == "__main__":
    main()
