#include "pcm_source.h"

#include <fcntl.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <cerrno>
#include <cmath>
#include <cstring>
#include <vector>

namespace mg {
namespace {

bool read_at(int fd, void * out, size_t bytes, int64_t offset) {
    auto * p = static_cast<uint8_t *>(out);
    while (bytes > 0) {
        const ssize_t n = ::pread(fd, p, bytes, offset);
        if (n < 0 && errno == EINTR) {
            continue;
        }
        if (n <= 0) {
            return false;
        }
        p += n;
        bytes -= static_cast<size_t>(n);
        offset += n;
    }
    return true;
}

uint16_t le16(const uint8_t * p) {
    return static_cast<uint16_t>(p[0] | (p[1] << 8));
}

uint32_t le32(const uint8_t * p) {
    return static_cast<uint32_t>(p[0]) | (static_cast<uint32_t>(p[1]) << 8) | (static_cast<uint32_t>(p[2]) << 16) |
           (static_cast<uint32_t>(p[3]) << 24);
}

using Encoding = WavFormat::Encoding;

// 녹음기가 내는 채널 수를 넉넉히 덮는다. 머리말을 그대로 믿으면 채널 65,535개짜리
// 가짜 WAV 하나가 버퍼로 16 GB 를 잡는다.
constexpr int      kMaxChannels      = 8;
constexpr uint16_t kFormatPcm        = 1;
constexpr uint16_t kFormatFloat      = 3;
constexpr uint16_t kFormatExtensible = 0xFFFE;

bool parse_encoding(uint16_t format, uint16_t bits, Encoding & out) {
    if (format == kFormatFloat && bits == 32) {
        out = Encoding::float32;
        return true;
    }
    if (format != kFormatPcm) {
        return false;
    }
    switch (bits) {
        case 16: out = Encoding::pcm16; return true;
        case 24: out = Encoding::pcm24; return true;
        case 32: out = Encoding::pcm32; return true;
        default: return false;
    }
}

PcmStatus parse_wav(int fd, int64_t file_bytes, WavFormat & out) {
    uint8_t riff[12];
    if (file_bytes < 12) {
        return PcmStatus::unsupported;
    }
    if (!read_at(fd, riff, sizeof riff, 0)) {
        return PcmStatus::io_error;
    }
    if (std::memcmp(riff, "RIFF", 4) != 0 || std::memcmp(riff + 8, "WAVE", 4) != 0) {
        return PcmStatus::unsupported;
    }

    bool    have_format = false;
    int64_t offset      = 12;
    while (offset + 8 <= file_bytes) {
        uint8_t header[8];
        if (!read_at(fd, header, sizeof header, offset)) {
            return PcmStatus::io_error;
        }
        const int64_t body  = offset + 8;
        const int64_t bytes = le32(header + 4);

        if (std::memcmp(header, "fmt ", 4) == 0) {
            uint8_t      fmt[40] = {};
            const size_t want    = static_cast<size_t>(std::min<int64_t>(bytes, sizeof fmt));
            if (want < 16 || body + static_cast<int64_t>(want) > file_bytes) {
                return PcmStatus::unsupported;
            }
            if (!read_at(fd, fmt, want, body)) {
                return PcmStatus::io_error;
            }
            uint16_t format = le16(fmt);
            if (format == kFormatExtensible && want == sizeof fmt) {
                format = le16(fmt + 24);  // SubFormat GUID 의 앞 두 바이트
            }
            out.channels       = le16(fmt + 2);
            const uint16_t bits = le16(fmt + 14);
            out.frame_bytes    = out.channels * bits / 8;
            if (le32(fmt + 4) != kSampleRate || out.channels == 0 || out.channels > kMaxChannels ||
                !parse_encoding(format, bits, out.encoding)) {
                return PcmStatus::unsupported;
            }
            have_format = true;
        } else if (std::memcmp(header, "data", 4) == 0) {
            if (!have_format) {
                return PcmStatus::unsupported;
            }
            // 녹음이 비정상으로 끝나면 길이 칸이 0 이나 0xFFFFFFFF 로 남는다.
            // 그때는 파일 끝까지 음성으로 본다.
            const int64_t available = file_bytes - body;
            const bool    unset     = bytes == 0 || bytes == 0xFFFFFFFFLL;
            out.data_offset         = body;
            out.frames              = (unset ? available : std::min(bytes, available)) / out.frame_bytes;
            return PcmStatus::ok;
        }
        offset = body + bytes + (bytes & 1);
    }
    return PcmStatus::unsupported;
}

float sample_at(const uint8_t * p, Encoding encoding) {
    switch (encoding) {
        case Encoding::pcm16:
            return static_cast<float>(static_cast<int16_t>(le16(p))) / 32768.0f;
        case Encoding::pcm24: {
            const uint32_t raw = static_cast<uint32_t>(p[0]) << 8 | static_cast<uint32_t>(p[1]) << 16 |
                                 static_cast<uint32_t>(p[2]) << 24;
            return static_cast<float>(static_cast<int32_t>(raw)) / 2147483648.0f;
        }
        case Encoding::pcm32:
            return static_cast<float>(static_cast<int32_t>(le32(p))) / 2147483648.0f;
        case Encoding::float32: {
            const uint32_t raw = le32(p);
            float          value;
            std::memcpy(&value, &raw, sizeof value);
            return value;
        }
    }
    return 0.0f;
}

// 한 번에 읽는 프레임 수. 조각 하나(35초)를 읽는 버퍼가 음성만큼 커지지 않게 한다.
constexpr int64_t kBlockFrames = 1 << 16;

// 앞서 읽기를 끈다. 켜 두면 앞서 읽은 것을 forget_pages 가 버리고 다시 읽어 몇 배를 읽는다.
void read_only_what_is_asked(int fd) {
#if defined(__linux__)
    ::posix_fadvise(fd, 0, 0, POSIX_FADV_RANDOM);
#else
    (void) fd;
#endif
}

// 한 시간 음성을 앞에서부터 읽는 동안 지나간 자리의 페이지가 쌓이면, 메모리가 빠듯한 폰에서는
// 뒤의 앱이 밀려난다. 다시 읽을 일(한도에 걸린 조각)은 드물어 그때 저장 장치에서 읽으면 된다.
// 읽은 자리만 고르지 않고 파일을 통째로 비운다. 자리에 걸친 큰 묶음(folio)은 범위를 주면 남는다.
void forget_pages(int fd) {
#if defined(__linux__)
    ::posix_fadvise(fd, 0, 0, POSIX_FADV_DONTNEED);
#else
    (void) fd;
#endif
}

}  // namespace

PcmSource::~PcmSource() {
    close();
}

void PcmSource::close() {
    if (fd_ >= 0) {
        ::close(fd_);
    }
    fd_  = -1;
    wav_ = {};
}

PcmStatus PcmSource::open(const std::string & wav_path, const std::atomic<bool> * cancelled) {
    close();
    fd_ = ::open(wav_path.c_str(), O_RDONLY | O_CLOEXEC);
    if (fd_ < 0) {
        return errno == ENOENT ? PcmStatus::not_found : PcmStatus::io_error;
    }
    PcmStatus status = parse();
    if (status == PcmStatus::ok) {
        read_only_what_is_asked(fd_);
        status = check_finite(cancelled);
    }
    if (status != PcmStatus::ok) {
        close();
    }
    return status;
}

PcmStatus PcmSource::parse() {
    struct stat info {};
    if (::fstat(fd_, &info) != 0) {
        return PcmStatus::io_error;
    }
    if (!S_ISREG(info.st_mode)) {
        return PcmStatus::unsupported;
    }
    const PcmStatus status = parse_wav(fd_, info.st_size, wav_);
    return status == PcmStatus::ok && wav_.frames == 0 ? PcmStatus::unsupported : status;
}

PcmStatus PcmSource::check_finite(const std::atomic<bool> * cancelled) const {
    if (wav_.encoding != Encoding::float32) {
        return PcmStatus::ok;
    }
    std::vector<float> mono(static_cast<size_t>(std::min(kBlockFrames, wav_.frames)));
    for (int64_t done = 0; done < wav_.frames; done += kBlockFrames) {
        if (cancelled != nullptr && cancelled->load(std::memory_order_relaxed)) {
            return PcmStatus::cancelled;
        }
        const int64_t n = std::min(kBlockFrames, wav_.frames - done);
        if (!read(done, n, mono.data())) {
            return PcmStatus::io_error;
        }
        if (!std::all_of(mono.begin(), mono.begin() + n, [](float v) { return std::isfinite(v); })) {
            return PcmStatus::unsupported;
        }
    }
    return PcmStatus::ok;
}

bool PcmSource::read(int64_t begin, int64_t n, float * out) const {
    const int            sample_bytes = wav_.frame_bytes / wav_.channels;
    std::vector<uint8_t> raw(static_cast<size_t>(std::min(kBlockFrames, n) * wav_.frame_bytes));
    for (int64_t done = 0; done < n; done += kBlockFrames) {
        const int64_t frames = std::min(kBlockFrames, n - done);
        const int64_t offset = wav_.data_offset + (begin + done) * wav_.frame_bytes;
        const int64_t bytes  = frames * wav_.frame_bytes;
        if (!read_at(fd_, raw.data(), static_cast<size_t>(bytes), offset)) {
            return false;
        }
        for (int64_t i = 0; i < frames; ++i) {
            const uint8_t * frame = raw.data() + i * wav_.frame_bytes;
            float           sum   = sample_at(frame, wav_.encoding);
            for (int c = 1; c < wav_.channels; ++c) {
                sum += sample_at(frame + c * sample_bytes, wav_.encoding);
            }
            out[done + i] = sum / static_cast<float>(wav_.channels);
        }
    }
    forget_pages(fd_);
    return true;
}

}  // namespace mg
