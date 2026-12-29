#include "chain.hpp"

#include <sys/stat.h>
#include <time.h>

#include <algorithm>
#include <chrono>
#include <cstdio>
#include <fstream>
#include <map>
#include <memory>
#include <sstream>
#include <stdexcept>

#include "malgyeol_npu.h"

namespace {

using Clock = std::chrono::steady_clock;
using Buffer = std::vector<char>;
using Tensors = std::map<std::string, Buffer>;

double milliseconds_since(Clock::time_point started) {
    return std::chrono::duration<double, std::milli>(Clock::now() - started).count();
}

// 기기가 켜진 뒤의 초. measure.sh 의 표본과 같은 시계다.
double uptime() {
    timespec now{};
    clock_gettime(CLOCK_BOOTTIME, &now);  // 앱은 /proc/uptime 을 읽지 못한다
    return static_cast<double>(now.tv_sec) + static_cast<double>(now.tv_nsec) / 1e9;
}

// /proc 의 「이름:   123 kB」 를 MB 로 읽는다. 없으면 -1.
long megabytes(const char *file, const std::string &field) {
    std::ifstream in(file);
    for (std::string line; std::getline(in, line);) {
        if (line.compare(0, field.size() + 1, field + ":") == 0) return std::stol(line.substr(field.size() + 1)) / 1024;
    }
    return -1;
}

std::string memory() {
    std::ostringstream out;
    out << std::fixed << "\"at_s\": " << uptime() << ", \"available_mb\": " << megabytes("/proc/meminfo", "MemAvailable") << ", \"rss_mb\": " << megabytes("/proc/self/status", "VmRSS");
    return out.str();
}

Buffer read_file(const std::string &path, size_t bytes) {
    std::ifstream in(path, std::ios::binary);
    Buffer data(bytes);
    if (!in.read(data.data(), static_cast<std::streamsize>(bytes)) || in.peek() != EOF) {
        throw std::runtime_error(path + " 의 크기가 " + std::to_string(bytes) + " 바이트가 아니다");
    }
    return data;
}

void write_file(const std::string &path, const Buffer &data, size_t bytes) {
    std::ofstream out(path, std::ios::binary);
    if (!out.write(data.data(), static_cast<std::streamsize>(bytes))) throw std::runtime_error(path + " 을 쓰지 못했다");
}

struct Close {
    void operator()(mg_npu *npu) const { mg_npu_close(npu); }
    void operator()(mg_npu_graph *graph) const { mg_npu_unload(graph); }
};
using Graph = std::unique_ptr<mg_npu_graph, Close>;

class Chain {
public:
    Chain(const ChainOptions &options, const std::function<void(const std::string &)> &say) : options_(options), say_(say) {
        const auto started = Clock::now();
        npu_.reset(mg_npu_open(options.library_dir.c_str()));
        if (!npu_) throw std::runtime_error(mg_npu_last_error());
        std::ostringstream line;
        line << "{\"event\": \"open\", \"ms\": " << milliseconds_since(started) << ", " << memory() << "}";
        say_(line.str());
    }

    void run() {
        std::vector<Graph> loaded;
        if (options_.keep_loaded) {
            for (const std::string &path : options_.graphs) loaded.push_back(load(path));
        }
        const size_t total = options_.items.size(), batch = options_.batch > 0 ? options_.batch : total;
        for (int turn = 0; turn < options_.repeat; ++turn) {
            for (size_t begin = 0; begin < total; begin += batch) run_batch(loaded, begin, std::min(begin + batch, total));
        }
    }

private:
    // 그래프마다 [begin, end) 의 음성 조각을 연달아 돌린다. 그래프 사이의 텐서는 메모리에 둔다.
    void run_batch(const std::vector<Graph> &loaded, size_t begin, size_t end) {
        std::vector<Tensors> between(end - begin);
        for (size_t g = 0; g < options_.graphs.size(); ++g) {
            const std::string &path = options_.graphs[g];
            Graph once = options_.keep_loaded ? nullptr : load(path);
            mg_npu_graph *graph = options_.keep_loaded ? loaded[g].get() : once.get();
            for (size_t i = begin; i < end; ++i) step(graph, path, options_.items[i], between[i - begin], g + 1 == options_.graphs.size());
            if (once) unload(std::move(once), path);
        }
    }

    void unload(Graph graph, const std::string &path) {
        const auto started = Clock::now();
        graph.reset();
        std::ostringstream line;
        line << "{\"event\": \"unload\", \"graph\": \"" << path << "\", \"ms\": " << milliseconds_since(started) << ", " << memory() << "}";
        say_(line.str());
    }

    Graph load(const std::string &path) {
        const auto started = Clock::now();
        Graph graph(mg_npu_load(npu_.get(), path.c_str(), options_.provider_options.c_str()));
        if (!graph) throw std::runtime_error(mg_npu_last_error());
        std::ostringstream line;
        line << "{\"event\": \"load\", \"graph\": \"" << path << "\", \"ms\": " << milliseconds_since(started) << ", " << memory() << "}";
        say_(line.str());
        return graph;
    }

    void step(mg_npu_graph *graph, const std::string &path, const std::string &item, Tensors &tensors, bool last) {
        std::vector<const void *> inputs;
        for (size_t i = 0; i < mg_npu_input_count(graph); ++i) {
            const mg_npu_tensor want = mg_npu_input(graph, i);
            auto found = tensors.find(want.name);
            if (found == tensors.end()) {
                const std::string file = options_.input_dir + "/" + item + "/" + want.name + ".f16";
                found = tensors.emplace(want.name, read_file(file, want.bytes)).first;
            }
            if (found->second.size() != want.bytes) throw std::runtime_error(std::string(want.name) + " 의 크기가 그래프 사이에서 다르다");
            inputs.push_back(found->second.data());
        }
        std::vector<Buffer> made;
        std::vector<void *> outputs;
        for (size_t i = 0; i < mg_npu_output_count(graph); ++i) made.emplace_back(mg_npu_output(graph, i).bytes);
        for (Buffer &buffer : made) outputs.push_back(buffer.data());

        const auto started = Clock::now();
        if (mg_npu_run(graph, inputs.data(), outputs.data()) != 0) throw std::runtime_error(mg_npu_last_error());
        const double elapsed = milliseconds_since(started);
        const size_t rows = count_rows(tensors);
        tensors.clear();  // 다음 그래프는 이 그래프의 출력과 파일의 입력만 쓴다. 긴 음성에서 조각마다 쌓이지 않게 한다
        for (size_t i = 0; i < made.size(); ++i) {
            const std::string name = mg_npu_output(graph, i).name;
            if (wanted(name, last)) save(item, name, made[i], rows ? rows * (made[i].size() / mg_npu_output(graph, i).shape[1]) : made[i].size());
            if (!last) tensors[name] = std::move(made[i]);
        }
        std::ostringstream line;
        line << "{\"event\": \"run\", \"graph\": \"" << path << "\", \"item\": \"" << item << "\", \"ms\": " << elapsed << ", " << memory() << "}";
        say_(line.str());
    }

    bool wanted(const std::string &name, bool last) const {
        if (options_.output_dir.empty()) return false;
        if (options_.save.empty()) return last;
        for (const std::string &one : options_.save) {
            if (one == name) return true;
        }
        return false;
    }

    // rows_from 이 가리키는 mask 에서 쓰는 걸음의 수. 정하지 않았으면 0.
    size_t count_rows(const Tensors &tensors) const {
        const auto mask = tensors.find(options_.rows_from);
        if (mask == tensors.end()) return 0;
        const auto *values = reinterpret_cast<const uint16_t *>(mask->second.data());
        return static_cast<size_t>(std::count_if(values, values + mask->second.size() / sizeof(uint16_t), [](uint16_t v) { return v != 0; }));
    }

    void save(const std::string &item, const std::string &name, const Buffer &data, size_t bytes) const {
        const std::string folder = options_.output_dir + "/" + item;
        mkdir(options_.output_dir.c_str(), 0755);
        mkdir(folder.c_str(), 0755);
        write_file(folder + "/" + name + ".f16", data, bytes);
    }

    const ChainOptions &options_;
    const std::function<void(const std::string &)> &say_;
    std::unique_ptr<mg_npu, Close> npu_;
};

std::vector<std::string> split(std::istream &in, char separator) {
    std::vector<std::string> parts;
    for (std::string part; std::getline(in, part, separator);) {
        if (!part.empty()) parts.push_back(part);
    }
    return parts;
}

std::vector<std::string> names(const std::string &value) {
    if (value[0] == '@') {
        std::ifstream file(value.substr(1));
        return split(file, '\n');
    }
    std::istringstream text(value);
    return split(text, ',');
}

}  // namespace

ChainOptions parse_chain(const std::vector<std::string> &arguments) {
    ChainOptions options;
    for (size_t i = 0; i < arguments.size(); ++i) {
        const std::string &name = arguments[i];
        if (name.compare(0, 2, "--") != 0) {
            options.graphs.push_back(name);
            continue;
        }
        if (name == "--keep-loaded") {
            options.keep_loaded = true;
            continue;
        }
        if (i + 1 == arguments.size() || arguments[i + 1].empty()) throw std::invalid_argument(name + " 의 값이 없다");
        const std::string &value = arguments[++i];
        if (name == "--lib") options.library_dir = value;
        else if (name == "--input") options.input_dir = value;
        else if (name == "--output") options.output_dir = value;
        else if (name == "--items") options.items = names(value);
        else if (name == "--save") options.save = names(value);
        else if (name == "--rows-from") options.rows_from = value;
        else if (name == "--batch") options.batch = std::stoi(value);
        else if (name == "--repeat") options.repeat = std::stoi(value);
        else if (name == "--option") options.provider_options += value + "\n";
        else throw std::invalid_argument("모르는 옵션: " + name);
    }
    if (options.library_dir.empty() || options.input_dir.empty() || options.graphs.empty() || options.items.empty()) {
        throw std::invalid_argument("--lib, --input, --items 와 그래프가 필요하다");
    }
    return options;
}

int run_chain(const ChainOptions &options, const std::function<void(const std::string &)> &say) {
    try {
        Chain(options, say).run();
        say("{\"event\": \"done\", " + memory() + "}");
        return 0;
    } catch (const std::exception &error) {
        std::string text = error.what();
        for (char &c : text) {
            if (c == '"' || c == '\\' || static_cast<unsigned char>(c) < 0x20) c = ' ';
        }
        say("{\"event\": \"error\", \"message\": \"" + text + "\"}");
        return 1;
    }
}
