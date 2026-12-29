#include "pcm_source.h"

#include <fcntl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <cerrno>
#include <cstdlib>
#include <cstring>
#include <vector>

namespace mg {
namespace {

class Fd {
public:
    explicit Fd(int fd) : fd_(fd) {}
    ~Fd() {
        if (fd_ >= 0) {
            ::close(fd_);
        }
    }
    Fd(const Fd &)             = delete;
    Fd & operator=(const Fd &) = delete;

    int get() const { return fd_; }

private:
    int fd_;
};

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

bool write_all(int fd, const void * data, size_t bytes) {
    auto * p = static_cast<const uint8_t *>(data);
    while (bytes > 0) {
        const ssize_t n = ::write(fd, p, bytes);
        if (n < 0 && errno == EINTR) {
            continue;
        }
        if (n <= 0) {
            return false;
        }
        p += n;
        bytes -= static_cast<size_t>(n);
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

enum class Encoding { pcm16, pcm24, pcm32, float32 };

struct WavFormat {
    Encoding encoding    = Encoding::pcm16;
    int      channels    = 0;
    int      frame_bytes = 0;
    int64_t  data_offset = 0;
    int64_t  frames      = 0;
};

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

PcmStatus spool_mono(int in, const WavFormat & wav, int out, const std::atomic<bool> * cancelled) {
    const int64_t        block_frames = std::min<int64_t>(1 << 16, wav.frames);
    const int            sample_bytes = wav.frame_bytes / wav.channels;
    std::vector<uint8_t> raw(static_cast<size_t>(block_frames * wav.frame_bytes));
    std::vector<float>   mono(static_cast<size_t>(block_frames));

    for (int64_t done = 0; done < wav.frames;) {
        if (cancelled != nullptr && cancelled->load(std::memory_order_relaxed)) {
            return PcmStatus::cancelled;
        }
        const int64_t n     = std::min(block_frames, wav.frames - done);
        const size_t  bytes = static_cast<size_t>(n * wav.frame_bytes);
        if (!read_at(in, raw.data(), bytes, wav.data_offset + done * wav.frame_bytes)) {
            return PcmStatus::io_error;
        }
        for (int64_t i = 0; i < n; ++i) {
            const uint8_t * frame = raw.data() + i * wav.frame_bytes;
            float           sum   = 0.0f;
            for (int c = 0; c < wav.channels; ++c) {
                sum += sample_at(frame + c * sample_bytes, wav.encoding);
            }
            mono[static_cast<size_t>(i)] = sum / static_cast<float>(wav.channels);
        }
        if (!write_all(out, mono.data(), static_cast<size_t>(n) * sizeof(float))) {
            return PcmStatus::io_error;
        }
        done += n;
    }
    return PcmStatus::ok;
}

std::string default_scratch_dir() {
    const char * dir = std::getenv("TMPDIR");
    return dir != nullptr && dir[0] != '\0' ? dir : "/tmp";
}

int open_unlinked_temp(const std::string & dir) {
    std::string path = (dir.empty() ? default_scratch_dir() : dir) + "/mg-asr-pcm-XXXXXX";
    const int   fd   = ::mkstemp(path.data());
    if (fd >= 0) {
        ::unlink(path.c_str());
    }
    return fd;
}

}  // namespace

PcmSource::~PcmSource() {
    if (mapping_ != nullptr) {
        ::munmap(mapping_, mapping_bytes_);
    }
}

bool PcmSource::map(int fd, int64_t byte_offset, int64_t n_samples) {
    const int64_t page    = ::sysconf(_SC_PAGESIZE);
    const int64_t aligned = byte_offset / page * page;
    const int64_t lead    = byte_offset - aligned;
    const size_t  bytes   = static_cast<size_t>(lead + n_samples * static_cast<int64_t>(sizeof(float)));
    void *        base    = ::mmap(nullptr, bytes, PROT_READ, MAP_SHARED, fd, aligned);
    if (base == MAP_FAILED) {
        return false;
    }
    ::madvise(base, bytes, MADV_SEQUENTIAL);
    mapping_       = base;
    mapping_bytes_ = bytes;
    data_          = reinterpret_cast<const float *>(static_cast<const uint8_t *>(base) + lead);
    size_          = n_samples;
    return true;
}

PcmStatus PcmSource::open(const std::string &       wav_path,
                          const std::string &       scratch_dir,
                          const std::atomic<bool> * cancelled) {
    const Fd in(::open(wav_path.c_str(), O_RDONLY | O_CLOEXEC));
    if (in.get() < 0) {
        return errno == ENOENT ? PcmStatus::not_found : PcmStatus::io_error;
    }
    struct stat info {};
    if (::fstat(in.get(), &info) != 0) {
        return PcmStatus::io_error;
    }
    if (!S_ISREG(info.st_mode)) {
        return PcmStatus::unsupported;
    }

    WavFormat wav;
    if (const PcmStatus status = parse_wav(in.get(), info.st_size, wav); status != PcmStatus::ok) {
        return status;
    }
    if (wav.frames == 0) {
        return PcmStatus::unsupported;
    }

    const bool usable_as_is = wav.encoding == Encoding::float32 && wav.channels == 1 &&
                              wav.data_offset % static_cast<int64_t>(sizeof(float)) == 0;
    if (usable_as_is) {
        return map(in.get(), wav.data_offset, wav.frames) ? PcmStatus::ok : PcmStatus::io_error;
    }

    const Fd spool(open_unlinked_temp(scratch_dir));
    if (spool.get() < 0) {
        return PcmStatus::io_error;
    }
    if (const PcmStatus status = spool_mono(in.get(), wav, spool.get(), cancelled); status != PcmStatus::ok) {
        return status;
    }
    return map(spool.get(), 0, wav.frames) ? PcmStatus::ok : PcmStatus::io_error;
}

}  // namespace mg
