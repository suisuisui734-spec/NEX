#pragma once
#include "nex/core/config.hpp"
#include <mutex>

namespace nex {
enum class RuntimeState : unsigned char { Uninitialized, Ready, Running, Stopped, Error };

class Runtime final {
public:
    Runtime() = default;
    Runtime(const Runtime&) = delete;
    Runtime& operator=(const Runtime&) = delete;
    [[nodiscard]] bool initialize(const RuntimeConfig& config);
    [[nodiscard]] bool start();
    [[nodiscard]] bool stop();
    [[nodiscard]] RuntimeState state() const noexcept;
    [[nodiscard]] ValidationResult last_validation() const;
private:
    mutable std::mutex mutex_;
    RuntimeState state_{RuntimeState::Uninitialized};
    ValidationResult validation_{};
};
} // namespace nex
