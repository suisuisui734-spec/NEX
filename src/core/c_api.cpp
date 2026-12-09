#include "nex/nex.h"
#include "nex/core/runtime.hpp"
#include "nex/graphics/vulkan_probe.hpp"

#include <cstdio>
#include <new>

namespace {
struct NexHandle {
    nex::Runtime runtime;
};

struct NexGraphicsProbeHandle {
    nex::VulkanProbeResult result;
};
} // namespace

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
    try {
        return static_cast<unsigned int>(static_cast<NexHandle*>(handle)->runtime.state());
    } catch (...) {
        return 4U;
    }
}

void* nex_graphics_probe_create(void) {
    try {
        auto* handle = new NexGraphicsProbeHandle{};
        handle->result = nex::probe_vulkan_devices();
        return handle;
    } catch (...) {
        return nullptr;
    }
}

void nex_graphics_probe_destroy(void* handle) {
    delete static_cast<NexGraphicsProbeHandle*>(handle);
}

unsigned int nex_graphics_probe_status(void* handle) {
    if (handle == nullptr) return NEX_GRAPHICS_ERROR;
    return static_cast<unsigned int>(
        static_cast<NexGraphicsProbeHandle*>(handle)->result.status);
}

unsigned int nex_graphics_device_count(void* handle) {
    if (handle == nullptr) return 0U;
    const auto& devices = static_cast<NexGraphicsProbeHandle*>(handle)->result.devices;
    return static_cast<unsigned int>(devices.size());
}

int nex_graphics_device_get(
    void* handle,
    unsigned int index,
    NexGraphicsDeviceInfo* out_device) {
    if (handle == nullptr || out_device == nullptr) return 0;

    const auto& devices = static_cast<NexGraphicsProbeHandle*>(handle)->result.devices;
    if (static_cast<std::size_t>(index) >= devices.size()) return 0;

    const auto& source = devices[index];
    *out_device = NexGraphicsDeviceInfo{};
    std::snprintf(out_device->name, sizeof(out_device->name), "%s", source.name.c_str());
    out_device->vendor = static_cast<std::uint32_t>(source.vendor);
    out_device->vendor_id = source.vendor_id;
    out_device->device_id = source.device_id;
    out_device->api_version = source.api_version;
    out_device->driver_version = source.driver_version;
    out_device->device_local_memory_bytes = source.device_local_memory_bytes;
    out_device->integrated = source.integrated;
    out_device->supports_timeline_semaphore = source.supports_timeline_semaphore;
    out_device->supports_descriptor_indexing = source.supports_descriptor_indexing;
    return 1;
}

} // extern "C"
