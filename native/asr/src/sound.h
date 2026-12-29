// 글을 소리로 읽는다. 받아 적은 말과 등록한 단어가 비슷하게 들리는지 견줄 때만 쓴다.
//
// 한글은 표기에서 받침 소리와 이어 읽기까지 따른다. 로마자는 철자로 어림한 외래어
// 발음이고, 대문자로만 쓴 말은 글자 이름으로도 읽는다. 어림이 틀리는 말에는 발음 별칭을
// 등록하게 한다. 숫자는 한자어로, + # & 는 이름으로 읽는다.
#pragma once

#include <cstddef>
#include <cstdint>
#include <string>
#include <vector>

namespace mg {

struct Phone {
    enum Id : uint8_t { G, D, B, S, J, H, N, M, R, Ng, Y, W, A, Eo, O, U, Eu, I, E };

    Id      id    = A;
    uint8_t force = 0;      // 0 예사소리, 1 된소리, 2 거센소리
    bool    rough = false;  // 로마자 철자에서 어림했다. 모음을 믿지 않는다

    bool vowel() const { return id >= A; }

    bool glide() const { return id == Y || id == W; }

    bool operator==(const Phone & other) const {
        return id == other.id && force == other.force && rough == other.rough;
    }
};

// 소리를 끊어도 되는 자리. 한글은 음절마다, 로마자와 숫자는 한 덩어리마다 있다.
struct Mark {
    size_t phone  = 0;      // 이 소리 앞
    size_t byte   = 0;      // 글에서의 자리
    bool   linked = false;  // 끝나는 자리에서: 받침이 뒷말에 이어져 홀로 읽을 때와 다른 소리다
};

struct Sounds {
    std::vector<Phone> phones;
    std::vector<Mark>  starts;  // 덩어리가 시작하는 자리
    std::vector<Mark>  ends;    // 덩어리가 끝나는 자리. starts 와 짝이다
};

enum class Latin {
    as_written,  // 대문자로만 쓴 말은 글자 이름으로, 나머지는 낱말로
    as_word,     // 모두 낱말로 (RAG 를 「래그」로)
};

// UTF-8, 한글은 완성형(NFC). 소리가 없는 글자(빈칸, 문장부호)는 건너뛴다.
Sounds read_aloud(const std::string & text, Latin latin = Latin::as_written);

// 글자 이름과 숫자까지 한글로 적은 꼴: 「GPU 서버」 -> 「지피유 서버」. 낱말로 읽는
// 로마자가 있으면 옮길 수 없어 빈 글이다.
std::string write_in_hangul(const std::string & text);

// 두 소리를 바꿔 듣는 값. 0 은 같은 소리, 1 은 남남이다.
float substitution_cost(const Phone & a, const Phone & b);

// 소리 하나가 빠지거나 끼어드는 값. previous 는 바로 앞 소리(없으면 nullptr).
float gap_cost(const Phone & phone, const Phone * previous);

}  // namespace mg
