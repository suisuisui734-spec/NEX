#include "nex/core/runtime.hpp"
#include "nex/nex.h"
#include <cstdlib>
#include <iostream>

static void require(bool condition, const char* message) {
    if (!condition) {
        std::cerr << "FAIL: " << message << '\\n';
        std::exit(EXIT_FAILURE);
    }
}

int main() {
    nex::Runtime runtime;
    require(runtime.state() == nex::RuntimeState::Uninitialized, "initial state");

    nex::RuntimeConfig config;
    require(runtime.initialize(config), "valid configuration initializes");
    require(runtime.state() == nex::RuntimeState::Ready, "ready state");
    require(runtime.start(), "runtime starts");
    require(runtime.state() == nex::RuntimeState::Running, "running state");
    require(!runtime.start(), "duplicate start is rejected");
    require(runtime.stop(), "runtime stops");
    require(runtime.state() == nex::RuntimeState::Stopped, "stopped state");

    config.log_level = 99U;
    require(!runtime.initialize(config), "invalid configuration is rejected");
    require(runtime.state() == nex::RuntimeState::Error, "error state");
    require(!runtime.last_validation().valid, "validation failure is retained");

    void* handle = nex_runtime_create();
    require(handle != nullptr, "C ABI creates runtime handle");
    NexRuntimeConfig c_config{1U, 2U, true, true};
    require(nex_runtime_initialize(handle, &c_config) == 1, "C ABI initializes runtime");
    require(nex_runtime_state(handle) == 1U, "C ABI reports ready state");
    require(nex_runtime_start(handle) == 1, "C ABI starts runtime");
    require(nex_runtime_stop(handle) == 1, "C ABI stops runtime");
    nex_runtime_destroy(handle);

    std::cout << "NEX core tests passed\\n";
    return EXIT_SUCCESS;
}
