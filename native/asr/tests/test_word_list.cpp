// 자주 쓰는 단어: 받아 적은 글에서 후보를 고르는 규칙. 모델 없이 돈다. 후보가 되어도 모델이
// 같은 음성에서 두 글을 견준 뒤에야 바뀐다(test_model.cpp).
#include "check.h"
#include "particles.h"
#include "sound.h"
#include "word_list.h"

#include <algorithm>
#include <chrono>
#include <sstream>
#include <string>
#include <vector>

namespace {

using Words = std::vector<mg::ListedWord>;

std::vector<std::string> split(const std::string & text) {
    std::istringstream       in(text);
    std::vector<std::string> out;
    for (std::string word; in >> word;) {
        out.push_back(word);
    }
    return out;
}

std::vector<mg::WordCandidate> find(const Words & words, const std::string & text) {
    return mg::WordList(words).find(split(text));
}

// 후보가 딱 하나이고 그 글이 want 인가
bool offers(const Words & words, const std::string & text, const std::string & want) {
    const auto found = find(words, text);
    if (found.size() == 1 && found[0].text == want) {
        return true;
    }
    std::fprintf(stderr, "「%s」 에서 후보 %zu개:", text.c_str(), found.size());
    for (const mg::WordCandidate & c : found) {
        std::fprintf(stderr, " %s(%.2f)", c.text.c_str(), static_cast<double>(c.distance));
    }
    std::fprintf(stderr, "\n");
    return false;
}

bool same_sound(const std::string & a, const std::string & b) {
    return mg::read_aloud(a).phones == mg::read_aloud(b).phones;
}

void reads_text_as_sounds() {
    CHECK(same_sound("같이", "가티"));    // 받침이 뒤로 넘어간다
    CHECK(same_sound("읽다", "익다"));    // 겹받침은 하나만 남는다
    CHECK(same_sound("국물", "궁물"));    // 울림소리 앞의 받침
    CHECK(same_sound("부엌", "부억"));    // 받침에서는 거센소리가 없다
    CHECK(same_sound("세계", "새게") == false);
    CHECK(same_sound("메모", "매모"));    // ㅐ 와 ㅔ 는 같게 듣는다
    CHECK(!same_sound("의사", "이사") && same_sound("희망", "히망") && same_sound("회의", "회이"));
    CHECK(same_sound("C++", "씨플러스플러스") && same_sound("R&D", "알앤디"));
    CHECK(same_sound("GPU", "지피유"));   // 대문자로만 쓴 말은 글자 이름
    CHECK(same_sound("vLLM", "브이엘엘엠"));
    CHECK(same_sound("2026", "이천이십육"));
    CHECK(same_sound("007", "영영칠"));
    CHECK(same_sound("피그마, 도커!", "피그마도커"));  // 빈칸과 문장부호는 소리가 없다
    CHECK(mg::read_aloud("").phones.empty() && mg::read_aloud("?! ").phones.empty());
    CHECK(mg::read_aloud("\xFF\xFE 가").phones.size() == 2);  // 깨진 UTF-8
    // 'A', '1', '+' 를 두 바이트로 늘려 적은 것은 그 글자가 아니다
    for (const char * overlong : { "\xC1\x81\xC1\x81", "\xC0\xB1\xC0\xB1", "\xC0\xAB\xC0\xAB" }) {
        CHECK(mg::read_aloud(overlong).phones.empty());
    }

    CHECK(mg::write_in_hangul("GPU 서버 2대") == "지피유 서버 이대");
    CHECK(mg::write_in_hangul("Docker").empty());  // 철자로는 옮길 수 없다

    const mg::Sounds sounds = mg::read_aloud("나는 GPU를");
    CHECK(sounds.starts.size() == 4 && sounds.ends.size() == 4);  // 나, 는, GPU, 를
    CHECK(sounds.starts[2].byte == 7 && sounds.ends[2].byte == 10);
}

void knows_particles() {
    const auto all = [](mg::Suffix kind, std::vector<std::string> suffixes) {
        return std::all_of(suffixes.begin(), suffixes.end(), [&](const std::string & s) { return mg::read_suffix(s) == kind; });
    };
    CHECK(all(mg::Suffix::unknown, { "가가", "는을" }));  // 뒤에 더 붙을 수 없는 조사
    CHECK(all(mg::Suffix::clear, { "", ".", "을,", "에서는", "들에게는", "입니다.", "했어요", "하자고", "이라는", "용으로" }));
    CHECK(all(mg::Suffix::brief, { "도", "로", "에서만", "들도" }));
    CHECK(all(mg::Suffix::doubtful, { "인", "란", "라인", "구아", "인지도" }));
    CHECK(all(mg::Suffix::unknown, { "업", "레이션", "s", "3" }));
    CHECK(mg::fit_particle("은", "가지안텝", "가지안테프") == "는");
    CHECK(mg::fit_particle("를", "쿠엘리", "쾰른") == "을");
    CHECK(mg::fit_particle("로", "서울", "부산") == "으로");
    CHECK(mg::fit_particle("으로", "부산", "서울") == "로");
    CHECK(mg::fit_particle("가,", "로디", "로딘") == "이,");
    CHECK(mg::fit_particle("이다", "로딘", "로디") == "이다");  // 조사 「이」 가 아니다
    CHECK(mg::fit_particle("과장님은", "김민준", "김민주") == "과장님은");  // 조사 「과」 가 아니다
    CHECK(mg::fit_particle("에서는", "로디", "로딘") == "에서는");
    CHECK(mg::fit_particle("는", "피그마", "Figma") == "는");  // 로마자의 받침은 모른다
}

void finds_words_that_sound_alike() {
    CHECK(offers({ { "루치르 샤르마", {} } }, "저자 루치르 샤마는 말했다.", "루치르 샤르마는"));
    CHECK(offers({ { "쾰른", {} } }, "독일의 쿠엘른은 크다", "쾰른은"));
    CHECK(offers({ { "프란시스제크 코왈", {} } }, "프란시스 제크 코알은 나갔다", "프란시스제크 코왈은"));  // 띄어쓰기
    CHECK(offers({ { "매슬로우", {} } }, "「메슬로우」의 이론", "「매슬로우」의"));                        // 앞의 문장부호
    CHECK(find({ { "쾰른", {} } }, "오늘은 날씨가 좋다").empty());
    CHECK(find({ { "쾰른", {} } }, "").empty());
}

void writes_the_listed_form() {
    const Words figma = { { "Figma", { "피그마" } } };
    CHECK(offers(figma, "시안은 피그마에 올렸다", "Figma에"));
    CHECK(offers(figma, "시안은 피그마입니다.", "Figma입니다."));
    CHECK(offers({ { "vLLM", {} } }, "서버는 VLLM으로 띄웠다", "vLLM으로"));             // 대소문자
    CHECK(offers({ { "데이터 레이크", {} } }, "데이터레이크에 쌓는다", "데이터 레이크에"));  // 빈칸
    CHECK(offers({ { "GPU", {} } }, "지피유를 샀다", "GPU를"));                          // 글자 이름은 별칭이 없어도 안다
    CHECK(offers({ { "RAG", { "래그" } } }, "레그 방식으로", "RAG"));
    CHECK(find(figma, "시안은 Figma에 올렸다").empty());                 // 이미 등록한 꼴이다
    CHECK(find({ { "meeting", {} } }, "Meeting 은 내일").empty());      // 문장 처음의 대문자
}

void scores_an_alias_by_its_sound() {
    // 소리가 같으면 적은 꼴로 견주고, 비슷하기만 하면 읽는 소리로 견준다
    const auto exact = find({ { "MinIO", { "미니오" } } }, "파일은 미니오에 있다");
    CHECK(exact.size() == 1 && exact[0].spoken.empty() && exact[0].distance == 0.0f);
    const auto near = find({ { "MinIO", { "미니오" } } }, "파일은 미니어에 있다");
    CHECK(near.size() == 1 && near[0].spoken == "미니오에" && near[0].text == "MinIO에");
    CHECK(near[0].bonus < exact[0].bonus);
}

void hears_a_final_consonant_before_a_particle() {
    // 받침은 뒤에 오는 조사에 따라 소리가 바뀐다: 로봇은[로보슨], 로봇만[로본만]
    for (const char * particle : { "", "은", "이", "을", "에서는", "만", "도", "까지" }) {
        const auto found = find({ { "Robot", { "로봇" } } }, std::string("그 로봇") + particle + " 샀다");
        CHECK(found.size() == 1 && found[0].text == std::string("Robot") + particle);
        CHECK(found[0].distance == 0.0f && found[0].spoken.empty());
    }
    CHECK(offers({ { "Git", { "깃" } } }, "코드는 깃에 올린다", "Git에"));
    CHECK(offers({ { "Slack", { "슬랙" } } }, "슬랙만 쓴다", "Slack만"));
}

void does_not_join_words_that_only_touch() {
    const auto joins = [](const Words & words, const std::string & text) {
        const auto found = find(words, text);
        return std::any_of(found.begin(), found.end(), [](const mg::WordCandidate & c) { return c.n_words > 1; });
    };
    CHECK(!joins({ { "이정", {} } }, "이 정도는 괜찮다"));
    CHECK(!joins({ { "이지", {} } }, "이 지역은 넓다"));
    CHECK(!joins({ { "한국", {} } }, "한 국가가 있다"));
    CHECK(!joins({ { "다음", {} } }, "모두 다 음식이다"));
    CHECK(!joins({ { "Dana", { "다나" } } }, "병이 다 나은 사람"));
    // 문장이 끝난 자리를 건너지 않는다
    CHECK(!joins({ { "Apple Pay", { "애플 페이" } } }, "그건 애플. 페이가 낮다"));
    CHECK(!joins({ { "데이터 레이크", {} } }, "모은 데이터. 레이크 옆"));
    // 긴 이름은 모델이 띄어 적었어도 붙인다
    CHECK(offers({ { "뉴올리언스", {} } }, "뉴 올리언스에서 왔다", "뉴올리언스에서"));
    CHECK(offers({ { "노던 아리조나", {} } }, "노던아리조나 대학교", "노던 아리조나"));
}

void prefers_the_longer_of_two_listed_words() {
    const Words claude = { { "Claude", { "클로드" } }, { "Claude Code", { "클로드 코드" } } };
    CHECK(offers(claude, "요즘 클로드 코드를 쓴다", "Claude Code를"));
    CHECK(find(claude, "요즘 클로드를 쓴다")[0].text == "Claude를");
}

void does_not_depend_on_the_order_of_the_list() {
    const Words one = { { "LoRA", { "로라" } }, { "Lora", { "로라" } }, { "도커", {} } };
    const Words two = { one[2], one[1], one[0] };
    const auto  a = find(one, "로라를 도카에 올린다");
    const auto  b = find(two, "로라를 도카에 올린다");
    CHECK(a.size() == b.size() && a.size() == 3);
    for (size_t i = 0; i < a.size(); ++i) {
        CHECK(a[i].text == b[i].text && a[i].bonus == b[i].bonus);
    }
}

void stays_quick_when_every_word_is_the_same() {
    const Words same(1000, { "피그마", { "휘그마" } });
    std::string text;
    for (int i = 0; i < 150; ++i) {
        text += "피그미 ";
    }
    const auto started = std::chrono::steady_clock::now();
    CHECK(find(same, text).size() == 64);
    CHECK(std::chrono::steady_clock::now() - started < std::chrono::seconds(5));
}

void leaves_other_words_alone() {
    // 더 긴 낱말의 앞부분만 맞다. 조사와 똑같이 생긴 끝도 있다
    CHECK(find({ { "pop", { "팝" } } }, "팝업이 떴다").empty());
    CHECK(find({ { "log", { "로그" } } }, "로그인 화면").empty());
    CHECK(find({ { "off", { "오프" } } }, "오프라인 매장").empty());
    CHECK(find({ { "on", { "온" } } }, "온도가 올랐다").empty());
    CHECK(offers({ { "log", { "로그" } } }, "로그도 쌓인다", "log도"));
    CHECK(find({ { "이은", {} } }, "이른 아침").empty());               // 짧은 말은 똑같은 소리만
    CHECK(find({ { "event", {} } }, "many events happened").empty());  // 영어의 활용
    CHECK(find({ { "도커", {} }, { "토커", {} } }, "토커를 켠다").empty());  // 등록한 다른 단어다
    CHECK(find({ { "그마", {} } }, "피그마를 켠다").empty());           // 낱말의 가운데
    CHECK(find({ { "C++", {} } }, "김철수 씨는 온다").empty());         // 기호도 읽는다: 씨플러스플러스
    const auto intent = find({ { "이도", {} } }, "의도는 알겠다");      // ㅢ 와 ㅣ 는 다른 소리다
    CHECK(intent.empty() || intent[0].bonus < 10.0f);
}

void keeps_the_closest_of_overlapping_spots() {
    // 「로딘」 이 이미 맞게 적혀 있으면 옆 말까지 삼킨 후보는 내지 않는다
    CHECK(find({ { "로딘", {} } }, "로딘 은 조각가다").empty());
    const auto found = find({ { "뉴올리언스", {} } }, "뉴 올리언스 뉴올리언즈");
    CHECK(found.size() == 2 && found[0].first_word + found[0].n_words <= 3);
}

void limits_the_number_of_candidates() {
    std::string text;
    for (int i = 0; i < 200; ++i) {
        text += "피그마 ";
    }
    CHECK(find({ { "Figma", { "피그마" } } }, text).size() == 64);
}

void fingerprints_the_content() {
    const auto print = [](const Words & words) { return mg::WordList(words).fingerprint(); };
    const auto base  = print({ { "Figma", { "피그마", "휘그마" } }, { "도커", {} } });
    CHECK(base.size() == 16 && base.find_first_not_of("0123456789abcdef") == std::string::npos);
    CHECK(base == print({ { "도커", {} }, { "Figma", { "휘그마", "피그마" } } }));
    CHECK(base != print({ { "Figma", { "피그마" } }, { "도커", {} } }));
    CHECK(base != print({ { "figma", { "피그마", "휘그마" } }, { "도커", {} } }));
    CHECK(print({ { "가나", { "다라" } } }) != print({ { "가나", {} }, { "다라", {} } }));  // 별칭과 단어는 다르다
    CHECK(print({}).empty());
}

}  // namespace

int main() {
    reads_text_as_sounds();
    knows_particles();
    finds_words_that_sound_alike();
    writes_the_listed_form();
    scores_an_alias_by_its_sound();
    hears_a_final_consonant_before_a_particle();
    does_not_join_words_that_only_touch();
    prefers_the_longer_of_two_listed_words();
    does_not_depend_on_the_order_of_the_list();
    stays_quick_when_every_word_is_the_same();
    leaves_other_words_alone();
    keeps_the_closest_of_overlapping_spots();
    limits_the_number_of_candidates();
    fingerprints_the_content();
    std::puts("ok");
    return 0;
}
