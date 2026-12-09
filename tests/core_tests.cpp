#include "nex/core/runtime.hpp"
#include "nex/execution/box64_adapter.hpp"
#include "nex/execution/compatibility_adapter.hpp"
#include "nex/graphics/vulkan_probe.hpp"
#include "nex/nex.h"
#include <cstdlib>
#include <iostream>

static void require(bool condition, const char* message) {
    if (!condition) {
        std::cerr << "FAIL: " << message << std::endl;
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

    require(nex::classify_gpu_vendor(0x13B5U, "Unknown GPU") == nex::GpuVendor::Arm,
            "ARM vendor id is identified");
    require(nex::classify_gpu_vendor(0U, "Mali-G57") == nex::GpuVendor::Arm,
            "Mali device name is identified");
    require(nex::classify_gpu_vendor(0x5143U, "Unknown GPU") == nex::GpuVendor::Qualcomm,
            "Qualcomm vendor id is identified");
    require(nex::classify_gpu_vendor(0U, "Adreno (TM) 740") == nex::GpuVendor::Qualcomm,
            "Adreno device name is identified");
    require(nex::classify_gpu_vendor(0U, "Unlisted GPU") == nex::GpuVendor::Unknown,
            "unknown GPU remains unknown");
#if !defined(__ANDROID__)
    require(nex::probe_vulkan_devices().status == nex::VulkanProbeStatus::UnsupportedPlatform,
            "host Vulkan probe reports unsupported platform");
#endif

    nex::Box64LaunchConfig invalid_launch{};
    invalid_launch.box64_path = "box64";
    require(nex::launch_box64(invalid_launch).error == nex::LaunchError::InvalidPath,
            "Box64 launch rejects relative paths");

#if defined(__linux__) || defined(__ANDROID__)
    nex::Box64LaunchConfig test_launch{};
    test_launch.box64_path = "/bin/true";
    test_launch.wine_path = "/bin/true";
    test_launch.windows_executable = "/bin/true";
    test_launch.working_directory = "/tmp";
    test_launch.game_arguments = {"argument with spaces", "--test"};
    test_launch.environment_overrides = {
        {"NEX_TEST_ENV", "child-only"}
    };
    const auto launch_result = nex::launch_box64(test_launch);
    require(launch_result.success(), "process adapter starts an argv-safe child");
    auto process = launch_result.process;
    const auto wait_result = nex::wait_for_process(process, 2000U);
    require(wait_result.completed, "process adapter reaps completed child");
    require(wait_result.exit_code == 0, "process adapter reports child exit code");
    require(!process.valid(), "completed process handle is invalidated");

    nex::CompatibilityConfig compatibility{};
    compatibility.runtime_kind = nex::CompatibilityRuntimeKind::Wine;
    compatibility.prefix_architecture = nex::PrefixArchitecture::Win64;
    compatibility.box64_path = "/bin/true";
    compatibility.runtime_wine_binary_path = "/bin/true";
    compatibility.prefix_path = "/tmp";
    compatibility.windows_executable = "/bin/true";
    compatibility.working_directory = "/tmp";
    compatibility.environment_overrides = {
        {"DXVK_ASYNC", "1"}
    };

    const auto wine_plan = nex::build_compatibility_launch_plan(compatibility);
    require(wine_plan.valid(), "Wine compatibility plan validates existing prefix");
    require(wine_plan.process_config.environment_overrides.size() == 3U,
            "compatibility plan composes prefix, debug, and user environment");
    require(wine_plan.process_config.environment_overrides[0].name == "WINEPREFIX" &&
            wine_plan.process_config.environment_overrides[0].value == "/tmp",
            "compatibility plan binds WINEPREFIX to the selected prefix");
    require(wine_plan.process_config.environment_overrides[1].name == "WINEDEBUG" &&
            wine_plan.process_config.environment_overrides[1].value == "-all",
            "compatibility plan disables Wine debug logging by default");
    require(wine_plan.process_config.environment_overrides[2].name == "DXVK_ASYNC",
            "compatibility plan retains caller environment overrides");

    const auto compatibility_launch = nex::launch_compatibility(compatibility);
    require(compatibility_launch.success(), "compatibility adapter launches through Box64");
    auto compatibility_process = compatibility_launch.process_result.process;
    const auto compatibility_wait =
        nex::wait_for_process(compatibility_process, 2000U);
    require(compatibility_wait.completed && compatibility_wait.exit_code == 0,
            "compatibility child completes successfully");

    compatibility.runtime_kind = nex::CompatibilityRuntimeKind::ProtonWineBinary;
    const auto proton_plan = nex::build_compatibility_launch_plan(compatibility);
    require(proton_plan.valid(), "explicit Proton Wine ELF path is accepted");
    require(proton_plan.runtime_kind ==
                nex::CompatibilityRuntimeKind::ProtonWineBinary,
            "Proton runtime identity is retained");

    compatibility.environment_overrides = {
        {"WINEPREFIX", "/tmp/other-prefix"}
    };
    require(nex::build_compatibility_launch_plan(compatibility).error ==
                nex::CompatibilityError::InvalidEnvironment,
            "caller cannot override the selected WINEPREFIX");

    compatibility.environment_overrides.clear();
    compatibility.prefix_path = "/path/that/does/not/exist";
    require(nex::build_compatibility_launch_plan(compatibility).error ==
                nex::CompatibilityError::PrefixNotFound,
            "compatibility adapter rejects a missing prefix");
#endif

    void* graphics = nex_graphics_probe_create();
    require(graphics != nullptr, "C ABI creates graphics probe snapshot");
#if !defined(__ANDROID__)
    require(nex_graphics_probe_status(graphics) == NEX_GRAPHICS_UNSUPPORTED_PLATFORM,
            "C ABI reports host Vulkan probe as unsupported");
    require(nex_graphics_device_count(graphics) == 0U,
            "unsupported host probe has no physical devices");
#endif
    NexGraphicsDeviceInfo graphics_device{};
    require(nex_graphics_device_get(graphics, 0U, &graphics_device) == 0,
            "C ABI rejects an out-of-range graphics device");
    require(nex_graphics_device_get(graphics, 0U, nullptr) == 0,
            "C ABI rejects a null graphics output");
    nex_graphics_probe_destroy(graphics);

    void* handle = nex_runtime_create();
    require(handle != nullptr, "C ABI creates runtime handle");
    NexRuntimeConfig c_config{1U, 2U, true, true};
    require(nex_runtime_initialize(handle, &c_config) == 1, "C ABI initializes runtime");
    require(nex_runtime_state(handle) == 1U, "C ABI reports ready state");
    require(nex_runtime_start(handle) == 1, "C ABI starts runtime");
    require(nex_runtime_stop(handle) == 1, "C ABI stops runtime");
    nex_runtime_destroy(handle);

    std::cout << "NEX core tests passed" << std::endl;
    return EXIT_SUCCESS;
}
