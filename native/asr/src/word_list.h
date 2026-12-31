// 자주 쓰는 단어: 받아 적은 글에서 등록한 단어를 말했을 만한 자리를 찾는다.
//
// 소리가 같거나 비슷한 자리는 후보로만 내고, 바꿀지는 모델이 같은 음성에서 두 글의 점수를
// 견줘 정한다(patches/0006). 후보마다 붙는 bonus 는 「모델이 원래 말을 얼마나 더 믿어도
// 등록한 단어로 볼 것인가」이고, 소리가 멀수록 작다. 발음으로 적어 준 글자 그대로 받아 적힌
// 자리는 다르다. 사람이 그 글자를 이 단어로 바꾸라고 적은 것이니 점수를 묻지 않고 바꾼다.
#pragma once

#include "sound.h"

#include <cstdint>
#include <optional>
#include <string>
#include <unordered_set>
#include <vector>

namespace mg {

struct ListedWord {
    std::string              text;      // 적을 꼴
    std::vector<std::string> readings;  // 발음 별칭. 비어도 된다
};

struct WordCandidate {
    int32_t     first_word = 0;  // 빈칸으로 나눈 낱말
    int32_t     n_words    = 0;
    std::string text;    // 그 낱말들 대신 놓을 글. 조사와 문장부호까지 들어 있다
    std::string spoken;  // 비어 있지 않으면 점수는 이 글로 매긴다. text 를 한글로 읽은 꼴이다
    int32_t     entry    = 0;  // 등록한 단어의 번호
    float       distance = 0;  // 소리 하나에 드는 값의 평균. 0 이면 같은 소리다
    float       bonus    = 0;  // 자연로그 단위
    bool        required = false;  // 점수와 상관없이 바꾼다. 점수는 겹친 후보 가운데 고를 때만 쓴다
};

class WordList {
  public:
    explicit WordList(std::vector<ListedWord> words);

    bool empty() const { return words_.empty(); }

    // 단어로 쓸 수 있는가: 소리가 둘은 있어야 한다.
    static bool usable(const std::string & text);

    // 단어, 별칭, 고르는 규칙이 같으면 같은 값이다. 등록한 차례는 상관없다.
    // 단어가 없으면 빈 글이다.
    const std::string & fingerprint() const { return fingerprint_; }

    std::vector<WordCandidate> find(const std::vector<std::string> & words) const;

  private:
    struct Reading {
        int32_t            entry;
        std::vector<Phone> phones;
        bool               alias;   // 사용자가 적어 준 발음이다
        bool               rough;   // 로마자 철자에서 어림한 소리가 있다
        size_t             spaces;  // 단어나 읽기에 있는 빈칸
        std::string        hangul;  // 한글로 적은 읽기. 어림한 것이면 비어 있다
        std::string        said;    // 적을 꼴을 소리 내 읽은 것. 뒤에 붙는 조사를 여기에 맞춘다
        std::string        unsaid;  // 단어의 뒤쪽 가운데 발음에 없는 것: 「김민준 팀장」 을 「김민중」 이라고만 적었을 때의 「 팀장」
        std::vector<std::string> spellings;  // 사용자가 적어 준, 이렇게 읽는 글. 앞뒤의 소리 없는 글자는 뺐다
    };

    // 받아 적은 글
    struct Heard {
        explicit Heard(const std::vector<std::string> & words);

        size_t word_at(size_t byte) const;

        // 여기까지를 한 말로 떼어 낼 수 있는가. 「QRMS」 의 「QRM」 은 아니다.
        bool ends_at(size_t byte) const;

        // 여기서부터 낱말의 끝까지. 조사와 문장부호다.
        std::string rest_of_word(size_t end) const;

        std::string         text;  // 낱말을 빈칸으로 이은 것
        std::vector<size_t> begins, ends;  // 낱말마다 text 에서의 자리
        Sounds              sounds;
    };

    // 글에서 소리가 맞은 자리: 낱말 [first, last], 바이트 [begin, end)
    struct Span {
        size_t first;
        size_t last;
        size_t begin;
        size_t end;
    };

    static bool inside(const Span & part, const Span & whole);

    struct Match {
        WordCandidate candidate;
        Span          span;
        bool          written = false;  // 이미 등록한 꼴로 적혀 있다
    };

    using Readings = std::vector<Reading>::const_iterator;

    // begin 에서 시작하는 말이 한 단어의 읽기들 [first, last) 가운데 하나를 적은 글자 그대로인가.
    // 여럿이면 그 자리에 정말 적힌 가장 긴 것이다.
    std::optional<Match> spelled(Readings first, Readings last, const Heard & in, size_t begin) const;
    std::optional<Match> judge(const Reading & reading, const Heard & in, size_t begin, size_t end, float cost, bool spelled_out) const;
    std::vector<Match>   match(const Heard & in) const;

    void add_reading(int32_t entry, const std::string & text, Latin latin, bool alias);

    std::vector<ListedWord>         words_;
    std::vector<Reading>            readings_;
    std::unordered_set<std::string> spellings_;  // 등록한 꼴. 대소문자와 빈칸은 뺐다
    std::string                     fingerprint_;
};

}  // namespace mg
