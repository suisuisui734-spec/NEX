#include "nex/nex.h"
#include "nex/core/runtime.hpp"
#include <new>

namespace { struct NexHandle { nex::Runtime runtime; }; }

extern "C" {
void* nex_runtime_create(void) {
    try { return new NexHandle{}; } catch (...) { return nullptr; }
}
void nex_runtime_destroy(void* handle) {
    delete static_cast<NexHandle*>(handle);
}
int nex_runtime_initialize(void* handle, const NexRuntimeConfig* config) {
    if (handle == nullptr || config == nullptr || config->profile > 2U) return 0;
    nex::RuntimeConfig value;
    value.profile = static_cast<nex::PerformanceProfile>(config->profile);
    value.log_level = config->log_level;
    value.enable_telemetry = config->enable_telemetry;
    value.prefer_mali_backend = config->prefer_mali_backend;
    try { return static_cast<NexHandle*>(handle)->runtime.initialize(value) ? 1 : 0; }
    catch (...) { return 0; }
}
int nex_runtime_start(void* handle) {
    if (handle == nullptr) return 0;
    try { return static_cast<NexHandle*>(handle)->runtime.start() ? 1 : 0; }
    catch (...) { return 0; }
}
int nex_runtime_stop(void* handle) {
    if (handle == nullptr) return 0;
    try { return static_cast<NexHandle*>(handle)->runtime.stop() ? 1 : 0; }
    catch (...) { return 0; }
}
unsigned int nex_runtime_state(void* handle) {
    if (handle == nullptr) return 4U;
    return static_cast<unsigned int>(static_cast<NexHandle*>(handle)->runtime.state());
}
}
