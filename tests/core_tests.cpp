#include "nex/core/runtime.hpp"
#include "nex/execution/box64_adapter.hpp"
#include "nex/execution/compatibility_adapter.hpp"
#include "nex/execution/proot_adapter.hpp"
#include "nex/graphics/vulkan_probe.hpp"
#include "nex/nex.h"
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <iterator>
#include <string>
#include <cstring>
#include <stdlib.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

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

    const char* c_game_arguments[] = {"--native-c-api-test"};
    const char* c_environment_names[] = {"NEX_C_API_TEST"};
    const char* c_environment_values[] = {"enabled"};
    NexCompatibilityLaunchConfig c_launch_config{};
    c_launch_config.runtime_kind = NEX_RUNTIME_WINE;
    c_launch_config.prefix_architecture = NEX_PREFIX_WIN64;
    c_launch_config.box64_path = "/bin/true";
    c_launch_config.wine_binary_path = "/bin/true";
    c_launch_config.prefix_path = "/tmp";
    c_launch_config.windows_executable = "/bin/true";
    c_launch_config.working_directory = "/tmp";
    c_launch_config.game_arguments = c_game_arguments;
    c_launch_config.game_argument_count = 1U;
    c_launch_config.environment_names = c_environment_names;
    c_launch_config.environment_values = c_environment_values;
    c_launch_config.environment_count = 1U;
    c_launch_config.disable_wine_debug = true;

    unsigned int c_compatibility_error = 99U;
    unsigned int c_launch_error = 99U;
    int c_system_error = 99;
    void* c_process = nex_compatibility_launch(
        &c_launch_config, &c_compatibility_error, &c_launch_error, &c_system_error);
    require(c_process != nullptr, "C ABI launches a compatibility process");
    require(c_compatibility_error == 0U && c_launch_error == 0U,
            "C ABI reports successful launch status");

    NexProcessResult c_process_result{-1, 0, 0};
    const int c_wait_status = nex_process_wait(c_process, 2000U, &c_process_result);
    require(c_wait_status == 1, "C ABI waits for compatibility process completion");
    require(c_process_result.exit_code == 0,
            "C ABI returns compatibility process exit code");
    require(c_process_result.system_error == 0,
            "C ABI process result has no system error");
    nex_process_destroy(c_process);

    c_launch_config.prefix_path = "/nex-prefix-that-does-not-exist";
    c_process = nex_compatibility_launch(
        &c_launch_config, &c_compatibility_error, &c_launch_error, &c_system_error);
    require(c_process == nullptr, "C ABI rejects missing Wine prefix");
    require(c_compatibility_error ==
                static_cast<unsigned int>(nex::CompatibilityError::PrefixNotFound),
            "C ABI reports missing prefix error");

    char proot_test_template[] = "/tmp/nex-proot-test-XXXXXX";
    char* proot_test_directory = mkdtemp(proot_test_template);
    require(proot_test_directory != nullptr, "create temporary PRoot fixture");
    const std::filesystem::path proot_base(proot_test_directory);
    const auto rootfs = proot_base / "rootfs";
    const auto prefix_directory = proot_base / "prefix";
    const auto game_directory = proot_base / "game";
    const auto drive_directory = proot_base / "shared-drive";
    std::filesystem::create_directories(rootfs / "usr/local/bin");
    std::filesystem::create_directories(rootfs / "opt/wine/bin");
    std::filesystem::create_directories(rootfs / "lib");
    std::filesystem::create_directories(rootfs / "tmp");
    std::filesystem::create_directories(prefix_directory);
    std::filesystem::create_directories(game_directory);
    std::filesystem::create_directories(drive_directory);
    const auto box64_fixture = rootfs / "usr/local/bin/box64";
    const auto wine_fixture = rootfs / "opt/wine/bin/wine64";
    const auto arm64_loader_fixture = rootfs / "lib/ld-linux-aarch64.so.1";
    std::filesystem::copy_file("/bin/true", box64_fixture);
    std::filesystem::copy_file("/bin/true", wine_fixture);
    std::filesystem::copy_file("/bin/true", arm64_loader_fixture);
    std::filesystem::permissions(
        box64_fixture, std::filesystem::perms::owner_all |
        std::filesystem::perms::group_read | std::filesystem::perms::group_exec |
        std::filesystem::perms::others_read | std::filesystem::perms::others_exec);
    std::filesystem::permissions(
        wine_fixture, std::filesystem::perms::owner_all |
        std::filesystem::perms::group_read | std::filesystem::perms::group_exec |
        std::filesystem::perms::others_read | std::filesystem::perms::others_exec);
    std::filesystem::permissions(
        arm64_loader_fixture, std::filesystem::perms::owner_all |
        std::filesystem::perms::group_read | std::filesystem::perms::group_exec |
        std::filesystem::perms::others_read | std::filesystem::perms::others_exec);
    const auto game_executable = game_directory / "Game With Spaces.exe";
    {
        std::ofstream game_file(game_executable);
        game_file << "fixture";
    }

    nex::ProotLaunchConfig proot_config{};
    proot_config.proot_path = "/bin/true";
    proot_config.rootfs_path = rootfs.string();
    proot_config.box64_guest_path = "/usr/local/bin/box64";
    proot_config.wine_guest_path = "/opt/wine/bin/wine64";
    proot_config.prefix_path = prefix_directory.string();
    proot_config.windows_executable = game_executable.string();
    proot_config.working_directory = game_directory.string();
    proot_config.log_file_path = (proot_base / "session.log").string();
    proot_config.prefix_architecture = nex::PrefixArchitecture::Win64;
    proot_config.game_arguments = {"argument with spaces", "--native-test"};
    proot_config.environment_overrides = {{"DXVK_ASYNC", "1"}};

    const auto x_server_directory = proot_base / "x11";
    std::filesystem::create_directories(x_server_directory);
    const auto x_server_socket_path = x_server_directory / "X0";
    const int x_server_fd = ::socket(AF_UNIX, SOCK_STREAM, 0);
    require(x_server_fd >= 0, "create test X11 socket");
    sockaddr_un x_server_address{};
    x_server_address.sun_family = AF_UNIX;
    const std::string socket_path_text = x_server_socket_path.string();
    require(socket_path_text.size() < sizeof(x_server_address.sun_path),
            "test X11 socket path fits sockaddr_un");
    std::memcpy(x_server_address.sun_path, socket_path_text.c_str(),
                socket_path_text.size() + 1U);
    require(::bind(x_server_fd, reinterpret_cast<sockaddr*>(&x_server_address),
                   sizeof(x_server_address)) == 0, "bind test X11 socket");
    require(::listen(x_server_fd, 1) == 0, "listen on test X11 socket");
    proot_config.x_server_directory_path = x_server_directory.string();

    const auto desktop_plan = nex::build_proot_launch_plan(proot_config);
    require(desktop_plan.valid(), "PRoot accepts a live X11 socket directory");
    require(desktop_plan.arguments[15] == "-b" &&
            desktop_plan.arguments[16] == x_server_directory.string() +
                ":/tmp/.X11-unix",
            "PRoot bind-mounts the Android X11 socket directory");
    bool has_display = false;
    for (const auto& variable : desktop_plan.environment_overrides) {
        if (variable.name == "DISPLAY" && variable.value == ":0") has_display = true;
    }
    require(has_display, "PRoot exports DISPLAY=:0 when X11 is enabled");
    proot_config.x_server_directory_path.clear();
    ::close(x_server_fd);
    std::filesystem::remove(x_server_socket_path);

    const auto proot_plan = nex::build_proot_launch_plan(proot_config);
    require(proot_plan.valid(), "valid PRoot launch plan is accepted");

    proot_config.drive_mappings = {{'D', drive_directory.string()}};
    const auto mapped_drive_plan = nex::build_proot_launch_plan(proot_config);
    require(mapped_drive_plan.valid(), "PRoot accepts a readable D: drive mapping");
    bool has_drive_mount = false;
    for (std::size_t index = 0U; index + 1U < mapped_drive_plan.arguments.size(); ++index) {
        if (mapped_drive_plan.arguments[index] == "-b" &&
            mapped_drive_plan.arguments[index + 1U] ==
                drive_directory.string() + ":/mnt/nex-drive-d") {
            has_drive_mount = true;
        }
    }
    require(has_drive_mount, "PRoot binds the mapped folder to its guest drive mount");
    proot_config.drive_mappings = {{'C', drive_directory.string()}};
    require(nex::build_proot_launch_plan(proot_config).error ==
                nex::ProotLaunchError::InvalidPath,
            "PRoot reserves C: for the Wine system drive");
    proot_config.drive_mappings = {
        {'D', drive_directory.string()}, {'D', drive_directory.string()}
    };
    require(nex::build_proot_launch_plan(proot_config).error ==
                nex::ProotLaunchError::InvalidPath,
            "PRoot rejects duplicate drive letters");
    proot_config.drive_mappings = {{'D', (drive_directory / "missing").string()}};
    require(nex::build_proot_launch_plan(proot_config).error ==
                nex::ProotLaunchError::InvalidPath,
            "PRoot rejects a missing mapped host folder");
    proot_config.drive_mappings.clear();

    proot_config.windows_executable = "wine:explorer.exe";
    proot_config.game_arguments = {"/desktop=NEX,1280x720"};
    const auto desktop_shell_plan = nex::build_proot_launch_plan(proot_config);
    require(desktop_shell_plan.valid(),
            "PRoot accepts a safe Wine built-in desktop executable");
    require(desktop_shell_plan.arguments[19] == "explorer.exe" &&
            desktop_shell_plan.arguments[20] == "/desktop=NEX,1280x720",
            "PRoot invokes Wine built-in Explorer without a host-side EXE file");
    proot_config.windows_executable = "wine:../explorer.exe";
    require(nex::build_proot_launch_plan(proot_config).error ==
                nex::ProotLaunchError::InvalidPath,
            "PRoot rejects traversal in a Wine built-in executable name");
    proot_config.windows_executable = game_executable.string();
    proot_config.game_arguments = {"argument with spaces", "--native-test"};
    require(proot_plan.arguments.size() >= 21U, "PRoot argv includes runtime and game arguments");
    require(proot_plan.arguments[0] == "-0" &&
            proot_plan.arguments[1] == "--kill-on-exit" &&
            proot_plan.arguments[2] == "--ashmem-memfd" &&
            proot_plan.arguments[3] == "-r",
            "Android PRoot enables the ashmem/memfd compatibility extension");
    require(proot_plan.arguments[17] == "/usr/local/bin/box64" &&
            proot_plan.arguments[18] == "/opt/wine/bin/wine64",
            "PRoot argv executes Box64 then Wine inside the guest root");
    require(proot_plan.arguments[19] == "/mnt/nex-game/Game With Spaces.exe" &&
            proot_plan.arguments[20] == "argument with spaces",
            "PRoot argv preserves paths and arguments with spaces");
    require(proot_plan.environment_overrides[0].name == "WINEPREFIX" &&
            proot_plan.environment_overrides[0].value == "/mnt/nex-prefix",
            "PRoot maps the host Wine prefix into the guest environment");
    require(proot_plan.environment_overrides[6].name == "BOX64_LD_LIBRARY_PATH" &&
            proot_plan.environment_overrides[6].value ==
                "/usr/lib/box64-x86_64-linux-gnu:/lib/x86_64-linux-gnu:"
                "/usr/lib/x86_64-linux-gnu:/opt/wine/lib/wine/x86_64-unix:/opt/wine/lib",
            "PRoot configures Box64 x86_64 guest lookup like the CI Wine smoke test");
    require(proot_plan.environment_overrides[7].name == "BOX64_PATH" &&
            proot_plan.environment_overrides[7].value ==
                "/opt/wine/bin:/usr/local/bin:/usr/bin:/bin",
            "PRoot configures Box64 guest executable lookup");
    require(proot_plan.environment_overrides[2].name == "WINEDEBUG" &&
            proot_plan.environment_overrides[2].value == "+timestamp,+pid,+tid,+err",
            "PRoot enables actionable Wine error diagnostics");
    require(proot_plan.environment_overrides[8].name == "PATH" &&
            proot_plan.environment_overrides[8].value ==
                "/opt/wine/bin:/usr/local/bin:/usr/bin:/bin",
            "PRoot sets a guest-only executable search path");
    require(proot_plan.environment_overrides[9].name == "BOX64_LOG" &&
            proot_plan.environment_overrides[9].value == "1",
            "PRoot enables Box64 startup diagnostics");
    require(proot_plan.environment_overrides[10].name == "WINEDLLPATH" &&
            proot_plan.environment_overrides[10].value == "/opt/wine/lib/wine",
            "PRoot provides Wine's builtin DLL search directory");
    require(proot_plan.proot_tmp_directory_path ==
                (proot_base / "nex-proot-tmp").string(),
            "PRoot uses app-private storage for host temporary files");
    require(proot_plan.environment_overrides.back().name == "DXVK_ASYNC",
            "PRoot keeps allowed caller environment overrides");

    const auto nested_directory = game_directory / "bin";
    std::filesystem::create_directories(nested_directory);
    const auto nested_executable = nested_directory / "Nested Game.exe";
    {
        std::ofstream nested_file(nested_executable);
        nested_file << "nested fixture";
    }
    proot_config.windows_executable = nested_executable.string();
    const auto nested_plan = nex::build_proot_launch_plan(proot_config);
    require(nested_plan.valid(),
            "PRoot accepts an executable nested under the selected game root");
    require(nested_plan.arguments[19] == "/mnt/nex-game/bin/Nested Game.exe",
            "PRoot preserves the nested executable path under the bound game root");
    proot_config.windows_executable = game_executable.string();

    proot_config.log_file_path = "relative-session.log";
    require(nex::build_proot_launch_plan(proot_config).error ==
                nex::ProotLaunchError::InvalidPath,
            "PRoot rejects a relative diagnostic log path");
    proot_config.log_file_path = (proot_base / "session.log").string();
    proot_config.box64_guest_path = "/usr/local/bin/../box64";
    require(nex::build_proot_launch_plan(proot_config).error ==
                nex::ProotLaunchError::InvalidPath,
            "PRoot rejects guest path traversal");
    proot_config.box64_guest_path = "/usr/local/bin/box64";
    proot_config.environment_overrides = {
        {"BOX64_LD_LIBRARY_PATH", "/outside"}
    };
    require(nex::build_proot_launch_plan(proot_config).error ==
                nex::ProotLaunchError::InvalidEnvironment,
            "PRoot protects the Box64 guest library search path");
    proot_config.environment_overrides = {{"BOX64_RCFILE", "/tmp/user.box64rc"}};
    require(nex::build_proot_launch_plan(proot_config).error ==
                nex::ProotLaunchError::InvalidEnvironment,
            "PRoot rejects arbitrary Box64 rcfile overrides");
    proot_config.environment_overrides = {
        {"BOX64_RCFILE", "/tmp/nex-box64-bootstrap.box64rc"}
    };
    const auto bootstrap_rc_plan = nex::build_proot_launch_plan(proot_config);
    require(bootstrap_rc_plan.valid(),
            "PRoot accepts the fixed NEX Wine-bootstrap Box64 rcfile");
    require(bootstrap_rc_plan.environment_overrides.back().name == "BOX64_RCFILE" &&
            bootstrap_rc_plan.environment_overrides.back().value ==
                "/tmp/nex-box64-bootstrap.box64rc",
            "PRoot forwards the NEX-managed bootstrap rcfile to Box64");

    proot_config.environment_overrides = {
        {"BOX64_RCFILE", "/tmp/nex-container.box64rc"}
    };
    const auto container_rc_plan = nex::build_proot_launch_plan(proot_config);
    require(container_rc_plan.valid(),
            "PRoot accepts the fixed NEX per-container Box64 rcfile");
    require(container_rc_plan.environment_overrides.back().name == "BOX64_RCFILE" &&
            container_rc_plan.environment_overrides.back().value ==
                "/tmp/nex-container.box64rc",
            "PRoot forwards the NEX-managed container rcfile to Box64");

    proot_config.environment_overrides = {{"PROOT_TMP_DIR", "/tmp"}};
    require(nex::build_proot_launch_plan(proot_config).error ==
                nex::ProotLaunchError::InvalidEnvironment,
            "PRoot temp directory cannot be overridden by caller environment");
    proot_config.environment_overrides = {{"LD_LIBRARY_PATH", "/system/lib64"}};
    require(nex::build_proot_launch_plan(proot_config).error ==
                nex::ProotLaunchError::InvalidEnvironment,
            "PRoot rejects Android dynamic-loader variables in guest overrides");
    proot_config.environment_overrides = {{"WINEPREFIX", "/outside"}};
    require(nex::build_proot_launch_plan(proot_config).error ==
                nex::ProotLaunchError::InvalidEnvironment,
            "PRoot does not allow overriding its isolated Wine prefix");
    proot_config.environment_overrides.clear();

    const auto proot_started = nex::launch_proot(proot_config);
    require(proot_started.success(), "PRoot adapter starts executable without a shell");
    require(std::filesystem::is_directory(proot_base / "nex-proot-tmp"),
            "PRoot adapter creates its app-private temporary directory");
    auto proot_process = proot_started.process;
    const auto proot_wait = nex::wait_for_process(proot_process, 2000U);
    require(proot_wait.completed && proot_wait.exit_code == 0,
            "PRoot process handle reaps child and returns exit code");
    {
        std::ifstream log_input(proot_config.log_file_path);
        const std::string log_contents(
                (std::istreambuf_iterator<char>(log_input)),
                std::istreambuf_iterator<char>());
        require(log_contents.find("[NEX] PRoot process started") != std::string::npos,
                "PRoot launch captures child diagnostics to the requested log file");
        require(log_contents.find("chdir to guest working directory failed") == std::string::npos,
                "PRoot launch does not require host chdir into the guest bind directory");
    }

    const char* proot_c_game_args[] = {"--c-api"};
    NexProotLaunchConfig c_proot_config{};
    c_proot_config.proot_path = "/bin/true";
    c_proot_config.rootfs_path = rootfs.c_str();
    c_proot_config.box64_guest_path = "/usr/local/bin/box64";
    c_proot_config.wine_guest_path = "/opt/wine/bin/wine64";
    c_proot_config.prefix_path = prefix_directory.c_str();
    c_proot_config.windows_executable = game_executable.c_str();
    c_proot_config.working_directory = game_directory.c_str();
    c_proot_config.prefix_architecture = NEX_PREFIX_WIN64;
    const NexProotDriveMapping c_drive_mapping{drive_directory.c_str(), 'E'};
    c_proot_config.drive_mappings = &c_drive_mapping;
    c_proot_config.drive_mapping_count = 1U;
    c_proot_config.game_arguments = proot_c_game_args;
    c_proot_config.game_argument_count = 1U;
    unsigned int proot_c_error = 99U;
    int proot_c_errno = 99;
    void* proot_c_handle = nex_proot_launch(
        &c_proot_config, &proot_c_error, &proot_c_errno);
    require(proot_c_handle != nullptr && proot_c_error == 0U && proot_c_errno == 0,
            "C ABI launches PRoot adapter");
    NexProcessResult proot_c_result{-1, 0, 0};
    require(nex_process_wait(proot_c_handle, 2000U, &proot_c_result) == 1 &&
            proot_c_result.exit_code == 0,
            "C ABI waits for PRoot process completion");
    nex_process_destroy(proot_c_handle);
    std::filesystem::remove_all(proot_base);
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
