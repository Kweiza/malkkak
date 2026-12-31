---
name: 말깍
description: 기기 안에서 녹음하고 글로 옮기는 앱. 조용한 화면에 주홍 하나.
colors:
  ink: "#1A1B1E"
  ink-muted: "#5C5F66"
  ground: "#F4F4F6"
  panel: "#FFFFFF"
  fill: "#EDEEF1"
  line: "#E4E5E9"
  outline: "#868A92"
  vermilion: "#CB3413"
  record: "#DB3914"
  vermilion-wash: "#FFE3DA"
  error: "#BF2319"
  ink-dark: "#F1F1F4"
  ink-muted-dark: "#A6A9B0"
  ground-dark: "#000000"
  panel-dark: "#18191C"
  raised-dark: "#222327"
  fill-dark: "#303238"
  chosen-dark: "#565A63"
  floating-dark: "#2A2C31"
  line-dark: "#303238"
  outline-dark: "#7C7F87"
  vermilion-dark: "#FF6A45"
  vermilion-wash-dark: "#4A1A0B"
  error-dark: "#FF9A8F"
typography:
  displaySmall: { fontFamily: system, fontSize: 32sp, lineHeight: 42sp, fontWeight: 700 }
  headlineSmall: { fontFamily: system, fontSize: 22sp, lineHeight: 30sp, fontWeight: 700 }
  titleLarge: { fontFamily: system, fontSize: 20sp, lineHeight: 28sp, fontWeight: 600 }
  titleMedium: { fontFamily: system, fontSize: 17sp, lineHeight: 24sp, fontWeight: 500 }
  titleSmall: { fontFamily: system, fontSize: 15sp, lineHeight: 22sp, fontWeight: 600 }
  bodyLarge: { fontFamily: system, fontSize: 16sp, lineHeight: 26sp, fontWeight: 400 }
  bodyMedium: { fontFamily: system, fontSize: 14sp, lineHeight: 20sp, fontWeight: 400 }
  bodySmall: { fontFamily: system, fontSize: 13sp, lineHeight: 18sp, fontWeight: 400 }
  labelLarge: { fontFamily: system, fontSize: 15sp, lineHeight: 20sp, fontWeight: 600 }
  labelMedium: { fontFamily: system, fontSize: 13sp, lineHeight: 18sp, fontWeight: 600 }
rounded:
  small: "12dp"
  field: "18dp"
  panel: "26dp"
  sheet: "30dp"
  pill: "50%"
spacing:
  xs: "4dp"
  sm: "8dp"
  md: "12dp"
  screen: "16dp"
  panel: "20dp"
  sheet: "24dp"
components:
  record-button: { backgroundColor: "{colors.record}", textColor: "{colors.panel}", rounded: "{rounded.pill}", size: "64dp" }
  dock: { backgroundColor: "{colors.panel}", rounded: "{rounded.pill}", height: "80dp" }
  dock-dark: { backgroundColor: "{colors.floating-dark}" }
  row: { typography: "{typography.titleMedium}", padding: "12dp 20dp", height: "76dp" }
  chip: { backgroundColor: "{colors.panel}", textColor: "{colors.ink-muted}", rounded: "{rounded.pill}", height: "36dp" }
  chip-selected: { backgroundColor: "{colors.ink}", textColor: "{colors.panel}", rounded: "{rounded.pill}" }
  text-field: { backgroundColor: "{colors.fill}", typography: "{typography.bodyLarge}", rounded: "{rounded.field}" }
---

# 말깍 디자인 기준

값의 정본은 `core/ui` 의 `Theme.kt` 이고, 이 글은 그 값을 언제 쓰는지를 정한다. 둘이 다르면 같은 커밋에서 맞춘다.

## Overview

매일 켜는 도구다. 사용자는 회의가 시작되기 직전에 한 손으로 열어 바로 녹음하고, 나중에 들을 때는 글을 읽는다. 화면은 One UI 옆에 놓아도 남의 앱처럼 보이지 않아야 하고, 눈에 띄는 것은 녹음 단추와 사용자의 글뿐이어야 한다.

- 바탕은 찬 회색, 글은 먹색, 색은 주홍 하나.
- 위쪽은 읽는 자리, 아래쪽은 누르는 자리.
- 잘된 일은 조용히, 손이 가야 하는 일은 또렷하게 말한다.

## Colors

- **먹색** `primary` · `onSurface`: 글, 주된 단추, 고른 칩.
- **옅은 먹색** `onSurfaceVariant`: 설명, 시각, 목록 안의 아이콘. 어느 바탕에서도 4.5:1 을 넘긴다.
- **바탕** `surface`, **묶음** `panel`, **떠 있는 것** `surfaceContainerHigh`(대화창, 시트, 메뉴). 밝은 화면에서는 묶음과 떠 있는 것이 모두 흰색이고 그림자와 뒤 어둡기로 가른다. 어두운 화면에서는 떠 있을수록 밝다. 아래 막대는 뒤를 어둡게 하지 않고 묶음 위에 떠 있어 어두운 화면에서 한 단계 더 밝은 `floating` 을 쓴다.
- **채움** `surfaceContainerHighest`: 입력칸, 고르기 칸의 바탕. 고른 칸은 그 위에 떠오른 `chosen` 이다.
- **주홍** `tertiary`: 지금 녹음 중, 지금 재생 위치. 이 둘에만 쓴다. 녹음 단추의 바탕은 `record` 로, 두 모드에서 같은 색이다. 흰 글이 읽히면서 어두운 막대와도 갈라지는 자리라 옮길 폭이 좁다.
- **빨강** `error`: 실패와 되돌릴 수 없는 일.
- **화자 색** 여덟 가지는 전사 글과 화자 목록에만 쓰고, 이름을 늘 함께 적는다.

색을 더하거나 바꾸면 `ColorContrastTest` 에 그 짝을 넣는다.

## Typography

글꼴은 기기의 것을 그대로 쓴다. One UI 의 한글 글꼴과 사용자가 고른 크기를 따르기 위해서다. 화면에서 크기나 굵기를 따로 정하지 않고 아래 역할만 쓴다.

| 역할 | 쓰는 곳 |
|---|---|
| `displaySmall` 32 Bold | 홈처럼 펼쳐지는 화면 제목 |
| `headlineSmall` 22 Bold | 녹음 하나의 제목, 빈 화면의 첫 줄 |
| `titleLarge` 20 SemiBold | 위쪽 막대, 대화창, 시트의 제목 |
| `titleMedium` 17 Medium | 목록 한 줄의 이름 |
| `titleSmall` 15 SemiBold | 묶음의 이름, 화자 이름 |
| `bodyLarge` 16 / 26 | 전사 글, 대화창의 설명 |
| `bodyMedium` 14 | 목록의 둘째 줄, 도움말 |
| `labelLarge` 15 SemiBold | 단추 |
| `labelMedium` 13 SemiBold | 칩보다 작은 단추 |

시계, 재생 위치, 진행률에는 `tabular` 를 붙인다. 한글은 낱말 가운데에서 줄이 바뀌지 않는다.

## Layout

- 간격은 4 의 배수. 화면 좌우 16, 묶음 안 20, 시트와 대화창 안 24.
- 묶음 밖의 이름과 설명도 묶음 안의 글과 같은 세로줄(화면 끝에서 36)에서 시작한다.
- 목록 한 줄은 76 이상, 누르는 것은 48 이상.
- 가장 큰일은 아래 가운데, 그다음으로 잦은 일은 그 양옆에 둔다. 위쪽 막대에는 그보다 덜 잦은 것만 둔다.
- 목록은 화면 끝까지 그린다. 아래 막대에 가리는 만큼은 목록 안쪽 여백(`DockSpace`)으로 비운다.
- 글자 2배에서도 글이 잘려 사라지지 않는다. 높이는 고정하지 않고 최소만 정한다. 줄은 늘어나고, 막대에서는 덜 중요한 말부터 줄인다. 글 사이에 놓이는 그림은 글자 크기를 따라 커진다.

## Elevation & Depth

기본은 평평하다. 그림자는 목록 위에 떠 있는 아래 막대와 메뉴에만 쓴다. 글이 위쪽 막대 밑으로 지나가는 동안에는 막대 아래에 가는 선(`ScrolledUnder`)이 나타난다. 그라데이션과 흐림은 쓰지 않는다.

## Shapes

작은 것 12, 입력칸과 메뉴 18, 묶음 26, 대화창과 시트 30. 단추와 칩은 양 끝이 반원이다. 테두리로 모양을 만들지 않고 채움으로 구별한다.

## Components

공용 부품은 `core/ui` 에 있다. 화면에서 같은 것을 새로 만들지 않는다.

- **아래 막대** `Dock` · `DockButton`: 화면 폭을 다 쓴다. 가운데 하나와 양옆 하나씩, 단추 셋을 넘기지 않는다. 양옆 단추에는 그림 밑에 이름을 적는다. 자리가 없어 비킬 때도 녹음 중이라는 것은 남긴다.
- **홈의 위쪽 막대** `HomeBar`: 휴지통(든 것이 있을 때만), 자주 쓰는 단어, 설정 차례이고 셋을 넘기지 않는다. 늘 있는 둘이 오른쪽 끝에 있어, 휴지통이 생기고 없어져도 자리가 바뀌지 않는다. 자주 쓰는 단어는 있는 줄 몰라서 못 쓰는 일이 없게 설정 안의 자리와 따로 여기에도 둔다. 찾는 동안에는 셋 다 비킨다.
- **재생기**: 전사 화면의 아래에 붙는다. 파형, 시각, 단추 일곱의 세 층이고 그보다 높이지 않는다. 누를 때마다 뜻이 바뀌는 단추(A-B 반복)는 지금 상태를 바탕색과 파형 아래의 글로 함께 보인다.
- **녹음 화면**: 위에서부터 상태, 시계, 파형, 마이크 한 줄. 남긴 표시는 그 아래에, 단추는 홈과 같은 자리에 둔다. 가운데가 멈춤과 이어 하기, 왼쪽이 북마크, 오른쪽이 끝내기다. 멈추면 주홍은 가운데 단추에만 남는다. 권한을 묻는 동안에는 아무것도 그리지 않는다.
- **물음 하나뿐인 화면** `AskPage`(권한, 잠금): 글은 가운데, 단추는 아래.
- **화면 틀** `PageFrame`: 뒤로 가기와 제목. 막대 아래 선까지 들어 있어 화면마다 따로 짜지 않는다.
- **묶음** `Panel` · `PanelSlice`(지연 목록의 한 줄) · `PanelDivider`: 줄이 둘 이상이면 사이에 선을 긋는다. 묶음 안에 묶음을 넣지 않는다. 읽을 글보다 위에 놓이는 묶음은 한 줄로 접어 둔다.
- **묶음의 이름** `SectionTitle`: 이름만 둔다. 목록 전체에 거는 단추(정렬, 폴더)는 칩 줄의 오른쪽 끝에 고정한다.
- **대화창** `AppDialog`: 화면 아래쪽에 뜬다. 되돌릴 수 없는 일만 묻는다. 메모와 폴더와 단어는 지우기 전에 묻고, 휴지통으로 가는 녹음과 다시 찍으면 그만인 북마크는 묻지 않는다. 단추는 글자 단추 한둘이 폭을 나눠 갖는다. 그 위에 `NoticeDialog`, `DestructiveDialog`, `NameDialog`.
- **시트** `BottomSheet` · `ActionRow`: 할 일의 목록이나 화면을 떠나지 않고 고를 것. 아이콘은 모두 달거나 모두 달지 않는다. 고른 일은 시트가 다 내려간 뒤에 하되, 고른 값을 저장하는 일은 누르는 즉시 한다(`afterSheet` 의 `first`).
- **모델을 받자는 안내** `ModelDownloadHost`: 켤 때, 모델 없이 전사하려고 할 때, 모델 관리에서 받을 때 모두 이 시트 하나를 연다. 단추마다 누르면 어떻게 되는지 한 줄씩 적고, 고른 뒤에도 닫지 않고 그 자리에서 진행률을 보인다. 없어도 되는 모델은 줄 전체가 체크 상자이고, 풀면 합친 크기가 바로 줄어든다. 받는 동안에는 홈의 목록 위에 `ModelProgressPanel` 이 남는다.
- **새 버전 소식** `UpdateBanner`: 홈의 목록 위에서도 맨 위의 묶음 하나다. 칸 전체를 누르면 받는 곳이 열리고 오른쪽 끝의 X 로 닫는다. 앱을 지우지 말고 덮어 설치하라는 말을 늘 함께 적는다. 주홍도 새 그림도 쓰지 않는다. 설정에서는 「앱 정보」의 버전 아래에 두 줄(켬/끔, 지금 확인하기)로 두고, 손으로 확인한 결과는 창을 띄우지 않고 누른 줄의 둘째 줄에 적는다. 새 버전을 알고 있으면 누르던 줄이 밀리지 않게 그 아래에 받는 곳을 여는 줄을 더한다.
- **저장하고 닫는 창** `Saving`: 글을 써서 저장하는 창과 시트와 화면은 다 적은 뒤에만 닫는다. 적지 못하면 쓰던 글을 그대로 둔다. 새 입력 창도 이것을 쓴다.
- **메뉴** `AppMenu` · `MenuItem`: 지우기는 맨 끝에 둔다. 되돌릴 수 없을 때만 빨강이다. 녹음 하나의 「더 보기」는 `MoreMenu` 다. 녹음 중인 줄에는 「녹음을 끝내고 삭제」 하나만 둔다.
- **되돌리기** 스낵바: 묻지 않고 한 일은 끝난 뒤 아래에서 알리고 「되돌리기」를 붙인다. 고친 말을 자주 쓰는 단어에 넣자는 권함도 창을 띄우지 않고 이 알림에 이어 적는다(`EditSnackbarHost`). 단추가 둘일 때도 「되돌리기」는 오른쪽 끝에 둔다. 녹음을 지운 것은 어느 화면에서 지웠든 홈이 알린다. 휴대폰을 돌려도 남고, 다른 화면으로 가면 치운다.
- **적지 못했을 때**: 화면마다 따로 알리지 않는다. 저장공간이 없어 고친 것이 남지 않았으면 앱이 `NoticeDialog` 하나로 알린다(`EditFailureHost`). 적히지 않은 일을 됐다고 말하지 않는다.
- **휴지통** `TrashRoute`: 위에 개수와 크기와 언제 지워지는지, 줄마다 길이, 크기, 남은 날. 줄을 누르면 「되살리기」와 「완전히 지우기」가 열린다. 완전히 지우기와 비우기만 묻는다. 홈의 휴지통 단추는 든 것이 있을 때만 보이고, 저장공간 화면에는 늘 있다.
- **칩** `ChoiceChip`(여럿 가운데 하나), `ActionChip`(창이나 화면을 연다): 테두리 없이 채움만.
- **고르기** `ChoiceRow`(두셋. 파인 바탕 위로 고른 칸이 떠오른다), `RadioRow`(그보다 많거나 설명이 붙을 때), `SwitchRow`(켜고 끄기), `LinkRow`(다른 화면이나 시트를 연다. 고른 값이 있으면 둘째 줄에 적는다).
- **설정**: 자주 바꾸는 것부터 전사, 녹음, 보안과 저장공간, 앱 정보 차례다. 연산 장치, 측정값, 벤치마크는 맨 끝의 「개발자용」 안에만 두고 다른 묶음에 섞지 않는다. 지금 할 수 있는 일이 없는 항목은 보이지 않는다.
- **찾은 줄** `FoundLineRow`: 찾은 녹음의 줄 아래에 붙는다. 누가, 몇 분에, 앞뒤 글 두 줄. 찾은 말은 굵기와 옅은 회색 바탕으로 표시하고 주홍은 쓰지 않는다. 녹음마다 셋까지 보이고 나머지는 「N줄 더 보기」로 편다.
- **전사 글의 표시**: 함께 말한 곳은 밑줄, 확실하지 않은 곳은 옅은 글자, 자주 쓰는 단어로 바꿔 적은 곳은 점선(`onSurfaceVariant`)이다. 표시가 있는 전사에만 위쪽에 뜻을 한 줄씩 적는다. 누를 수 있는 것은 점선뿐이고, TalkBack 에서는 줄의 작업으로 연다.
- **입력칸** `AppTextField`, 위쪽 막대 안은 `BarSearchField`: 테두리 없이 채움만. 잘못되면 바탕이 옅은 빨강이 되고 까닭이 아래에 붙는다.
- **진행** `ProgressLine`: 얼마나 남았는지 알면 숫자와 함께, 모르면 흐르는 막대만.

움직임은 상태가 바뀐 것을 알릴 때만 쓴다. 화면 전환 260 ms, 부품 안의 변화는 Material 기본값. 시스템에서 애니메이션을 끄면 바로 바뀐다.

### 상태를 말하는 문구

- 「무엇이 어떻다」 한 마디로 쓴다: 전사 중 42%, 전사 쉬는 중, 전사 실패. 같은 상태는 목록, 결과 화면, 알림에서 같은 말이다. 말의 정본은 `core/processing` 의 `ProcessingTexts.kt` 하나다.
- 목록에서는 다 된 것을 글로 되풀이하지 않는다. 작은 글 아이콘만 붙이고, TalkBack 은 「전사됨」이라고 읽는다.
- 실패는 무엇이 안 됐는지, 그래서 무엇을 하면 되는지 차례로 적는다. 사과하지 않고, 오류 번호를 앞세우지 않는다.
- 단추는 하는 일의 이름이다: 전사 시작, 모델 설치. 「확인」은 알리기만 하는 창에만 쓴다.
- 해요체로 쓰고 느낌표와 이모지는 쓰지 않는다.
- 용량은 「2.35 GB」처럼 숫자와 단위를 띄어 쓴다.

## Do's and Don'ts

- 목록의 줄마다 같은 말이 되풀이되면 그 말을 묶음 이름으로 올리거나 뺀다.
- 손이 가장 자주 가는 단추를 위쪽 막대에 두지 않는다.
- 주홍을 강조나 장식으로 쓰지 않는다. 실패에도 쓰지 않는다.
- 아이콘은 `scripts/android/fetch_icons.sh` 의 Material Symbols Rounded 만 쓴다. 다른 그림은 에셋 공장에서 만든다.
- 화면 코드에 색 값과 글자 크기를 적지 않는다.
- 색만으로 뜻을 알리지 않는다. 글이나 모양을 함께 둔다. 문구에서도 단추를 색으로 부르지 않는다.
- 줄마다 같은 단추가 있으면 TalkBack 이 무엇에 거는 것인지 함께 읽게 한다.
