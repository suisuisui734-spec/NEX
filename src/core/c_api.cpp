#include "nex/nex.h"
#include "nex/core/runtime.hpp"
#include "nex/execution/compatibility_adapter.hpp"
#include "nex/execution/proot_adapter.hpp"
#include "nex/graphics/vulkan_probe.hpp"

#include <chrono>
#include <csignal>
#include <cstdio>
#include <limits>
#include <new>
#include <string>
#include <thread>
#include <vector>

namespace {

struct NexHandle {
    nex::Runtime runtime;
};

struct NexGraphicsProbeHandle {
    nex::VulkanProbeResult result;
};

struct NexProcessHandle {
    nex::ProcessHandle process;
    bool completed{false};
    nex::ProcessWaitResult last_result{};
};

constexpr std::size_t kMaxGameArguments = 1024U;
constexpr std::size_t kMaxEnvironmentEntries = 128U;
constexpr std::size_t kMaxDriveMappings = 16U;
constexpr std::size_t kMaxStringLength = 32768U;

bool copy_c_string(const char* source, std::string& destination) {
    if (source == nullptr) return false;
    const std::size_t length = std::char_traits<char>::length(source);
    if (length == 0U || length > kMaxStringLength) return false;
    destination.assign(source, length);
    return true;
}

void set_process_result(
    const NexProcessHandle& handle,
    NexProcessResult* out_result) {
    if (out_result == nullptr) return;
    out_result->exit_code = handle.last_result.exit_code;
    out_result->termination_signal = handle.last_result.termination_signal;
    out_result->system_error = handle.last_result.system_error;
}

int update_process(
    NexProcessHandle& handle,
    std::uint64_t timeout_ms,
    NexProcessResult* out_result) {
    if (handle.completed) {
        set_process_result(handle, out_result);
        return 1;
    }
    if (!handle.process.valid()) {
        if (out_result != nullptr) {
            *out_result = NexProcessResult{-1, 0, 22};
        }
        return -1;
    }

    const auto waited = nex::wait_for_process(handle.process, timeout_ms);
    if (waited.completed) {
        handle.completed = true;
        handle.last_result = waited;
        set_process_result(handle, out_result);
        return 1;
    }
    if (waited.system_error != 0) {
        handle.last_result = waited;
        set_process_result(handle, out_result);
        return -1;
    }
    if (out_result != nullptr) {
        *out_result = NexProcessResult{-1, 0, 0};
    }
    return 0;
}

void stop_and_reap(NexProcessHandle& handle) {
    if (handle.completed || !handle.process.valid()) return;

    auto status = nex::wait_for_process(handle.process, 0U);
    if (status.completed) {
        handle.completed = true;
        handle.last_result = status;
        return;
    }
    if (!handle.process.valid()) return;

    (void)nex::terminate_process(handle.process, SIGTERM);
    status = nex::wait_for_process(handle.process, 750U);
    if (status.completed || !handle.process.valid()) {
        handle.completed = true;
        handle.last_result = status;
        return;
    }

    (void)nex::terminate_process(handle.process, SIGKILL);
    status = nex::wait_for_process(handle.process, 1500U);
    if (status.completed) {
        handle.completed = true;
        handle.last_result = status;
    }
}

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

void* nex_compatibility_launch(
    const NexCompatibilityLaunchConfig* config,
    unsigned int* out_compatibility_error,
    unsigned int* out_launch_error,
    int* out_system_error) {
    if (out_compatibility_error != nullptr) *out_compatibility_error = 0U;
    if (out_launch_error != nullptr) *out_launch_error = 0U;
    if (out_system_error != nullptr) *out_system_error = 0;

    if (config == nullptr ||
        config->runtime_kind > NEX_RUNTIME_PROTON_WINE_BINARY ||
        config->prefix_architecture > NEX_PREFIX_WIN64 ||
        config->game_argument_count > kMaxGameArguments ||
        config->environment_count > kMaxEnvironmentEntries ||
        (config->game_argument_count > 0U && config->game_arguments == nullptr) ||
        (config->environment_count > 0U &&
         (config->environment_names == nullptr ||
          config->environment_values == nullptr))) {
        if (out_compatibility_error != nullptr) {
            *out_compatibility_error =
                static_cast<unsigned int>(nex::CompatibilityError::InvalidPath);
        }
        return nullptr;
    }

    try {
        nex::CompatibilityConfig value{};
        value.runtime_kind = static_cast<nex::CompatibilityRuntimeKind>(config->runtime_kind);
        value.prefix_architecture = static_cast<nex::PrefixArchitecture>(
            config->prefix_architecture);
        if (!copy_c_string(config->box64_path, value.box64_path) ||
            !copy_c_string(config->wine_binary_path, value.runtime_wine_binary_path) ||
            !copy_c_string(config->prefix_path, value.prefix_path) ||
            !copy_c_string(config->windows_executable, value.windows_executable) ||
            !copy_c_string(config->working_directory, value.working_directory)) {
            if (out_compatibility_error != nullptr) {
                *out_compatibility_error =
                    static_cast<unsigned int>(nex::CompatibilityError::InvalidPath);
            }
            return nullptr;
        }

        value.disable_wine_debug = config->disable_wine_debug;
        value.game_arguments.reserve(config->game_argument_count);
        for (std::size_t index = 0U; index < config->game_argument_count; ++index) {
            std::string argument;
            if (config->game_arguments[index] == nullptr ||
                std::char_traits<char>::length(config->game_arguments[index]) >
                    kMaxStringLength) {
                if (out_compatibility_error != nullptr) {
                    *out_compatibility_error =
                        static_cast<unsigned int>(nex::CompatibilityError::InvalidEnvironment);
                }
                return nullptr;
            }
            argument = config->game_arguments[index];
            value.game_arguments.emplace_back(std::move(argument));
        }

        value.environment_overrides.reserve(config->environment_count);
        for (std::size_t index = 0U; index < config->environment_count; ++index) {
            std::string name;
            std::string variable_value;
            if (!copy_c_string(config->environment_names[index], name) ||
                !copy_c_string(config->environment_values[index], variable_value)) {
                if (out_compatibility_error != nullptr) {
                    *out_compatibility_error =
                        static_cast<unsigned int>(nex::CompatibilityError::InvalidEnvironment);
                }
                return nullptr;
            }
            value.environment_overrides.push_back(
                nex::ProcessEnvironmentVariable{std::move(name), std::move(variable_value)});
        }

        auto* process = new (std::nothrow) NexProcessHandle{};
        if (process == nullptr) return nullptr;

        const auto launched = nex::launch_compatibility(value);
        if (!launched.success()) {
            if (out_compatibility_error != nullptr) {
                *out_compatibility_error =
                    static_cast<unsigned int>(launched.compatibility_error);
            }
            if (out_launch_error != nullptr) {
                *out_launch_error =
                    static_cast<unsigned int>(launched.process_result.error);
            }
            if (out_system_error != nullptr) {
                *out_system_error = launched.process_result.system_error;
            }
            delete process;
            return nullptr;
        }

        process->process = launched.process_result.process;
        return process;
    } catch (...) {
        return nullptr;
    }
}

void* nex_proot_launch(
    const NexProotLaunchConfig* config,
    unsigned int* out_launch_error,
    int* out_system_error) {
    if (out_launch_error != nullptr) *out_launch_error = 0U;
    if (out_system_error != nullptr) *out_system_error = 0;
    if (config == nullptr ||
        config->prefix_architecture > NEX_PREFIX_WIN64 ||
        config->game_argument_count > kMaxGameArguments ||
        config->environment_count > kMaxEnvironmentEntries ||
        config->drive_mapping_count > kMaxDriveMappings ||
        (config->game_argument_count > 0U && config->game_arguments == nullptr) ||
        (config->environment_count > 0U &&
         (config->environment_names == nullptr || config->environment_values == nullptr)) ||
        (config->drive_mapping_count > 0U && config->drive_mappings == nullptr)) {
        if (out_launch_error != nullptr) *out_launch_error = 1U;
        return nullptr;
    }

    try {
        nex::ProotLaunchConfig value{};
        value.prefix_architecture = static_cast<nex::PrefixArchitecture>(
            config->prefix_architecture);
        if (!copy_c_string(config->proot_path, value.proot_path) ||
            !copy_c_string(config->rootfs_path, value.rootfs_path) ||
            !copy_c_string(config->box64_guest_path, value.box64_guest_path) ||
            !copy_c_string(config->wine_guest_path, value.wine_guest_path) ||
            !copy_c_string(config->prefix_path, value.prefix_path) ||
            !copy_c_string(config->windows_executable, value.windows_executable) ||
            !copy_c_string(config->working_directory, value.working_directory) ||
            (config->x_server_directory_path != nullptr &&
             !copy_c_string(config->x_server_directory_path,
                            value.x_server_directory_path)) ||
            (config->log_file_path != nullptr &&
             !copy_c_string(config->log_file_path, value.log_file_path))) {
            if (out_launch_error != nullptr) *out_launch_error = 1U;
            return nullptr;
        }

        value.game_arguments.reserve(config->game_argument_count);
        for (std::size_t index = 0U; index < config->game_argument_count; ++index) {
            if (config->game_arguments[index] == nullptr ||
                std::char_traits<char>::length(config->game_arguments[index]) > kMaxStringLength) {
                if (out_launch_error != nullptr) *out_launch_error = 9U;
                return nullptr;
            }
            value.game_arguments.emplace_back(config->game_arguments[index]);
        }

        value.drive_mappings.reserve(config->drive_mapping_count);
        for (std::size_t index = 0U; index < config->drive_mapping_count; ++index) {
            std::string host_path;
            if (!copy_c_string(config->drive_mappings[index].host_path, host_path)) {
                if (out_launch_error != nullptr) *out_launch_error = 9U;
                return nullptr;
            }
            value.drive_mappings.push_back(nex::ProotDriveMapping{
                config->drive_mappings[index].drive_letter, std::move(host_path)});
        }

        value.environment_overrides.reserve(config->environment_count);
        for (std::size_t index = 0U; index < config->environment_count; ++index) {
            std::string name;
            std::string variable_value;
            if (!copy_c_string(config->environment_names[index], name) ||
                config->environment_values[index] == nullptr ||
                std::char_traits<char>::length(config->environment_values[index]) > kMaxStringLength) {
                if (out_launch_error != nullptr) *out_launch_error = 9U;
                return nullptr;
            }
            variable_value = config->environment_values[index];
            value.environment_overrides.push_back(
                nex::ProcessEnvironmentVariable{std::move(name), std::move(variable_value)});
        }

        auto* process = new (std::nothrow) NexProcessHandle{};
        if (process == nullptr) return nullptr;
        const auto launched = nex::launch_proot(value);
        if (!launched.success()) {
            if (out_launch_error != nullptr) {
                *out_launch_error = static_cast<unsigned int>(launched.error);
            }
            if (out_system_error != nullptr) *out_system_error = launched.system_error;
            delete process;
            return nullptr;
        }
        process->process = launched.process;
        return process;
    } catch (...) {
        return nullptr;
    }
}

int nex_process_poll(void* process_handle, NexProcessResult* out_result) {
    if (process_handle == nullptr) return -1;
    try {
        return update_process(*static_cast<NexProcessHandle*>(process_handle), 0U, out_result);
    } catch (...) {
        return -1;
    }
}

int nex_process_wait(
    void* process_handle,
    uint64_t timeout_ms,
    NexProcessResult* out_result) {
    if (process_handle == nullptr ||
        timeout_ms > static_cast<uint64_t>(std::numeric_limits<std::int64_t>::max())) {
        return -1;
    }
    try {
        return update_process(
            *static_cast<NexProcessHandle*>(process_handle), timeout_ms, out_result);
    } catch (...) {
        return -1;
    }
}

int nex_process_terminate(void* process_handle) {
    if (process_handle == nullptr) return 0;
    auto& handle = *static_cast<NexProcessHandle*>(process_handle);
    if (handle.completed || !handle.process.valid()) return 0;
    return nex::terminate_process(handle.process, SIGTERM) ? 1 : 0;
}

void nex_process_destroy(void* process_handle) {
    if (process_handle == nullptr) return;
    auto* handle = static_cast<NexProcessHandle*>(process_handle);
    stop_and_reap(*handle);
    delete handle;
}

} // extern "C"
