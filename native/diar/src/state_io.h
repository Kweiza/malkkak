// 저장된 상태의 겉틀: 머리표 · 판 번호 · 내용 · 검사값. 앱이 쓰다 죽어 잘린 파일을 걸러 낸다.
// 바이트 순서는 little-endian(arm64, x86-64)이다.
#pragma once

#include <cstddef>
#include <cstdint>
#include <cstring>
#include <string>
#include <type_traits>
#include <vector>

namespace mg::diar {

class StateWriter {
public:
    StateWriter();
    template <typename T>
    void value(T v) {
        static_assert(std::is_arithmetic<T>::value, "state values are plain numbers");
        raw(&v, sizeof v);
    }
    void text(const std::string& s);
    void floats(const std::vector<float>& v);
    std::vector<uint8_t> finish();

private:
    void raw(const void* data, size_t n);
    std::vector<uint8_t> bytes_;
};

// 틀리면 언제나 Error(MG_DIAR_BAD_STATE).
class StateReader {
public:
    StateReader(const uint8_t* data, size_t n);
    template <typename T>
    T value() {
        static_assert(std::is_arithmetic<T>::value, "state values are plain numbers");
        T v;
        raw(&v, sizeof v);
        return v;
    }
    std::string text();
    std::vector<float> floats();
    void expect_end() const;
    [[noreturn]] void fail(const std::string& why) const;

private:
    void raw(void* out, size_t n);
    size_t count(size_t element_size);
    const uint8_t* at_;
    const uint8_t* end_;
};

}  // namespace mg::diar
