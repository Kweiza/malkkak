// NPU 없이 mg_npu_* 를 흉내 낸다. 그래프 넷이 이어지고 값에 자기 흔적을 더해 순서와 이어 주기가 보이게 한다.
//   part0: mel, mask2, mask4, mask -> hidden = mel 의 첫 값 + mask 의 합
//   part1: hidden, mask            -> hidden + 1, block8
//   part2: hidden, mask            -> hidden + 1, block24
//   part3: hidden, mask            -> encoded
#pragma once

#include <map>
#include <string>
#include <vector>

struct FakeNpu {
    std::vector<std::string> trail;                         // 「올림 0」, 「돌림 0」, 「내림 0」
    std::map<std::string, std::vector<std::vector<char>>> seen;  // part0 이 받은 입력, 부른 차례대로
    int fail_load_at = -1;                                  // 이 번호의 그래프를 올릴 때 실패한다
    int loaded = 0, most_loaded = 0;
};

FakeNpu &fake_npu();

constexpr int kFakeFrames = 64, kFakeBins = 4, kFakeSteps = kFakeFrames / 8, kFakeWidth = 3;
