// SPEC 7 의 상황마다 하나씩. ctest 가 이름으로 하나씩 부른다.
#include <algorithm>
#include <cstring>
#include <map>

#include "scenario.h"

namespace {

using Speakers = std::vector<int>;
constexpr int kUnknown = MG_ALIGN_SPEAKER_UNKNOWN;

// 짧은 맞장구가 앞뒤 사람의 말에 묻히지 않는다.
void backchannel() {
    for (const char* reply : {"응.", "네.", "아.", "맞아요.", "응", "네", "아", "맞아요"}) {
        Scenario s(4000);
        s.voice(0, 200, 1500).voice(1, 1600, 1800).voice(0, 1900, 3200);
        s.word("그래서", 200, 700).word("이번에는", 700, 1480);
        s.word(reply, 1610, 1790);
        s.word("일정을", 1900, 2500).word("늦추죠.", 2500, 3200);
        const Outcome out = s.run();
        CHECK(out.speakers() == (Speakers{0, 0, 1, 0, 0}));
        CHECK(out.utterances.size() == 3);
        CHECK(!out.words[2].uncertain);
    }
}

// 0번이 말하는 도중에 1번이 한마디 겹친 자리에 text 가 전사됐을 때.
Outcome speak_over(const char* before, const char* text) {
    Scenario s(5000);
    s.voice(0, 0, 4500).voice(1, 2000, 2300);
    s.word("이번", 0, 700).word("일정은", 700, 1400).word(before, 1400, 2000);
    s.word(text, 2000, 2300);
    s.word("그래서", 2300, 3200).word("걱정입니다.", 3200, 4500);
    return s.run();
}

// 겹친 맞장구는 그 순간에만 말한 사람의 것이다. 맞장구가 아닌 단어는 이어 말하던 사람의 것이다.
void backchannel_over_speech() {
    for (const char* reply : {"네,", "응", "아.", "맞아요.", "Yeah,", "mm-hmm."}) {
        const Outcome out = speak_over("빠듯해요.", reply);
        CHECK(out.speakers() == (Speakers{0, 0, 0, 1, 0, 0}));
        CHECK(out.words[3].overlapped && out.words[3].other_speaker == 0);
    }
    for (const char* ordinary : {"많이", "네모난", "아직"}) {
        const Outcome out = speak_over("빠듯해요.", ordinary);
        CHECK(out.speakers() == (Speakers{0, 0, 0, 0, 0, 0}));
        CHECK(out.words[3].overlapped && out.words[3].other_speaker == 1);
    }
}

// 문장 한가운데에 겹친 맞장구는 누구 말인지 뚜렷하지 않다. 확정하지 않고 두 사람을 모두 남긴다.
void backchannel_inside_sentence() {
    const Outcome out = speak_over("조금", "네");
    CHECK(out.words[3].uncertain && out.words[3].overlapped);
    CHECK(out.words[3].speaker + out.words[3].other_speaker == 1);
    for (size_t i : {0u, 1u, 2u, 4u, 5u}) CHECK(out.words[i].speaker == 0 && !out.words[i].uncertain);
}

// 문장부호 없이 화자가 바뀌어도 그 자리에서 나눈다.
void change_inside_sentence() {
    Scenario s(4000);
    s.voice(2, 0, 1500).voice(5, 1500, 3000);
    s.word("그러면", 0, 500).word("다음", 500, 1000).word("주에", 1000, 1500);
    s.word("하는", 1500, 2000).word("걸로", 2000, 2500).word("하죠", 2500, 3000);
    const Outcome out = s.run();
    CHECK(out.speakers() == (Speakers{2, 2, 2, 5, 5, 5}));
    CHECK(out.utterances.size() == 2 && out.utterances[1].start_ms == 1500);
}

// 화자 전환 경계가 단어 안쪽으로 조금 들어와도 단어는 더 많이 말한 쪽의 것이다.
void change_near_word_edge() {
    Scenario s(3000);
    s.voice(0, 0, 1080).voice(1, 1080, 2500);
    s.word("그건", 0, 500).word("아니고", 500, 1000).word("제가", 1000, 1500).word("할게요", 1500, 2500);
    CHECK(s.run().speakers() == (Speakers{0, 0, 1, 1}));
}

// 말을 끊고 들어온 사람과, 끊긴 뒤 이어 간 사람을 가른다. 겹친 단어는 표시한다.
void interruption() {
    Scenario s(6000);
    s.voice(0, 0, 2000).voice(1, 1700, 3000).voice(0, 3100, 4500);
    s.word("제가", 0, 500).word("보기에는", 500, 1200).word("이게", 1200, 1650).word("조금", 1700, 2000);
    s.word("잠깐만요", 2050, 2600).word("그건", 2600, 3000);
    s.word("끝까지", 3100, 3700).word("들어보세요", 3700, 4500);
    const Outcome out = s.run();
    const Speakers speakers = out.speakers();
    CHECK((Speakers{speakers.begin(), speakers.begin() + 3}) == (Speakers{0, 0, 0}));
    CHECK((Speakers{speakers.begin() + 4, speakers.end()}) == (Speakers{1, 1, 0, 0}));
    CHECK(out.words[3].overlapped);
    CHECK(out.words[3].speaker == 0 || out.words[3].speaker == 1);
    CHECK(out.words[3].other_speaker == 1 - out.words[3].speaker);
    for (size_t i : {0u, 1u, 2u, 4u, 5u, 6u, 7u}) CHECK(!out.words[i].overlapped);
}

// 내내 겹쳐 말하면 어느 쪽인지 알 근거가 없다. 단어를 늘리지 않고 불확실로 둔다.
void overlap_without_evidence() {
    Scenario s(3000);
    s.voice(3, 0, 3000).voice(4, 0, 3000);
    s.word("동시에", 0, 1000).word("말하는", 1000, 2000).word("중", 2000, 3000);
    const Outcome out = s.run();
    for (const auto& w : out.words) {
        CHECK(w.overlapped && w.uncertain);
        CHECK(w.speaker + w.other_speaker == 7 && w.speaker != w.other_speaker);
    }
}

// 오래 쉰 뒤 같은 사람이 다시 말하면 화자는 같고 발화만 나뉜다.
void same_speaker_after_silence() {
    Scenario s(20000);
    s.voice(1, 0, 1000).voice(1, 15000, 16000);
    s.word("시작하죠.", 0, 1000).word("다시", 15000, 15400).word("보면", 15400, 16000);
    const Outcome out = s.run();
    CHECK(out.speakers() == (Speakers{1, 1, 1}));
    CHECK(out.utterances.size() == 2 && out.utterances[1].first_word == 1);
}

// 길이가 0 인 단어도 그 자리의 화자를 얻는다.
void zero_length_word() {
    Scenario s(3000);
    s.voice(0, 0, 1000).voice(1, 1100, 1300).voice(0, 1400, 2500);
    s.word("이거", 0, 1000).word("네", 1200, 1200).word("맞나요?", 1400, 2500);
    CHECK(s.run().speakers() == (Speakers{0, 1, 0}));
}

// 끝이 무음을 지나 다른 사람의 말까지 늘어나도 시작 쪽의 화자를 따른다. 쉰 시간도 가려지지 않는다.
void word_stretched_over_silence() {
    Scenario s(12000);
    s.voice(0, 0, 900).voice(1, 1400, 2900).voice(0, 6000, 7000);
    s.word("그렇게", 0, 500).word("하시죠.", 500, 5900).word("다음은", 6000, 7000);
    const Outcome out = s.run();
    CHECK(out.speakers() == (Speakers{0, 0, 0}));
    CHECK(!out.words[1].overlapped && !out.words[1].uncertain);
    CHECK(out.utterances.size() == 2 && out.utterances[0].end_ms == 900);
}

// 2초 넘게 실제로 이어 말한 단어는 끝을 당기지 않는다. 뒤 단어와의 사이도 쉰 것으로 보지 않는다.
void long_spoken_word() {
    Scenario s(7000);
    s.voice(0, 0, 6000);
    s.word("음", 0, 5000).word("그러니까", 5000, 6000);
    const Outcome out = s.run();
    CHECK(out.utterances.size() == 1 && out.utterances[0].end_ms == 6000);
}

// 단어 경계가 프레임 경계와 어긋나도 끝까지 말한 단어의 끝은 그대로다.
void coarse_frames() {
    mg_align_config config;
    mg_align_default_config(&config);
    config.frame_us = 80000;
    const mg_align_word word = {"네", 130, 239};
    std::vector<float> probs(static_cast<size_t>(10 * config.n_speakers), 0.0f);
    for (size_t i = 0; i < 10; ++i) probs[i * static_cast<size_t>(config.n_speakers) + 2] = 0.9f;
    mg_align_session* session = nullptr;
    mg_align_result* result = nullptr;
    CHECK(mg_align_open(&config, &word, 1, &session) == MG_ALIGN_OK);
    CHECK(mg_align_push_frames(session, 0, probs.data(), 10) == MG_ALIGN_OK);
    CHECK(mg_align_finish(session, &result) == MG_ALIGN_OK);
    CHECK(mg_align_result_word(result, 0)->speaker == 2);
    CHECK(mg_align_result_utterance(result, 0)->end_ms == 239);
    mg_align_result_free(result);
    mg_align_close(session);
}

// 전환 값이 가장 커도 확신 정도는 늘 0~1 의 수다.
void largest_switch_cost() {
    Scenario s(80000);
    s.config.switch_cost = 20;
    s.voice(0, 0, 40000).voice(1, 40000, 80000);
    for (int64_t t = 0; t < 80000; t += 200) s.word("말", t, t + 200);
    const Outcome out = s.run();
    for (const auto& w : out.words) CHECK(w.confidence >= 0 && w.confidence <= 1);
    CHECK(out.words.front().speaker == 0 && out.words.back().speaker == 1);
}

// 화자 분리가 아무도 말하지 않는다고 본 단어: 붙어 있는 앞뒤가 한 사람이면 그 사람이되 불확실로 둔다.
void no_speech_between_same_speaker() {
    Scenario s(3000);
    s.voice(0, 0, 1000).voice(0, 1300, 2300);
    s.word("그", 0, 1000).word("뭐", 1050, 1250).word("있잖아요", 1300, 2300);
    const Outcome out = s.run();
    CHECK(out.speakers() == (Speakers{0, 0, 0}));
    CHECK(out.words[1].uncertain && !out.words[0].uncertain && !out.words[2].uncertain);
}

// 앞뒤에도 근거가 없으면 화자를 지어내지 않는다.
void no_evidence_at_all() {
    Scenario s(30000);
    s.voice(0, 0, 1000).voice(1, 29000, 30000);
    s.word("네.", 0, 1000).word("음", 15000, 15200).word("그래요", 29000, 30000);
    const Outcome out = s.run();
    CHECK(out.speakers() == (Speakers{0, kUnknown, 1}));
    CHECK(out.words[1].uncertain && out.words[1].confidence == 0);
    CHECK(out.utterances.size() == 3);
}

// 확률이 단어보다 먼저 끝나도 있는 만큼으로 정하고 나머지는 모른다고 한다.
void frames_end_early() {
    Scenario s(1000);
    s.voice(0, 0, 1000);
    s.word("여기까지", 0, 900).word("끊긴", 9000, 9500).word("뒤", 9500, 9500);
    CHECK(s.run().speakers() == (Speakers{0, kUnknown, kUnknown}));
}

// 확률을 어떻게 나눠 넣어도 결과가 비트까지 같다.
void chunk_sizes() {
    Scenario s(60000);
    for (int64_t t = 0; t + 700 < 60000; t += 700) {
        const int speaker = static_cast<int>(t / 700 * 7 % 5);
        s.voice(speaker, t, t + 650, 0.6f + 0.05f * static_cast<float>(speaker));
        if (t % 2100 == 0) s.voice((speaker + 1) % 8, t + 300, t + 900, 0.8f);
        s.word("말", t + 20, t + 300).word("끝.", t + 300, t % 1400 == 0 ? t + 300 : t + 690);
    }
    const Outcome whole = s.run();
    for (size_t chunk : {1u, 7u, 160u, 999u, 4096u, 4097u}) {
        const Outcome parts = s.run(chunk);
        CHECK(std::memcmp(parts.words.data(), whole.words.data(), whole.words.size() * sizeof whole.words[0]) == 0);
        CHECK(parts.utterances.size() == whole.utterances.size());
        CHECK(std::memcmp(parts.utterances.data(), whole.utterances.data(),
                          whole.utterances.size() * sizeof whole.utterances[0]) == 0);
    }
}

// 단어가 하나도 없는 녹음.
void no_words() {
    const Outcome out = Scenario(1000).voice(0, 0, 1000).run();
    CHECK(out.words.empty() && out.utterances.empty());
}

}  // namespace

int main(int argc, char** argv) {
    const std::map<std::string, void (*)()> cases = {
        {"backchannel", backchannel},
        {"backchannel_over_speech", backchannel_over_speech},
        {"backchannel_inside_sentence", backchannel_inside_sentence},
        {"change_inside_sentence", change_inside_sentence},
        {"change_near_word_edge", change_near_word_edge},
        {"interruption", interruption},
        {"overlap_without_evidence", overlap_without_evidence},
        {"same_speaker_after_silence", same_speaker_after_silence},
        {"zero_length_word", zero_length_word},
        {"word_stretched_over_silence", word_stretched_over_silence},
        {"long_spoken_word", long_spoken_word},
        {"coarse_frames", coarse_frames},
        {"largest_switch_cost", largest_switch_cost},
        {"no_speech_between_same_speaker", no_speech_between_same_speaker},
        {"no_evidence_at_all", no_evidence_at_all},
        {"frames_end_early", frames_end_early},
        {"chunk_sizes", chunk_sizes},
        {"no_words", no_words},
    };
    CHECK(argc == 2 && cases.count(argv[1]) == 1);
    cases.at(argv[1])();
    return 0;
}
