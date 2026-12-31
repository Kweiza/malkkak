#!/usr/bin/env bash
# 앱 아이콘을 app/art/launcher.json 에서 다시 그린다. 그리는 일은 icon-factory 가 한다.
set -euo pipefail

readonly ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
readonly FACTORY="${ICON_FACTORY:?아이콘을 그리는 도구의 자리를 ICON_FACTORY 로 알려 주세요}"
readonly RES="$ROOT/app/src/main/res/mipmap-xxxhdpi"

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

(cd "$FACTORY" && ./af make launcher --game "$ROOT" --recipe app/art/launcher.json --out "$work")

# 108dp 레이어의 xxxhdpi 크기가 432px 이다. minSdk 34 라 옛 네모 아이콘은 필요 없다.
for layer in foreground background monochrome; do
  cp "$work/adaptive_${layer}_432.png" "$RES/ic_launcher_${layer}.png"
done
cp "$work/_preview/preview.png" "${PREVIEW:-/dev/null}"
