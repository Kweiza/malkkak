// 빠진 말 다시 듣기의 규칙(패치 0008)을 모델 없이 본다. 어디를 다시 들을지(missed.h), 되찾은 말을
// 조각의 글, 단어, 바뀐 자리에 어떻게 끼우는지(piece.h).
#include "check.h"
#include "missed.h"
#include "piece.h"

#include <string>
#include <vector>

using namespace transcribe::cohere_v2;

namespace {

constexpr int kSecond  = 16000;
constexpr int kClasses = 40;
constexpr int kBlank   = kClasses - 1;

// 한 프레임(80 ms)에 하나씩, 가장 높은 라벨이 labels 인 CTC 출력.
struct Ctc {
    std::vector<float> values;
    explicit Ctc(const std::vector<int> & labels) : values(labels.size() * kClasses) {
        for (size_t t = 0; t < labels.size(); ++t) {
            values[t * kClasses + static_cast<size_t>(labels[t])] = 1.0f;
        }
    }
    CtcLogits view() const { return { values.data(), static_cast<int>(values.size() / kClasses), kClasses, kBlank }; }
};

// 10초. from 부터 to 초까지 프레임마다 every 개에 하나씩 n_labels 가지 라벨이 돌아가며 나오고 나머지는 빈칸이다.
std::vector<int> talk(double from, double to, int every, int n_labels) {
    std::vector<int> labels(125, kBlank);
    int              next = 0;
    for (int t = static_cast<int>(from / 0.08); t < static_cast<int>(to / 0.08); t += every) {
        labels[static_cast<size_t>(t)] = next++ % n_labels;
    }
    return labels;
}

std::vector<ChunkSpan> missed(const std::vector<AlignedWord> & words, const std::vector<int> & labels) {
    return find_missed(words, 10 * kSecond, Ctc(labels).view(), {});
}

void only_speech_without_words_is_missed() {
    // 2초와 6초 사이에 글이 없다.
    const std::vector<AlignedWord> words = { { "앞", 0, 100 }, { "말", 100, 200 }, { "뒤", 600, 1000 } };
    const auto                     found = missed(words, talk(0, 10, 2, 30));
    CHECK(found.size() == 1 && found[0].start == 2 * kSecond && found[0].end == 6 * kSecond);

    CHECK(missed(words, talk(0, 2, 2, 30)).empty());   // 말이 멎은 곳
    CHECK(missed(words, talk(0, 10, 2, 7)).empty());   // 같은 소리만 되풀이된다
    CHECK(missed(words, talk(0, 10, 1, 30)).empty());  // 빈칸이 하나도 없는 고른 잡음
    CHECK(missed(words, talk(2, 6, 8, 30)).empty());   // 드문드문한 소리

    // 3초부터다.
    CHECK(missed({ { "앞", 0, 200 }, { "뒤", 499, 1000 } }, talk(0, 10, 2, 30)).empty());
    CHECK(missed({ { "앞", 0, 200 }, { "뒤", 500, 1000 } }, talk(0, 10, 2, 30)).size() == 1);

    // 처음과 끝, 단어가 하나도 없는 조각, 겹친 단어.
    const auto ends = missed({ { "가운데", 400, 500 } }, talk(0, 10, 2, 30));
    CHECK(ends.size() == 2 && ends[0].start == 0 && ends[1].end == 10 * kSecond);
    const auto whole = missed({}, talk(0, 10, 2, 30));
    CHECK(whole.size() == 1 && whole[0].start == 0 && whole[0].end == 10 * kSecond);
    CHECK(missed({ { "긴", 0, 600 }, { "속", 100, 200 }, { "뒤", 800, 1000 } }, talk(0, 10, 2, 30)).empty());
}

PieceResult piece_of(const std::string & text, const std::vector<AlignedWord> & words) {
    PieceResult piece;
    piece.text  = text;
    piece.words = words;
    return piece;
}

std::string text_at(const PieceResult & piece, size_t begin, size_t end) {
    return piece.text.substr(begin, end - begin);
}

// 되찾은 말의 표시가 글과 단어에서 같은 말을 가리킨다.
void check_marks(const PieceResult & piece) {
    for (const auto & r : piece.recovered) {
        const std::vector<TextPlace> places = place_words(piece.text, piece.words);
        CHECK(r.n_words > 0 && places[static_cast<size_t>(r.first_word)].begin == r.begin);
        CHECK(places[static_cast<size_t>(r.first_word + r.n_words - 1)].end <= r.end);
    }
    for (const auto & c : piece.changes) {
        CHECK(piece.words[static_cast<size_t>(c.first_word)].text == text_at(piece, c.begin, c.end));
    }
}

// 창에서 [begin, end) 프레임의 말을 골라 빈 구간이 begin 에서 시작하는 조각에 끼운다. 엔진이 하는 차례대로다.
void fill(PieceResult & piece, PieceResult heard, int begin, int end, const std::string & separator = " ") {
    std::vector<TextCut> gap(1);
    std::vector<TextCut> ends(2);
    gap[0].frame = ends[0].frame = begin;
    ends[1].frame                = end;
    place_cuts(piece.text, piece.words, gap);
    place_cuts(heard.text, heard.words, ends);
    const size_t before = piece.text.size();
    const size_t grown  = insert_passage(piece, gap[0].at, heard, ends[0].at, ends[1].at, separator);
    CHECK(piece.text.size() == before + grown);
}

void a_passage_goes_where_there_were_no_words() {
    const PieceResult base  = piece_of("가 나 다", { { "가", 0, 50 }, { "나", 50, 100 }, { "다", 600, 700 } });
    const PieceResult heard = piece_of("나 새 말 다", { { "나", 80, 99 }, { "새", 200, 220 }, { "말", 300, 320 }, { "다", 601, 620 } });

    // 창의 여백에서 다시 들린 이웃 말은 버린다.
    PieceResult piece = base;
    fill(piece, heard, 100, 600);
    CHECK(piece.text == "가 나 새 말 다" && piece.words.size() == 5);
    CHECK(piece.recovered.size() == 1 && piece.recovered[0].first_word == 2 && piece.recovered[0].n_words == 2);
    CHECK(text_at(piece, piece.recovered[0].begin, piece.recovered[0].end) == "새 말");
    check_marks(piece);

    // 처음, 끝, 빈 조각, 띄어 쓰지 않는 글.
    piece = piece_of("다", { { "다", 600, 700 } });
    fill(piece, heard, 100, 600);
    CHECK(piece.text == "새 말 다" && piece.recovered[0].begin == 0);
    check_marks(piece);
    piece = piece_of("가", { { "가", 0, 50 } });
    fill(piece, heard, 100, 600);
    CHECK(piece.text == "가 새 말");
    check_marks(piece);
    piece = {};
    fill(piece, heard, 100, 600);
    CHECK(piece.text == "새 말" && piece.recovered[0].begin == 0);
    check_marks(piece);
    piece = piece_of("你好世", { { "你", 0, 50 }, { "好", 50, 100 }, { "世", 600, 700 } });
    fill(piece, piece_of("新的", { { "新", 200, 220 }, { "的", 300, 320 } }), 100, 600, "");
    CHECK(piece.text == "你好新的世");
    check_marks(piece);

    // 들은 것이 없거나, 모두 여백의 말이거나, 시각을 못 맞췄으면 그대로다.
    for (const PieceResult & nothing : { PieceResult{}, piece_of("나", { { "나", 80, 99 } }), piece_of("새 말", {}) }) {
        piece = base;
        fill(piece, nothing, 100, 600);
        CHECK(piece.text == base.text && piece.words.size() == 3 && piece.recovered.empty());
    }

    // 소리가 없어 시각이 없는 글자는 앞말을 따라간다.
    piece = base;
    fill(piece, piece_of("새 - 말. - 다", { { "새", 200, 220 }, { "말.", 300, 320 }, { "다", 601, 620 } }), 100, 600);
    CHECK(piece.text == "가 나 새 - 말. - 다");
    CHECK(text_at(piece, piece.recovered[0].begin, piece.recovered[0].end) == "새 - 말. -");

    // 빈 구간이 둘인 조각.
    piece = piece_of("가 다", { { "가", 0, 50 }, { "다", 600, 700 } });
    fill(piece, piece_of("새", { { "새", 200, 220 } }), 50, 600);
    fill(piece, piece_of("끝 말", { { "끝", 800, 820 }, { "말", 900, 920 } }), 700, 1200);
    CHECK(piece.text == "가 새 다 끝 말" && piece.recovered.size() == 2);
    CHECK(piece.recovered[1].first_word == 3);
    check_marks(piece);
}

void recovered_words_stay_between_their_neighbours() {
    // 여백까지 걸쳐 들린 말은 이웃한 말의 시각을 넘지 않는다.
    PieceResult piece = piece_of("가 다", { { "가", 0, 100 }, { "다", 600, 700 } });
    fill(piece, piece_of("새 말", { { "새", 72, 130 }, { "말", 580, 612 } }), 100, 600);
    CHECK(piece.text == "가 새 말 다");
    CHECK(piece.words[1].start_frame == 100 && piece.words[1].end_frame == 130);
    CHECK(piece.words[2].start_frame == 580 && piece.words[2].end_frame == 600);

    // 길어서 둘로 나눠 들은 구간. 나눈 자리(1400)의 말이 두 창에서 다 들려도 한 번만 들어간다.
    piece = piece_of("가", { { "가", 0, 100 } });
    std::vector<TextCut> gap(1);
    gap[0].frame = 100;
    place_cuts(piece.text, piece.words, gap);
    const PieceResult    left  = piece_of("하나 둘", { { "하나", 200, 250 }, { "둘", 1392, 1404 } });
    const PieceResult    right = piece_of("둘 셋", { { "둘", 1396, 1408 }, { "셋", 1500, 1550 } });
    std::vector<TextCut> ends(2);
    ends[0].frame = 100;
    ends[1].frame = 1400;
    place_cuts(left.text, left.words, ends);
    const size_t grown = insert_passage(piece, gap[0].at, left, ends[0].at, ends[1].at, " ");
    CHECK(ends[1].word_ended == 1404);
    ends[0].frame = ends[1].word_ended;
    ends[1].frame = 2000;
    place_cuts(right.text, right.words, ends);
    insert_passage(piece, gap[0].at + grown, right, ends[0].at, ends[1].at, " ");
    CHECK(piece.text == "가 하나 둘 셋" && piece.recovered.size() == 2);
    check_marks(piece);
}

TextChange change(int first_word, int n_words, size_t begin, size_t end, const std::string & original) {
    TextChange c;
    c.first_word = first_word;
    c.n_words    = n_words;
    c.begin      = begin;
    c.end        = end;
    c.original   = original;
    return c;
}

void changes_stay_on_their_words() {
    // ASCII 로 써서 바이트 자리를 눈으로 셀 수 있게 한다. 자르는 자리는 바꾸기 전 글에서 정하고 바뀐 만큼 옮긴다.
    PieceResult piece = piece_of("a b c d", { { "a", 0, 50 }, { "b", 50, 100 }, { "c", 600, 700 }, { "d", 700, 800 } });
    std::vector<TextCut> cuts(3);
    cuts[0].frame = 0;
    cuts[1].frame = 100;
    cuts[2].frame = 900;
    place_cuts(piece.text, piece.words, cuts);
    CHECK(cuts[0].at == 0 && cuts[1].at == 4 && cuts[2].at == 7 && cuts[1].word_ended == 100);
    piece.text          = "AAA b c D";
    piece.words[0].text = "AAA";
    piece.words[3].text = "D";
    piece.changes       = { change(0, 1, 0, 3, "a"), change(3, 1, 8, 9, "d") };
    move_cuts(piece.changes, cuts);
    CHECK(cuts[0].at == 0 && cuts[1].at == 6 && cuts[2].at == 9);

    PieceResult heard = piece_of("bb n1 N2 d", { { "bb", 80, 99 }, { "n1", 200, 220 }, { "N2", 300, 320 }, { "d", 601, 620 } });
    heard.changes     = { change(0, 1, 0, 2, "b"), change(2, 1, 6, 8, "n2") };
    insert_passage(piece, cuts[1].at, heard, 3, 9, " ");
    CHECK(piece.text == "AAA b n1 N2 c D" && piece.changes.size() == 3);
    CHECK(piece.changes[0].original == "a" && piece.changes[1].original == "n2" && piece.changes[2].original == "d");
    CHECK(piece.changes[1].first_word == 3 && piece.changes[2].first_word == 5);
    check_marks(piece);

    // 시각을 못 맞춘 바뀐 말은 단어 번호가 없다.
    piece         = piece_of("a c", { { "a", 0, 50 }, { "c", 600, 700 } });
    heard         = piece_of("n1", { { "n1", 200, 220 } });
    heard.changes = { change(-1, 0, 0, 2, "x") };
    insert_passage(piece, 2, heard, 0, 2, " ");
    CHECK(piece.text == "a n1 c" && piece.changes.size() == 1);
    CHECK(piece.changes[0].first_word == -1 && piece.changes[0].begin == 2 && piece.changes[0].end == 4);
}

}  // namespace

int main() {
    only_speech_without_words_is_missed();
    a_passage_goes_where_there_were_no_words();
    recovered_words_stay_between_their_neighbours();
    changes_stay_on_their_words();
    std::puts("ok");
    return 0;
}
