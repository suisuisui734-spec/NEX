#include "nex/core/runtime.hpp"

namespace nex {
bool Runtime::initialize(const RuntimeConfig& config) {
    std::lock_guard<std::mutex> lock(mutex_);
    if (state_ == RuntimeState::Running) return false;
    validation_ = validate_config(config);
    if (!validation_.valid) {
        state_ = RuntimeState::Error;
        return false;
    }
    state_ = RuntimeState::Ready;
    return true;
}

bool Runtime::start() {
    std::lock_guard<std::mutex> lock(mutex_);
    if (state_ != RuntimeState::Ready && state_ != RuntimeState::Stopped) return false;
    state_ = RuntimeState::Running;
    return true;
}

bool Runtime::stop() {
    std::lock_guard<std::mutex> lock(mutex_);
    if (state_ != RuntimeState::Running) return false;
    state_ = RuntimeState::Stopped;
    return true;
}

RuntimeState Runtime::state() const noexcept {
    std::lock_guard<std::mutex> lock(mutex_);
    return state_;
}

ValidationResult Runtime::last_validation() const {
    std::lock_guard<std::mutex> lock(mutex_);
    return validation_;
}
} // namespace nex
