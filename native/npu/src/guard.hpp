// 예외가 C 경계를 넘지 않게 한다. 까닭은 mg_npu_last_error 로 나간다.
#pragma once

#include <exception>
#include <string>

namespace mg {

std::string &last_error();  // 스레드마다 따로. npu.cpp 에 있다

template <typename Body>
auto guarded(Body body, decltype(body()) failed) -> decltype(body()) {
    try {
        return body();
    } catch (const std::exception &error) {
        // 까닭을 옮기다 자기 자신을 덮지 않게 베껴 둔다
        const std::string text = error.what();
        last_error() = text;
        return failed;
    }
}

}  // namespace mg
