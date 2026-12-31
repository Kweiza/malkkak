// 자주 쓰는 단어: 받아 적은 글에서 후보를 고르는 규칙. 모델 없이 돈다. 꼭 바꿀 후보(required)가
// 아니면 모델이 같은 음성에서 두 글을 견준 뒤에야 바뀐다(test_model.cpp).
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

// 점수와 상관없이 바꿀 후보가 딱 하나이고 그 글이 want 인가
bool must_offer(const Words & words, const std::string & text, const std::string & want) {
    return offers(words, text, want) && find(words, text)[0].required;
}

bool nothing_required(const Words & words, const std::string & text) {
    const auto found = find(words, text);
    return std::none_of(found.begin(), found.end(), [](const mg::WordCandidate & c) { return c.required; });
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
    CHECK(mg::fit_particle("을", "Zoom", "줌 회의") == "를" && mg::fit_particle("이다", "Slack", "피그마") == "이다");
}

// 앞말이 거기서 끝난 것이 분명한가: 뒤에 조사와 서술격뿐이고, 받침에도 맞는다
void knows_where_a_word_ends() {
    const auto ends = [](const char * word, std::vector<std::string> suffixes) {
        return std::all_of(suffixes.begin(), suffixes.end(), [&](const std::string & s) { return mg::ends_before(word, s); });
    };
    const auto goes_on = [](const char * word, std::vector<std::string> suffixes) {
        return std::none_of(suffixes.begin(), suffixes.end(), [&](const std::string & s) { return mg::ends_before(word, s); });
    };
    CHECK(ends("유남국장", { "", ".", "이", "을,", "께서는", "님께서", "들도", "만", "도", "으로", "대로", "이라고", "입니다.", "이었는데" }));
    CHECK(ends("김민아", { "가", "는", "와", "로", "라고", "이다", "이라고", "예요", "였는데", "나" }));
    CHECK(ends("김한결", { "로", "이", "과" }) && ends("QRMS", { "가", "은", "이", "로", "도", "용", "측에서", "입니다" }));
    // 로마자 뒤에 붙은 한글도 이름의 일부이기 쉽다: SK하이닉스, KB국민은행
    CHECK(goes_on("QRMS", { "s", "2", "2를", "-A", "시스템에서" }) && goes_on("SK", { "하이닉스는", "이노텍" }));
    CHECK(ends("HR팀", { "도", "만", "이" }));  // 로마자도 글자 수에 든다
    // 접미사와 용언은 앞말과 함께 다른 낱말이 된다: 신호 + 등, 국제 + 합의
    CHECK(goes_on("유남국장", { "등", "용", "측", "한", "합의", "했어요", "인", "란", "업", "s", "2", "가가" }));
    // 받침에 맞지 않으면 조사가 아니다: 총무과, 전문가, 한강로, 김하은
    CHECK(goes_on("총무", { "과에서", "은", "을", "이" }) && goes_on("전문", { "가", "는", "와" }) && goes_on("한강", { "로" }));
    // 두 글자 뒤의 한 글자 조사와 「대로」 는 낱말의 끝이기 쉽다: 제주도, 강남대로
    CHECK(goes_on("제주", { "도", "도에", "로" }) && goes_on("강남", { "대로", "만" }) && ends("강남", { "이", "에서", "까지" }));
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

// 발음 칸에 적은 글자 그대로 받아 적혔으면 모델이 그 말을 얼마나 믿든 바꾼다
void requires_what_an_alias_spells_out() {
    const Words name = { { "윤아 그룹장", { "유나 그룹짱", "유남국장" } } };
    CHECK(must_offer(name, "어제 유남국장이 말했다", "윤아 그룹장이"));
    CHECK(must_offer(name, "유남국장도 왔다", "윤아 그룹장도"));
    CHECK(must_offer(name, "그건 유남국장님께서 정한다", "윤아 그룹장님께서"));
    CHECK(must_offer(name, "저는 유남국장이라고 합니다", "윤아 그룹장이라고"));
    CHECK(must_offer(name, "담당은 유남국장입니다.", "윤아 그룹장입니다."));
    CHECK(must_offer(name, "「유남국장」, 맞나요", "「윤아 그룹장」,"));
    CHECK(must_offer(name, "유남 국장이 왔다", "윤아 그룹장이"));  // 빈칸은 따지지 않는다
    CHECK(must_offer({ { "윤아 그룹장", { "유남 국장" } } }, "유남국장이 왔다", "윤아 그룹장이"));
    CHECK(must_offer({ { "윤아 그룹장", { "윤아그룹장" } } }, "윤아그룹장이 왔다", "윤아 그룹장이"));

    // 조사는 발음이 아니라 적을 꼴에 맞춘다
    CHECK(must_offer({ { "윤미래", { "윤미렝" } } }, "윤미렝이 왔다", "윤미래가"));
    CHECK(must_offer({ { "QRML", { "QRMS" } } }, "QRMS가 느리다", "QRML이"));
    // 로마자나 숫자가 든 단어를 어떻게 읽는지는 적어 준 한글 발음이 더 잘 안다
    CHECK(must_offer({ { "KOSDAQ", { "코스닥" } } }, "코스닥이 올랐다", "KOSDAQ이"));
    CHECK(must_offer({ { "MP3", { "엠피쓰리" } } }, "엠피쓰리를 튼다", "MP3를"));
    CHECK(must_offer({ { "KB 지점장", { "케이비 소장님" } } }, "케이비 소장님은 왔다", "KB 지점장은"));
    CHECK(must_offer({ { "KB 대표", { "케이비 소장" } } }, "케이비 소장은 왔다", "KB 대표는"));

    // 한 단어에 짧은 발음과 긴 발음을 함께 적었으면 긴 것이 그 자리의 말이다
    const Words claude = { { "Claude Code", { "클로드", "클로드 코드" } } };
    CHECK(must_offer(claude, "요즘 클로드 코드를 쓴다", "Claude Code를"));
    CHECK(must_offer(claude, "요즘 클로드를 쓴다", "Claude Code를"));
    for (const mg::WordCandidate & c : find(claude, "그게 클로드 코드인 것 같다")) {
        CHECK(!c.required && c.n_words == 2);  // 「Claude Code 코드인」 이 되지 않는다
    }
    CHECK(must_offer({ { "김민준 씨", { "김민중", "김민중 씨" } } }, "김민중 씨가 왔다", "김민준 씨가"));
    // 다음 낱말의 앞부분까지 이어 읽어 긴 발음으로 보지 않는다. 조사까지 베껴 적은 것도 조사를 남긴다
    CHECK(must_offer({ { "윤아", { "유나", "유나가" } } }, "유나 가방을 샀다", "윤아"));
    CHECK(must_offer({ { "윤아", { "유나", "유나이" } } }, "유나 이사가 왔다", "윤아"));
    CHECK(must_offer({ { "윤아", { "유나", "유나가" } } }, "유나가 왔다", "윤아가"));
    CHECK(must_offer({ { "김민준", { "김민중", "김민중도" } } }, "김민중 도착했다", "김민준"));
    CHECK(must_offer({ { "김민준님", { "김민중", "김민중님" } } }, "김민중님이 왔다", "김민준님이"));
    CHECK(must_offer({ { "지피티", { "GPT", "GPT4" } } }, "GPT 40개", "지피티"));
    CHECK(must_offer({ { "김민준", { "김민중", "김민중이" } } }, "김민중 이 사람은", "김민준"));
    CHECK(must_offer({ { "윤아", { "유나", "유나이" } } }, "유나 이 사람은", "윤아"));
    // 조사가 아닌 것까지 적었으면 그것까지 바꾼다
    CHECK(must_offer({ { "인사부", { "HR", "HR팀" } } }, "HR팀이 왔다", "인사부가"));
    CHECK(must_offer({ { "윤아 그룹장", { "유남국장", "유남국장님" } } }, "유남국장님이 왔다", "윤아 그룹장이"));

    // 이름만 적어 주었는데 직함은 이미 적혀 있으면 겹쳐 적지 않는다
    const Words lead = { { "김민준 팀장", { "김민중" } } };
    CHECK(must_offer(lead, "어제 김민중 팀장이 말했다", "김민준 팀장이"));
    CHECK(must_offer(lead, "어제 김민중팀장이 말했다", "김민준 팀장이"));
    CHECK(must_offer(lead, "어제 김민중이 말했다", "김민준 팀장이"));
    CHECK(must_offer(lead, "어제 김민중 팀장님께서 말했다", "김민준 팀장님께서"));
    CHECK(nothing_required(lead, "어제 김민중 팀장급이 말했다"));  // 「팀장 팀장급」 이 되지 않는다
    CHECK(find({ { "김민준 팀장", { "김민준" } } }, "어제 김민준 팀장이 말했다").empty());
    CHECK(must_offer({ { "김아영 씨", { "김하영" } } }, "김하영 씨가 왔다", "김아영 씨가"));  // 발음의 소리가 하나 더 많다
    CHECK(must_offer({ { "Notion 페이지", { "노션" } } }, "노션 페이지를 연다", "Notion 페이지를"));
    CHECK(must_offer({ { "YouTube 채널", { "유튜브" } } }, "유튜브가 떴다", "YouTube 채널이"));
    // 발음이 단어를 다 읽은 것이면 뒤에 이어진 같은 글자는 다른 말이다
    CHECK(must_offer({ { "시즌 2", { "시즌투" } } }, "시즌투 2화를 봤다", "시즌 2"));
    CHECK(must_offer({ { "비타민 C", { "비타민씨" } } }, "비타민씨 CD를 샀다", "비타민 C"));
    CHECK(must_offer({ { "마케팅 팀", { "마켓팅 팀" } } }, "마켓팅 팀 팀장이 왔다", "마케팅 팀"));
    CHECK(must_offer({ { "마케팅 팀", { "마켓팅팀" } } }, "마켓팅팀 팀장이 왔다", "마케팅 팀"));

    // 적어 준 말 안에 단어가 들어 있다
    CHECK(must_offer({ { "국민은행", { "KB 국민은행" } } }, "어제 KB 국민은행에 갔다", "국민은행에"));
    // 글에서 문장부호까지 베껴 왔다
    CHECK(must_offer({ { "김민준 팀장", { "김민중 팀장." } } }, "김민중 팀장이 왔다", "김민준 팀장이"));
    CHECK(must_offer({ { "(주)한아테크", { "(주)하나테크" } } }, "그건 (주)하나테크에서 한다", "(주)한아테크에서"));
    CHECK(must_offer({ { "한아텍", { "(주)하나테크" } } }, "그건 (주)하나테크가 한다", "한아텍이"));
    CHECK(must_offer({ { "한아텍", { "하나테크(주)" } } }, "그건 하나테크(주)가 한다", "한아텍이"));
    CHECK(must_offer({ { "(주)한아텍", { "하나테크" } } }, "그 (하나테크)는 크다", "((주)한아텍)는"));

    // 단어와 소리가 같은 말도, 단어로도 등록한 말도 사람이 바꾸라고 적은 것이다
    CHECK(must_offer({ { "선미래", { "선미레" } } }, "선미레는 왔다", "선미래는"));
    CHECK(must_offer({ { "윤아 그룹장", { "유남국장" } }, { "유남국장", {} } }, "유남국장이 왔다", "윤아 그룹장이"));

    // 영문끼리. 마지막 글자만 다른 것은 영어의 활용처럼 보인다
    CHECK(must_offer({ { "QRMT", { "QRMS" } } }, "그 QRMS가 느리다", "QRMT가"));
    CHECK(must_offer({ { "QRMT", { "QRMS" } } }, "QRMS 를 켠다", "QRMT"));
    CHECK(must_offer({ { "QRMT", { "qrms" } } }, "QRMS를 켠다", "QRMT를"));
    CHECK(must_offer({ { "QBMS", { "QRMS" } } }, "그 QRMS는 느리다", "QBMS는"));
    CHECK(must_offer({ { "QRMT", { "QRM" } } }, "QRM도 켠다", "QRMT도"));
    CHECK(must_offer({ { "QRMT", { "QRMS" } } }, "QRMS용 자료", "QRMT용"));
    // 대문자로만 적으면 글자 이름으로 읽지만, 적어 준 글자는 같다
    for (const char * heard : { "SLACK", "Slack", "slack" }) {
        for (const char * alias : { "SLACK", "Slack", "slack" }) {
            CHECK(must_offer({ { "슬랙", { alias } } }, std::string(heard) + "이 느리다", "슬랙이"));
        }
    }
    CHECK(must_offer({ { "SLACK", { "Slack" } } }, "Slack이 느리다", "SLACK이"));
    CHECK(must_offer({ { "코스닥 지수", { "KOSDAQ" } } }, "KOSDAQ이 올랐다", "코스닥 지수가"));
    CHECK(must_offer({ { "노션 페이지", { "notion" } } }, "NOTION을 켠다", "노션 페이지를"));
    CHECK(must_offer({ { "노션 페이지", { "NOTION" } } }, "Notion을 켠다", "노션 페이지를"));
    CHECK(must_offer({ { "Figma", { "피그마" } } }, "피그마로 그린다", "Figma로"));
}

void leaves_the_rest_to_the_score() {
    const Words name = { { "윤아 그룹장", { "유남국장" } } };
    CHECK(nothing_required(name, "유난국장이 왔다") && !find(name, "유난국장이 왔다").empty());        // 소리만 비슷하다
    CHECK(nothing_required({ { "윤아 그룹장", {} } }, "유나 그룹장이 왔다"));                        // 발음에 적지 않았다
    CHECK(nothing_required({ { "유남국장", { "윤아 그룹장" } } }, "유남국장이 왔다"));               // 거꾸로 적었다
    // 더 긴 낱말의 앞부분이다. 조사처럼 생긴 끝도 받침에 맞지 않거나 짧은 말 뒤면 점수로 정한다
    CHECK(nothing_required({ { "송무", { "총무" } } }, "총무과에서 왔다") && nothing_required({ { "김화", { "김하" } } }, "김하은 씨"));
    CHECK(nothing_required({ { "정문", { "전문" } } }, "전문가가 말했다") && nothing_required({ { "재주", { "제주" } } }, "제주도에 갔다"));
    CHECK(nothing_required({ { "신효", { "신호" } } }, "신호등이 켜졌다"));
    CHECK(nothing_required({ { "국재", { "국제" } } }, "국제합의가 있었다"));
    CHECK(nothing_required({ { "김민아", { "김민" } } }, "김민한이 왔다"));
    CHECK(nothing_required({ { "QRMT", { "QRMS" } } }, "QRMS2를 켠다"));
    CHECK(nothing_required({ { "log", { "로그" } } }, "로그인 화면"));
    CHECK(nothing_required({ { "SKT", { "SK" } } }, "SK하이닉스는") && nothing_required({ { "KBS", { "KB" } } }, "KB국민은행"));
    CHECK(nothing_required({ { "S25", { "S24" } } }, "S24울트라") && nothing_required({ { "QRMT", { "QRM" } } }, "QRMS가"));
    // 짧은 말, 띄어 적혀 남남일 수 있는 말, 문장이 끝난 자리
    CHECK(nothing_required({ { "on", { "온" } } }, "온도 온이 온다"));
    CHECK(nothing_required({ { "준에", { "준" } } }, "준에 준이 온다"));
    CHECK(nothing_required({ { "이정돈", { "이정도" } } }, "이 정도는 괜찮다"));
    CHECK(find({ { "윤아 그룹장", { "유남국장" } } }, "이름은 유남. 국장이 왔다").empty());
    // 이미 등록한 꼴의 일부다
    CHECK(find({ { "윤아 그룹장", { "그룹장" } } }, "윤아 그룹장이 왔다").empty());
}

void settles_what_overlaps_a_required_one() {
    const auto texts = [](const Words & words, const std::string & text) {
        std::vector<std::string> out;
        for (const mg::WordCandidate & c : find(words, text)) {
            out.push_back((c.required ? "!" : "") + c.text);
        }
        return out;
    };
    using Texts = std::vector<std::string>;
    // 둘 다 그대로 적혀 있으면 긴 것만
    CHECK(texts({ { "Claude", { "클로드" } }, { "Claude Code", { "클로드 코드" } } }, "클로드 코드를 쓴다") == Texts{ "!Claude Code를" });
    // 소리로 찾은 더 긴 말은 점수가 되면 이기고, 안 되면 그대로 적힌 말이 바뀐다
    CHECK(texts({ { "Claude", { "클로드" } }, { "클로드코드", {} } }, "클로드 코드를 쓴다") == (Texts{ "!Claude", "클로드코드를" }));
    CHECK(texts({ { "윤아 그룹장", { "그룹장" } } }, "유나 그룹장이 왔다") == (Texts{ "!윤아 그룹장이", "윤아 그룹장이" }));
    // 같은 단어로 조사까지 삼키지는 않는다
    CHECK(texts({ { "슬랙", { "SLACK" } } }, "SLACK이 느리다") == Texts{ "!슬랙이" });
    // 그 자리를 다 덮지 못하는 말은 끼어들지 않는다
    CHECK(texts({ { "윤아 그룹장", { "유남국장" } }, { "유난국장", {} } }, "유남국장이 왔다") == Texts{ "!윤아 그룹장이" });
    // 같은 말을 두 단어에 적었으면 둘 다 내고 점수로 고른다
    CHECK(texts({ { "윤아", { "유남국장" } }, { "윤하", { "유남국장" } } }, "유남국장이 왔다").size() == 2);
    // 후보가 많아도 밀리지 않는다
    std::string many;
    for (int i = 0; i < 100; ++i) {
        many += "지피유 ";
    }
    const auto found = find({ { "GPU", {} }, { "윤아 그룹장", { "유남국장" } } }, many + "유남국장이");
    CHECK(found.size() == 64 && found[0].required && found[0].text == "윤아 그룹장이");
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
    knows_where_a_word_ends();
    finds_words_that_sound_alike();
    writes_the_listed_form();
    scores_an_alias_by_its_sound();
    requires_what_an_alias_spells_out();
    leaves_the_rest_to_the_score();
    settles_what_overlaps_a_required_one();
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
