#pragma once

#include "nex/execution/compatibility_adapter.hpp"

#include <string>
#include <vector>

namespace nex {

enum class ProotLaunchError : unsigned char {
    None,
    InvalidPath,
    ProotNotExecutable,
    RootfsNotFound,
    Box64NotFound,
    WineNotFound,
    PrefixNotFound,
    GameExecutableNotFound,
    WorkingDirectoryNotFound,
    InvalidEnvironment,
    ForkFailed,
    ProotTempDirectoryFailed,
    RootfsLoaderNotFound
};

struct ProotDriveMapping {
    char drive_letter{'D'};
    std::string host_path;
};

struct ProotLaunchConfig {
    std::string proot_path;
    std::string rootfs_path;
    std::string box64_guest_path;
    std::string wine_guest_path;
    std::string prefix_path;
    std::string windows_executable;
    std::string working_directory;
    std::string x_server_directory_path;
    std::string log_file_path;
    PrefixArchitecture prefix_architecture{PrefixArchitecture::Win64};
    std::vector<std::string> game_arguments;
    std::vector<ProcessEnvironmentVariable> environment_overrides;
    std::vector<ProotDriveMapping> drive_mappings;
};

struct ProotLaunchPlan {
    ProotLaunchError error{ProotLaunchError::None};
    std::string proot_path;
    std::string proot_tmp_directory_path;
    std::vector<std::string> arguments;
    std::vector<ProcessEnvironmentVariable> environment_overrides;

    [[nodiscard]] bool valid() const noexcept {
        return error == ProotLaunchError::None;
    }
};

struct ProotLaunchResult {
    ProotLaunchError error{ProotLaunchError::None};
    ProcessHandle process{};
    int system_error{0};

    [[nodiscard]] bool success() const noexcept {
        return error == ProotLaunchError::None && process.valid();
    }
};

[[nodiscard]] ProotLaunchPlan build_proot_launch_plan(const ProotLaunchConfig& config);
[[nodiscard]] ProotLaunchResult launch_proot(const ProotLaunchConfig& config);

} // namespace nex
