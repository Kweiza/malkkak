// 이어지는 그래프(encoder 의 조각)를 음성 조각마다 차례로 돌리며 시간과 메모리를 잰다.
// 명령줄 도구와 시험 앱이 함께 쓴다.
#pragma once

#include <functional>
#include <string>
#include <vector>

struct ChainOptions {
    std::string library_dir;
    std::vector<std::string> graphs;  // 앞 그래프의 출력이 같은 이름의 뒤 그래프 입력이 된다
    std::string input_dir;            // <이름>/<텐서 이름>.f16
    std::vector<std::string> items;   // 음성 조각의 이름
    std::string output_dir;           // 비면 쓰지 않는다
    std::vector<std::string> save;    // 쓸 텐서 이름. 비면 마지막 그래프의 출력
    std::string rows_from;            // 이 입력에서 0 이 아닌 값의 수만큼만 앞에서부터 행을 쓴다. 비면 다 쓴다
    std::string provider_options;     // mg_npu_load 의 options
    bool keep_loaded = false;         // 참이면 그래프를 모두 올려 둔다. 아니면 하나씩 올리고 내린다
    int batch = 0;                    // 그래프를 한 번 올려 연달아 돌리는 음성 조각의 수. 0 이면 모두
    int repeat = 1;
};

// --lib <폴더> --input <폴더> [--output <폴더>] [--save 이름,이름] [--rows-from 이름] [--keep-loaded] [--batch N] [--repeat N] [--option 이름=값]...
// --items <이름,이름 | @목록 파일> 그래프_ctx.onnx [그래프_ctx.onnx ...]
// 틀리면 std::invalid_argument 를 던진다.
ChainOptions parse_chain(const std::vector<std::string> &arguments);

// 사건마다 JSON 한 줄을 say 로 보낸다. 0 이면 성공.
int run_chain(const ChainOptions &options, const std::function<void(const std::string &)> &say);
