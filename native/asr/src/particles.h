#pragma once

#include <string>

namespace mg {

// 낱말 뒤에 붙은 말을 얼마나 뒷말로 믿을 수 있는가. 앞의 것일수록 믿는다.
enum class Suffix {
    clear,     // 조사, 어미, 흔한 접미사로만 되어 있다. 빈 글과 문장부호도 그렇다
    brief,     // 한 글자 조사가 있어 짧은 말 뒤에서는 낱말의 끝과 헷갈린다: 온 + 도, 헬 + 로
    doubtful,  // 조사일 수도 있지만 낱말의 끝이기 쉽다: 로그 + 인, 포트 + 란
    unknown,   // 조사로 나눌 수 없다. 앞말은 더 긴 낱말의 앞부분이다: 팝 + 업
};

Suffix read_suffix(const std::string & suffix);

// word 가 거기서 끝난 것이 분명한가: 뒤가 비었거나 문장부호이거나, 받침에 맞는 조사와 서술격뿐이다.
// 접미사와 용언은 앞말과 함께 다른 낱말이 되기 쉽고(신호 + 등, 국제 + 합의), 받침에 맞지 않는 것은
// 조사가 아니다(총무 + 과, 전문 + 가). 두 글자까지의 말 뒤에서는 한 글자 조사도 빼고 본다(제주 + 도).
// 로마자와 숫자 뒤에서는 받침을 모르니 따지지 않고, 접미사까지 받는다(QRMS + 용).
bool ends_before(const std::string & word, const std::string & suffix);

// 조사뿐인 글인가: 이, 에게는. 앞말의 일부일 수도 있는 「님」, 「들」 은 아니다.
bool is_particle(const std::string & text);

// 앞말이 before 에서 after 로 바뀔 때 받침에 맞춘 조사: 「가지안텝은」 의 「은」 은
// 「가지안테프」 뒤에서 「는」 이다. 바꿀 것이 없으면 그대로 돌려준다.
std::string fit_particle(const std::string & suffix, const std::string & before, const std::string & after);

}  // namespace mg
