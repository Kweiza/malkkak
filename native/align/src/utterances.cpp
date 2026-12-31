#include "utterances.h"

#include <algorithm>

namespace mg::align {

std::vector<mg_align_utterance> group_utterances(const std::vector<WordTiming>& words,
                                                 const std::vector<Evidence>& evidence,
                                                 const std::vector<mg_align_word_speaker>& speakers,
                                                 const mg_align_config& config) {
    std::vector<mg_align_utterance> out;
    for (size_t i = 0; i < words.size(); ++i) {
        const bool continues = !out.empty() && out.back().speaker == speakers[i].speaker &&
                               words[i].start_ms - out.back().end_ms < config.utterance_gap_ms;
        if (!continues) {
            mg_align_utterance next{};
            next.speaker = speakers[i].speaker;
            next.first_word = static_cast<int32_t>(i);
            next.start_ms = words[i].start_ms;
            next.end_ms = words[i].start_ms;
            out.push_back(next);
        }
        mg_align_utterance& utterance = out.back();
        ++utterance.word_count;
        utterance.uncertain_words += speakers[i].uncertain;
        utterance.overlapped_words += speakers[i].overlapped;
        utterance.end_ms = std::max(utterance.end_ms, evidence[i].end_ms);
    }
    return out;
}

}  // namespace mg::align
