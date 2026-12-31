// 밖의 encoder 에 무엇을 언제 묶어 보내는지(패치 0007, 0008 의 HostEncoder)를 모델 없이 본다.
// 조각마다 시작 샘플을 이름 삼아 mel 에 적어 보내고, 부른 쪽이 놓아줄 때까지 부름을 붙잡아 둔다.
#include "check.h"
#include "host_encoder.h"

#include <atomic>
#include <chrono>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

using namespace transcribe::cohere_v2;

namespace {

constexpr int  kSpan = 16000;
constexpr auto kTick = std::chrono::milliseconds(1);

struct Host {
    std::mutex               lock;
    std::vector<std::string> calls;         // 부름마다 든 조각의 이름
    std::atomic<int>         started{ 0 };  // calls 의 수
    std::atomic<int>         allowed{ 0 };  // 이만큼의 부름까지 돌아가도 된다
    std::atomic<int>         ended{ 0 };
    std::atomic<int>         fail_at{ -1 };

    std::string call(int i) {
        const std::lock_guard<std::mutex> hold(lock);
        return calls.at(static_cast<size_t>(i));
    }
    // 부름이 n 번이 될 때까지 기다리고, 조금 더 있어도 늘지 않는지 본다.
    void settle(int n) {
        while (started < n) {
            std::this_thread::sleep_for(kTick);
        }
        std::this_thread::sleep_for(20 * kTick);
        CHECK(started == n);
    }
};

bool encode(const transcribe_encoder_piece * pieces, int32_t n, bool (*should_stop)(void *), void * stop, void * user_data) {
    Host &      host = *static_cast<Host *>(user_data);
    std::string names;
    for (int32_t i = 0; i < n; ++i) {
        names += (i > 0 ? " " : "") + std::to_string(static_cast<int>(pieces[i].mel[0]));
        static_cast<float *>(pieces[i].encoded)[0] = pieces[i].mel[0];
    }
    {
        const std::lock_guard<std::mutex> hold(host.lock);
        host.calls.push_back(names);
    }
    const int turn = host.started.fetch_add(1);
    while (host.allowed <= turn && !should_stop(stop)) {
        std::this_thread::sleep_for(kTick);
    }
    const bool ok = turn != host.fail_at && !should_stop(stop);
    ++host.ended;
    return ok;
}

ChunkSpan span(int name) {
    return { static_cast<size_t>(name) * kSpan, static_cast<size_t>(name + 1) * kSpan };
}

// 조각 0 .. n-1 을 batch 개씩 보내는 것.
struct Queue {
    Host        host;
    HostLine    line;
    HostEncoder encoder;

    Queue(int n, int batch) :
        encoder({ encode, &host, batch, false }, 1, spans(n),
                [](const ChunkSpan & s, HostEncoded & out) {
                    out.mel     = { static_cast<float>(s.start / kSpan), 0.0f };
                    out.n_mels  = 1;
                    out.n_valid = 1;
                    out.n_rows  = 1;
                },
                line) {}

    static std::vector<ChunkSpan> spans(int n) {
        std::vector<ChunkSpan> all;
        for (int i = 0; i < n; ++i) {
            all.push_back(span(i));
        }
        return all;
    }
    // n 번째까지의 부름을 놓아주고, 그 묶음이 HostEncoder 로 돌아갈 때까지 기다린다.
    void finish(int n) {
        host.allowed = n;
        while (host.ended < n) {
            std::this_thread::sleep_for(kTick);
        }
        const std::lock_guard<std::mutex> hold(line.turn);  // 묶음 스레드가 끝까지 쥐고 있다
        std::this_thread::sleep_for(50 * kTick);
    }
    // index 번째를 받는다. 이름이 name 이어야 한다.
    void take(size_t index, int name) {
        HostEncoded out;
        CHECK(encoder.take(index, [] { return false; }, out) == TRANSCRIBE_OK);
        CHECK(out.read(HostEncoded::Encoded, false).at(0) == static_cast<float>(name));
    }
    transcribe_status status(size_t index) {
        HostEncoded out;
        return encoder.take(index, [] { return false; }, out);
    }
};

void one_batch_runs_ahead() {
    Queue q(7, 3);
    q.host.settle(0);
    q.host.allowed = 1;
    q.take(0, 0);
    q.host.settle(2);
    CHECK(q.host.call(0) == "0 1 2" && q.host.call(1) == "3 4 5");
    q.finish(2);  // 앞서 돌던 것이 끝나도 그 묶음을 풀기 전에는 다음 것을 보내지 않는다
    q.take(1, 1);
    q.take(2, 2);
    q.host.settle(2);
    q.take(3, 3);
    q.host.settle(3);
    CHECK(q.host.call(2) == "6");
    q.finish(3);
    q.take(4, 4);
    q.take(5, 5);
    q.take(6, 6);
    q.host.settle(3);
}

void added_spans_ride_on_the_next_batch() {
    Queue q(8, 2);  // 더한 것의 차례는 8 부터다
    q.host.allowed = 1;
    q.take(0, 0);
    q.host.settle(2);  // 2 3 은 이미 갔다
    q.encoder.add(span(100));
    q.encoder.add(span(101));
    q.encoder.add(span(102));
    q.finish(2);
    CHECK(!q.encoder.due(8));
    q.take(1, 1);
    q.host.settle(2);  // 앞의 묶음이 끝났어도 더한 것만 따로 보내지 않는다
    q.take(2, 2);
    q.host.settle(3);
    CHECK(q.host.call(2) == "4 5 100 101");  // 조각의 묶음은 그대로고 그 위에 모두 batch 의 두 배까지 얹힌다
    CHECK(!q.encoder.due(8));
    q.finish(3);
    CHECK(q.encoder.due(8) && q.encoder.due(9) && !q.encoder.due(10));
    q.take(8, 100);
    q.take(9, 101);
    q.take(3, 3);
    q.host.settle(3);
    q.take(4, 4);
    q.host.settle(4);
    CHECK(q.host.call(3) == "6 7 102");
}

void at_the_end_neither_side_idles() {
    Queue q(4, 4);
    q.host.allowed = 1;
    q.take(0, 0);
    q.encoder.add(span(100));
    q.take(1, 1);  // 보낼 조각이 더 없으니 모으지 않고 바로 부른다
    q.host.settle(2);
    CHECK(q.host.call(1) == "100");
    q.encoder.add(span(101));
    q.finish(2);
    CHECK(!q.encoder.due(4));  // 돌아왔지만 마지막 묶음을 기다리는 동안 풀게 남겨 둔다
    q.host.settle(2);          // due 는 아무것도 시작하지 않는다
    q.take(2, 2);
    q.host.settle(3);
    CHECK(q.host.call(2) == "101");
    q.encoder.add(span(102));
    q.finish(3);
    q.take(3, 3);  // 마지막 조각은 금방 풀린다. 거기서 나올 것까지 모은다
    q.host.settle(3);
    q.encoder.add(span(103));
    CHECK(q.encoder.due(4) && q.encoder.due(5) && !q.encoder.due(6));
    q.take(4, 100);  // 이것을 푸는 동안 남은 것이 한 번에 돈다
    q.host.settle(4);
    CHECK(q.host.call(3) == "102 103");
    q.finish(4);
    q.take(5, 101);
    q.take(6, 102);
    q.take(7, 103);
    q.host.settle(4);
}

void a_failure_ends_what_was_not_back() {
    Queue q(4, 2);
    q.host.fail_at = 1;
    q.host.allowed = 1;
    q.take(0, 0);
    q.encoder.add(span(100));
    q.finish(2);
    CHECK(q.encoder.due(4));  // 기다릴 것이 없다
    q.take(1, 1);             // 앞 묶음에서 온 것은 그대로 쓴다
    CHECK(q.status(2) == TRANSCRIBE_ERR_BACKEND && q.status(4) == TRANSCRIBE_ERR_BACKEND);
    q.host.settle(2);  // 실패한 뒤에는 더 부르지 않는다
}

void leaving_stops_the_batch_in_flight() {
    HostEncoded out;
    Queue       q(4, 2);
    q.host.allowed = 1;
    q.take(0, 0);
    q.host.settle(2);
    q.encoder.add(span(100));
    CHECK(q.encoder.take(4, [] { return true; }, out) == TRANSCRIBE_ERR_ABORTED);
    CHECK(!q.line.stop);
    // 소멸자가 should_stop 을 세우고 기다린다. 아니면 여기서 끝나지 않는다.
}

}  // namespace

int main() {
    one_batch_runs_ahead();
    added_spans_ride_on_the_next_batch();
    at_the_end_neither_side_idles();
    a_failure_ends_what_was_not_back();
    leaving_stops_the_batch_in_flight();
    std::puts("ok");
    return 0;
}
