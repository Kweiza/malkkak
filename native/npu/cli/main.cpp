// mg-npu: NPU 그래프를 명령줄에서 돌린다. 인자는 chain.hpp 를 본다.

#include <cstdio>
#include <stdexcept>

#include "chain.hpp"

int main(int argc, char **argv) {
    try {
        return run_chain(parse_chain({argv + 1, argv + argc}), [](const std::string &line) {
            std::puts(line.c_str());
            std::fflush(stdout);
        });
    } catch (const std::invalid_argument &error) {
        std::fprintf(stderr, "%s\n", error.what());
        return 2;
    }
}
