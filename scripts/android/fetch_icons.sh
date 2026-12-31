#!/usr/bin/env bash
# 화면에 쓰는 Material Symbols(Rounded, Apache-2.0)를 정해 둔 커밋에서 받아 core/ui 에 넣는다.
# 아이콘을 더하려면 목록에 「자원이름 원본이름」 한 줄을 넣고 다시 돌린다.
set -euo pipefail

readonly REVISION="10ecc14790612ca8fd164e3f4ffe9c16fc50d5b7"
readonly BASE="https://raw.githubusercontent.com/google/material-design-icons/${REVISION}/symbols/android"
readonly OUT="$(cd "$(dirname "$0")/../.." && pwd)/core/ui/src/main/res/drawable"

fetch() {
  local name="$1" symbol="$2" variant="$3"
  # 색은 화면이 정한다. 원본의 tint 는 appcompat 속성을 찾으므로 뺀다.
  curl -fsS "${BASE}/${symbol}/materialsymbolsrounded/${symbol}${variant}_24px.xml" |
    sed 's/ *android:tint="[^"]*"//' >"${OUT}/ic_${name}.xml"
}

mkdir -p "$OUT"
while read -r name symbol variant; do
  [ -z "$name" ] || fetch "$name" "$symbol" "${variant:-}" &
done <<'LIST'
arrow_back arrow_back
bluetooth bluetooth
bookmark_add bookmark_add
check check
close close
copy content_copy
delete delete
delete_forever delete_forever
download download
edit edit
edit_note edit_note
expand_more keyboard_arrow_down
folder folder
folder_add create_new_folder
folder_move drive_file_move
forward_10 forward_10
forward_5 forward_5
history history
headset_mic headset_mic
mic mic
mic_fill mic _fill1
more more_vert
pause pause _fill1
person person
play play_arrow _fill1
repeat repeat
replay_10 replay_10
replay_5 replay_5
restore restore_from_trash
search search
select checklist
settings settings
sort swap_vert
star star
star_fill star _fill1
stop stop _fill1
text article
undo undo
upload upload
usb usb
warning warning
words dictionary
LIST
wait
echo "아이콘 $(find "$OUT" -name 'ic_*.xml' | wc -l | tr -d ' ')개: $OUT"
