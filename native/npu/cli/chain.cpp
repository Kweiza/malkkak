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

#include "../src/relay.hpp"

namespace {

using mg::Buffer;
using Clock = std::chrono::steady_clock;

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
        mg::RelayCalls calls;
        calls.input = [this](size_t item, const mg_npu_tensor &want) { return input(options_.items[item], want); };
        calls.output = [this](size_t item, size_t graph, const mg_npu_tensor &made, const Buffer &data) {
            if (wanted(made.name, graph + 1 == options_.graphs.size())) save(options_.items[item], made, data);
        };
        calls.event = [this](const mg::RelayEvent &event) { report(event); };
        mg::Relay relay(npu_.get(), options_.graphs, options_.provider_options, options_.keep_loaded, calls);
        const size_t total = options_.items.size(), batch = options_.batch > 0 ? static_cast<size_t>(options_.batch) : total;
        for (int turn = 0; turn < options_.repeat; ++turn) {
            for (size_t begin = 0; begin < total; begin += batch) relay.run(begin, std::min(begin + batch, total));
        }
        std::ostringstream line;
        line << "{\"event\": \"placement\", \"nodes_npu\": " << relay.placement().nodes_npu << ", \"nodes_cpu\": " << relay.placement().nodes_cpu << "}";
        say_(line.str());
    }

private:
    void report(const mg::RelayEvent &event) const {
        constexpr const char *kNames[] = {"load", "run", "unload"};
        std::ostringstream line;
        line << "{\"event\": \"" << kNames[event.kind] << "\", \"graph\": \"" << options_.graphs[event.graph] << "\", ";
        if (event.kind == mg::RelayEvent::kRun) line << "\"item\": \"" << options_.items[event.item] << "\", ";
        line << "\"ms\": " << event.ms << ", " << memory() << "}";
        say_(line.str());
    }

    Buffer input(const std::string &item, const mg_npu_tensor &want) {
        Buffer data = read_file(options_.input_dir + "/" + item + "/" + want.name + ".f16", want.bytes);
        if (want.name == options_.rows_from) {
            const auto *values = reinterpret_cast<const uint16_t *>(data.data());
            rows_[item] = static_cast<size_t>(std::count_if(values, values + data.size() / sizeof(uint16_t), [](uint16_t v) { return v != 0; }));
        }
        return data;
    }

    bool wanted(const std::string &name, bool last) const {
        if (options_.output_dir.empty()) return false;
        if (options_.save.empty()) return last;
        return std::find(options_.save.begin(), options_.save.end(), name) != options_.save.end();
    }

    void save(const std::string &item, const mg_npu_tensor &made, const Buffer &data) const {
        const std::string folder = options_.output_dir + "/" + item;
        mkdir(options_.output_dir.c_str(), 0755);
        mkdir(folder.c_str(), 0755);
        const auto rows = rows_.find(item);  // rows_from 을 정했을 때만 있다
        write_file(folder + "/" + made.name + ".f16", data, rows != rows_.end() ? rows->second * (data.size() / static_cast<size_t>(made.shape[1])) : data.size());
    }

    const ChainOptions &options_;
    const std::function<void(const std::string &)> &say_;
    mg::Npu npu_;
    std::map<std::string, size_t> rows_;  // 음성 조각마다 쓰는 걸음의 수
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
