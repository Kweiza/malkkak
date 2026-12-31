#include "check.h"
#include "pcm_source.h"

#include <unistd.h>
#if defined(__linux__)
#include <fcntl.h>
#include <linux/magic.h>
#include <sys/mman.h>
#include <sys/vfs.h>
#endif

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <limits>
#include <string>
#include <vector>

namespace fs = std::filesystem;

namespace {

using Bytes = std::vector<uint8_t>;

void put16(Bytes & out, uint32_t v) {
    out.push_back(static_cast<uint8_t>(v));
    out.push_back(static_cast<uint8_t>(v >> 8));
}

void put32(Bytes & out, uint32_t v) {
    put16(out, v & 0xFFFF);
    put16(out, v >> 16);
}

void put_text(Bytes & out, const char * text) {
    out.insert(out.end(), text, text + 4);
}

struct Wav {
    uint16_t format      = 1;
    uint16_t bits        = 16;
    uint16_t channels    = 1;
    uint32_t rate        = 16000;
    uint32_t data_length = 0;  // 0 이면 실제 길이
    bool     unset       = false;
    bool     odd_chunk   = false;
    Bytes    data;
};

Bytes build(const Wav & wav) {
    Bytes out;
    put_text(out, "RIFF");
    put32(out, 0);
    put_text(out, "WAVE");
    if (wav.odd_chunk) {
        put_text(out, "LIST");
        put32(out, 3);
        out.insert(out.end(), { 'a', 'b', 'c', 0 });  // 홀수 길이 뒤의 채움 바이트
    }
    put_text(out, "fmt ");
    put32(out, 16);
    put16(out, wav.format);
    put16(out, wav.channels);
    put32(out, wav.rate);
    put32(out, wav.rate * wav.channels * wav.bits / 8);
    put16(out, static_cast<uint32_t>(wav.channels * wav.bits / 8));
    put16(out, wav.bits);
    put_text(out, "data");
    put32(out, wav.unset ? wav.data_length : static_cast<uint32_t>(wav.data.size()));
    out.insert(out.end(), wav.data.begin(), wav.data.end());
    return out;
}

class TempDir {
public:
    TempDir() : path_(fs::temp_directory_path() / ("mg-asr-test-" + std::to_string(::getpid()))) {
        fs::create_directories(path_);
    }
    ~TempDir() { fs::remove_all(path_); }

    std::string write(const char * name, const Bytes & bytes) const {
        const fs::path file = path_ / name;
        std::ofstream(file, std::ios::binary)
            .write(reinterpret_cast<const char *>(bytes.data()), static_cast<std::streamsize>(bytes.size()));
        return file.string();
    }

    std::string path() const { return path_.string(); }

private:
    fs::path path_;
};


Bytes pcm16(std::initializer_list<int> samples) {
    Bytes out;
    for (const int s : samples) {
        put16(out, static_cast<uint32_t>(s) & 0xFFFF);
    }
    return out;
}

Bytes float32(std::initializer_list<float> samples) {
    Bytes out;
    for (const float s : samples) {
        uint32_t raw;
        std::memcpy(&raw, &s, sizeof raw);
        put32(out, raw);
    }
    return out;
}

std::vector<float> read_all(const mg::PcmSource & source) {
    std::vector<float> pcm(static_cast<size_t>(source.size()));
    CHECK(source.read(0, source.size(), pcm.data()));
    return pcm;
}

#if defined(__linux__)
// 파일 가운데 지금 메모리(페이지 캐시)에 있는 바이트.
int64_t cached_bytes(const std::string & path) {
    const int fd = ::open(path.c_str(), O_RDONLY | O_CLOEXEC);
    CHECK(fd >= 0);
    const auto bytes = static_cast<size_t>(fs::file_size(path));
    void *     view  = ::mmap(nullptr, bytes, PROT_READ, MAP_SHARED, fd, 0);
    CHECK(view != MAP_FAILED);
    const auto                 page = static_cast<size_t>(::sysconf(_SC_PAGESIZE));
    std::vector<unsigned char> pages((bytes + page - 1) / page);
    CHECK(::mincore(view, bytes, pages.data()) == 0);
    ::munmap(view, bytes);
    ::close(fd);
    const auto in_memory = std::count_if(pages.begin(), pages.end(), [](unsigned char state) { return (state & 1) != 0; });
    return static_cast<int64_t>(in_memory) * static_cast<int64_t>(page);
}

// 메모리에 있는 폴더(tmpfs)에서는 페이지를 뺄 수 없다.
bool in_memory_only(const std::string & dir) {
    struct statfs info {};
    return ::statfs(dir.c_str(), &info) == 0 && info.f_type == TMPFS_MAGIC;
}

// 긴 음성을 앞에서부터 조각마다 읽는 동안 지나간 자리가 메모리에 쌓이지 않는다. 폰에서 이것이 쌓이면 뒤의 앱이
// 밀려난다. Android 도 이 갈래다.
void check_reading_leaves_nothing(const std::string & path) {
    constexpr int64_t kPiece = 35 * mg::kSampleRate;
    const int         fd     = ::open(path.c_str(), O_RDONLY | O_CLOEXEC);
    CHECK(fd >= 0 && ::fsync(fd) == 0);
    CHECK(::posix_fadvise(fd, 0, 0, POSIX_FADV_DONTNEED) == 0);
    ::close(fd);
    const int64_t before = cached_bytes(path);
    CHECK(before < static_cast<int64_t>(fs::file_size(path)) / 10);  // 비울 수 있는 파일 시스템이다

    mg::PcmSource source;
    CHECK(source.open(path) == mg::PcmStatus::ok);
    CHECK(cached_bytes(path) <= before + (1 << 18));  // 여는 것만으로는 음성을 읽지 않는다
    std::vector<float> piece(static_cast<size_t>(kPiece));
    for (int64_t at = 0; at + kPiece <= source.size(); at += kPiece) {
        CHECK(source.read(at, kPiece, piece.data()));
        CHECK(cached_bytes(path) <= before + (1 << 20));
    }
    std::ifstream in(path, std::ios::binary);  // 그냥 읽으면 올라온다: 정말 재고 있다
    const Bytes   whole{ std::istreambuf_iterator<char>(in), std::istreambuf_iterator<char>() };
    CHECK(cached_bytes(path) > static_cast<int64_t>(whole.size()) / 2);
}
#endif

}  // namespace

int main() {
    const TempDir   dir;
    const auto      open = [&](mg::PcmSource & source, const char * name, const Wav & wav) {
        return source.open(dir.write(name, build(wav)));
    };

    {  // 16bit mono, data 앞에 홀수 길이 덩어리
        Wav wav;
        wav.odd_chunk = true;
        wav.data      = pcm16({ 0, 16384, -32768, 32767 });
        mg::PcmSource source;
        CHECK(open(source, "s16.wav", wav) == mg::PcmStatus::ok);
        CHECK(read_all(source) == (std::vector<float>{ 0.0f, 0.5f, -1.0f, 32767.0f / 32768.0f }));
        float middle[2];
        CHECK(source.read(1, 2, middle) && middle[0] == 0.5f && middle[1] == -1.0f);
        CHECK(source.read(4, 0, middle));
    }
    {  // 여러 채널은 평균
        Wav wav;
        wav.channels = 2;
        wav.data     = pcm16({ 16384, 0, -16384, -16384 });
        mg::PcmSource source;
        CHECK(open(source, "stereo.wav", wav) == mg::PcmStatus::ok);
        CHECK(read_all(source) == (std::vector<float>{ 0.25f, -0.5f }));
    }
    {  // 24bit 음수 부호
        Wav wav;
        wav.bits = 24;
        wav.data = { 0x00, 0x00, 0x40, 0x00, 0x00, 0x80 };
        mg::PcmSource source;
        CHECK(open(source, "s24.wav", wav) == mg::PcmStatus::ok);
        CHECK(read_all(source) == (std::vector<float>{ 0.5f, -1.0f }));
    }
    {  // float32 는 값 그대로다
        Wav wav;
        wav.format = 3;
        wav.bits   = 32;
        wav.data   = float32({ 0.125f, -0.75f, 1.0f, -0.0f });
        mg::PcmSource source;
        CHECK(open(source, "f32.wav", wav) == mg::PcmStatus::ok);
        const std::vector<float> pcm = read_all(source);
        CHECK(pcm == (std::vector<float>{ 0.125f, -0.75f, 1.0f, -0.0f }) && std::signbit(pcm[3]));
    }
    for (const uint32_t length : { 0u, 0xFFFFFFFFu }) {  // 마무리되지 않은 녹음
        Wav wav;
        wav.unset       = true;
        wav.data_length = length;
        wav.data        = pcm16({ 1, 2, 3, 4, 5 });
        mg::PcmSource source;
        CHECK(open(source, "unfinished.wav", wav) == mg::PcmStatus::ok);
        CHECK(source.size() == 5);
    }
    {  // 한 번에 읽는 크기(65,536 프레임)를 여러 번 넘는 길이. 아무 자리나, 앞으로 돌아가서도 읽는다
        constexpr uint32_t kSamples = 5'000'000;
        const auto         sample   = [](uint32_t i) { return static_cast<uint16_t>(i * 7919u); };
        const auto         value    = [&](int64_t i) {
            return static_cast<float>(static_cast<int16_t>(sample(static_cast<uint32_t>(i)))) / 32768.0f;
        };
        Wav wav;
        for (uint32_t i = 0; i < kSamples; ++i) {
            put16(wav.data, sample(i));
        }
        mg::PcmSource source;
        CHECK(open(source, "minutes.wav", wav) == mg::PcmStatus::ok);
        CHECK(source.size() == kSamples);
        std::vector<float> part;
        for (const auto & [begin, n] : { std::pair<int64_t, int64_t>{ 4'000'001, 999'999 }, { 65'535, 2 }, { 0, 1'000'000 } }) {
            part.assign(static_cast<size_t>(n), 2.0f);
            CHECK(source.read(begin, n, part.data()));
            bool same = true;
            for (int64_t i = 0; i < n; ++i) {
                same &= part[static_cast<size_t>(i)] == value(begin + i);
            }
            CHECK(same);
        }
        // 열어 둔 사이 파일이 짧아지면 남은 데까지는 읽고, 없는 자리는 실패다.
        const fs::path file = fs::path(dir.path()) / "minutes.wav";
#if defined(__linux__)
        if (in_memory_only(dir.path())) {
            std::puts("임시 폴더가 메모리에 있어, 읽은 음성이 쌓이지 않는지는 보지 못했다");
        } else {
            check_reading_leaves_nothing(file.string());
        }
#endif
        fs::resize_file(file, 44 + 2 * 1'000'000);
        CHECK(source.read(0, 1'000'000, part.data()));
        CHECK(!source.read(999'999, 2, part.data()));
        // 이름을 지우는 것은 괜찮다.
        fs::remove(file);
        CHECK(source.read(0, 1'000'000, part.data()));
    }

    // 못 받는 입력
    const auto rejects = [&](const char * name, const Wav & wav) {
        mg::PcmSource source;
        return open(source, name, wav) == mg::PcmStatus::unsupported;
    };
    Wav bad;
    bad.data = pcm16({ 1, 2 });
    bad.rate = 48000;
    CHECK(rejects("48k.wav", bad));
    bad.rate = 16000;
    bad.bits = 8;
    CHECK(rejects("u8.wav", bad));
    bad.bits     = 16;
    bad.channels = 0;
    CHECK(rejects("zero-channels.wav", bad));
    bad.channels = 65535;  // 머리말만 믿으면 버퍼로 수 GB 를 잡는다
    bad.data.resize(65535 * 2);
    CHECK(rejects("too-many-channels.wav", bad));
    bad.channels = 1;
    bad.data.clear();
    CHECK(rejects("empty.wav", bad));

    // 유한하지 않은 값. 첫 블록 뒤에 있어도 찾고, 찾는 동안 취소를 듣는다.
    Wav broken;
    broken.format = 3;
    broken.bits   = 32;
    broken.data   = float32({ 0.5f });
    broken.data.resize(4 * 100'000);
    mg::PcmSource source;
    CHECK(open(source, "zeros.wav", broken) == mg::PcmStatus::ok);
    const std::atomic<bool> cancelled{ true };
    CHECK(source.open(dir.path() + "/zeros.wav", &cancelled) == mg::PcmStatus::cancelled);
    for (const float value : { std::numeric_limits<float>::quiet_NaN(), std::numeric_limits<float>::infinity() }) {
        const Bytes last = float32({ value });
        std::copy(last.begin(), last.end(), broken.data.end() - 4);
        CHECK(rejects("not-finite.wav", broken));
    }

    CHECK(source.open(dir.write("junk.wav", { 'n', 'o', 'p', 'e' })) == mg::PcmStatus::unsupported);
    CHECK(source.size() == 0);
    CHECK(source.open(dir.path() + "/none.wav") == mg::PcmStatus::not_found);
    CHECK(source.open(dir.path()) == mg::PcmStatus::unsupported);

    std::puts("ok");
    return 0;
}
