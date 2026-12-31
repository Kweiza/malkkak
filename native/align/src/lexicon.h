// 단어의 글에서 알 수 있는 것. 글을 바꾸지 않고 묻기만 한다.
#pragma once

namespace mg::align {

// 문장을 끝내는 부호로 끝난다. 닫는 따옴표와 괄호는 건너뛰고 본다.
bool ends_sentence(const char* text);

// 상대의 말 도중에 끼어드는 짧은 응답(응, 네, 아, 맞아요, yeah, mm-hmm). 문장부호와 대소문자는 보지 않는다.
bool is_short_reply(const char* text);

}  // namespace mg::align
