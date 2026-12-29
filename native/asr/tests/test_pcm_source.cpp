#include "check.h"
#include "pcm_source.h"

#include <unistd.h>

#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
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

bool near(float a, float b) {
    return std::fabs(a - b) < 1e-6f;
}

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

}  // namespace

int main() {
    const TempDir   dir;
    const auto      open = [&](mg::PcmSource & source, const char * name, const Wav & wav) {
        return source.open(dir.write(name, build(wav)), dir.path());
    };

    {  // 16bit mono, data 앞에 홀수 길이 덩어리
        Wav wav;
        wav.odd_chunk = true;
        wav.data      = pcm16({ 0, 16384, -32768, 32767 });
        mg::PcmSource source;
        CHECK(open(source, "s16.wav", wav) == mg::PcmStatus::ok);
        CHECK(source.size() == 4);
        CHECK(near(source.data()[1], 0.5f));
        CHECK(near(source.data()[2], -1.0f));
        CHECK(near(source.data()[3], 32767.0f / 32768.0f));
    }
    {  // 여러 채널은 평균
        Wav wav;
        wav.channels = 2;
        wav.data     = pcm16({ 16384, 0, -16384, -16384 });
        mg::PcmSource source;
        CHECK(open(source, "stereo.wav", wav) == mg::PcmStatus::ok);
        CHECK(source.size() == 2);
        CHECK(near(source.data()[0], 0.25f));
        CHECK(near(source.data()[1], -0.5f));
    }
    {  // 24bit 음수 부호
        Wav wav;
        wav.bits = 24;
        wav.data = { 0x00, 0x00, 0x40, 0x00, 0x00, 0x80 };
        mg::PcmSource source;
        CHECK(open(source, "s24.wav", wav) == mg::PcmStatus::ok);
        CHECK(near(source.data()[0], 0.5f));
        CHECK(near(source.data()[1], -1.0f));
    }
    {  // mono float32 는 임시 파일 없이 그대로 매핑한다: 쓸 수 없는 폴더를 줘도 된다
        Wav wav;
        wav.format = 3;
        wav.bits   = 32;
        wav.data   = float32({ 0.125f, -0.75f, 1.0f });
        mg::PcmSource     source;
        const std::string path = dir.write("f32.wav", build(wav));
        CHECK(source.open(path, "/nonexistent") == mg::PcmStatus::ok);
        CHECK(source.size() == 3);
        CHECK(source.data()[1] == -0.75f);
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
    {  // 한 번에 읽는 크기(65536 프레임)를 넘는 길이
        Wav wav;
        for (int i = 0; i < 200000; ++i) {
            put16(wav.data, static_cast<uint32_t>(i % 1000));
        }
        mg::PcmSource source;
        CHECK(open(source, "long.wav", wav) == mg::PcmStatus::ok);
        CHECK(source.size() == 200000);
        for (int i = 0; i < 200000; i += 997) {
            CHECK(near(source.data()[i], static_cast<float>(i % 1000) / 32768.0f));
        }
    }
    {  // 임시 파일은 폴더에 남지 않는다
        for (const auto & entry : fs::directory_iterator(dir.path())) {
            CHECK(entry.path().filename().string().rfind("mg-asr-pcm-", 0) != 0);
        }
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

    mg::PcmSource source;
    CHECK(source.open(dir.write("junk.wav", { 'n', 'o', 'p', 'e' }), dir.path()) == mg::PcmStatus::unsupported);
    CHECK(source.open(dir.path() + "/none.wav", dir.path()) == mg::PcmStatus::not_found);
    CHECK(source.open(dir.path(), dir.path()) == mg::PcmStatus::unsupported);
    Wav needs_scratch;
    needs_scratch.data = pcm16({ 1, 2 });
    const std::string spooled = dir.write("s16b.wav", build(needs_scratch));
    CHECK(source.open(spooled, "/nonexistent") == mg::PcmStatus::io_error);
    const std::atomic<bool> cancelled{ true };
    CHECK(source.open(spooled, dir.path(), &cancelled) == mg::PcmStatus::cancelled);

    std::puts("ok");
    return 0;
}
