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

// 앞말이 before 에서 after 로 바뀔 때 받침에 맞춘 조사: 「가지안텝은」 의 「은」 은
// 「가지안테프」 뒤에서 「는」 이다. 바꿀 것이 없으면 그대로 돌려준다.
std::string fit_particle(const std::string & suffix, const std::string & before, const std::string & after);

}  // namespace mg
