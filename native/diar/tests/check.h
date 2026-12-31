// 시험용 최소 도구. 실패하면 자리와 값을 찍고 1 로 끝난다. 77 은 ctest 의 Skipped 다.
#pragma once

#include <cstdio>
#include <cstdlib>
#include <fstream>
#include <string>
#include <vector>

#define CHECK(condition)                                                             \
    do {                                                                             \
        if (!(condition)) {                                                          \
            std::fprintf(stderr, "%s:%d: CHECK(%s)\n", __FILE__, __LINE__, #condition); \
            std::exit(1);                                                            \
        }                                                                            \
    } while (0)

inline void skip_without(const std::string& path) {
    if (!std::ifstream(path)) {
        std::printf("SKIP: %s 가 없다 (scripts/diar/fetch_assets.sh)\n", path.c_str());
        std::exit(77);
    }
}

// reference/diar/make_fixtures.py 가 쓴 little-endian 파일.
class Fixture {
public:
    explicit Fixture(const std::string& path) : file_(path, std::ios::binary) { CHECK(file_.good()); }
    std::vector<int32_t> ints(size_t n) { return read<int32_t>(n); }
    std::vector<float> floats(size_t n) { return read<float>(n); }
    bool at_end() { return file_.peek() == std::ifstream::traits_type::eof(); }

private:
    template <typename T>
    std::vector<T> read(size_t n) {
        std::vector<T> v(n);
        file_.read(reinterpret_cast<char*>(v.data()), static_cast<std::streamsize>(n * sizeof(T)));
        CHECK(file_.good());
        return v;
    }
    std::ifstream file_;
};
