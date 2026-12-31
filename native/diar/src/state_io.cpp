#include "state_io.h"

#include "errors.h"

namespace mg::diar {
namespace {

constexpr char kMagic[8] = {'M', 'G', 'D', 'I', 'A', 'R', 'S', 'T'};
constexpr uint32_t kVersion = 1;

uint64_t fnv1a(const uint8_t* data, size_t n) {
    uint64_t h = 14695981039346656037ull;
    for (size_t i = 0; i < n; ++i) h = (h ^ data[i]) * 1099511628211ull;
    return h;
}

}  // namespace

StateWriter::StateWriter() {
    raw(kMagic, sizeof kMagic);
    value(kVersion);
}

void StateWriter::raw(const void* data, size_t n) {
    const auto* p = static_cast<const uint8_t*>(data);
    bytes_.insert(bytes_.end(), p, p + n);
}

void StateWriter::text(const std::string& s) {
    value<uint64_t>(s.size());
    raw(s.data(), s.size());
}

void StateWriter::floats(const std::vector<float>& v) {
    value<uint64_t>(v.size());
    raw(v.data(), v.size() * sizeof(float));
}

std::vector<uint8_t> StateWriter::finish() {
    value(fnv1a(bytes_.data(), bytes_.size()));
    return std::move(bytes_);
}

StateReader::StateReader(const uint8_t* data, size_t n) : at_(data), end_(data + n) {
    constexpr size_t kOverhead = sizeof kMagic + sizeof kVersion + sizeof(uint64_t);
    if (n < kOverhead || std::memcmp(data, kMagic, sizeof kMagic) != 0) fail("not a saved state");
    end_ -= sizeof(uint64_t);
    uint64_t stored;
    std::memcpy(&stored, end_, sizeof stored);
    if (stored != fnv1a(data, n - sizeof stored)) fail("damaged or truncated");
    at_ += sizeof kMagic;
    if (value<uint32_t>() != kVersion) fail("unsupported version");
}

void StateReader::fail(const std::string& why) const {
    throw Error(MG_DIAR_BAD_STATE, "saved state: " + why);
}

void StateReader::raw(void* out, size_t n) {
    if (static_cast<size_t>(end_ - at_) < n) fail("damaged or truncated");
    std::memcpy(out, at_, n);
    at_ += n;
}

size_t StateReader::count(size_t element_size) {
    const uint64_t n = value<uint64_t>();
    if (n > static_cast<uint64_t>(end_ - at_) / element_size) fail("damaged or truncated");
    return static_cast<size_t>(n);
}

std::string StateReader::text() {
    std::string s(count(1), '\0');
    raw(&s[0], s.size());
    return s;
}

std::vector<float> StateReader::floats() {
    std::vector<float> v(count(sizeof(float)));
    raw(v.data(), v.size() * sizeof(float));
    return v;
}

void StateReader::expect_end() const {
    if (at_ != end_) fail("unexpected trailing data");
}

}  // namespace mg::diar
