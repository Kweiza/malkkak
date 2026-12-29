#pragma once

#include <stdexcept>
#include <string>

#include "malgyeol_diar.h"

namespace mg::diar {

// C ABI 상태 코드를 들고 다니는 예외. c_api.cpp 에서만 코드로 바꾼다.
class Error : public std::runtime_error {
public:
    Error(mg_diar_status status, const std::string& message)
        : std::runtime_error(message), status_(status) {}
    mg_diar_status status() const { return status_; }

private:
    mg_diar_status status_;
};

}  // namespace mg::diar
