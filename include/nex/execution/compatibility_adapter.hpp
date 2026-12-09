#pragma once

#include "nex/execution/box64_adapter.hpp"

#include <cstdint>
#include <string>
#include <vector>

namespace nex {

enum class CompatibilityRuntimeKind : std::uint8_t {
    Wine,
    ProtonWineBinary
};

enum class PrefixArchitecture : std::uint8_t {
    Win32,
    Win64
};

enum class CompatibilityError : std::uint8_t {
    None,
    InvalidPath,
    Box64NotExecutable,
    RuntimeNotExecutable,
    PrefixNotFound,
    GameExecutableNotFound,
    WorkingDirectoryNotFound,
    InvalidEnvironment,
    UnsupportedExecutionModel,
};

struct CompatibilityConfig {
    CompatibilityRuntimeKind runtime_kind{CompatibilityRuntimeKind::Wine};
    PrefixArchitecture prefix_architecture{PrefixArchitecture::Win64};

    std::string box64_path;
    // For ProtonWineBinary, this must be the actual Wine ELF inside the
    // Proton distribution, not the Proton shell/Python launcher.
    std::string runtime_wine_binary_path;
    std::string prefix_path;
    std::string windows_executable;
    std::string working_directory;

    std::vector<std::string> game_arguments;
    std::vector<ProcessEnvironmentVariable> environment_overrides;
    bool disable_wine_debug{true};
};

struct CompatibilityLaunchPlan {
    CompatibilityError error{CompatibilityError::None};
    CompatibilityRuntimeKind runtime_kind{CompatibilityRuntimeKind::Wine};
    PrefixArchitecture prefix_architecture{PrefixArchitecture::Win64};
    Box64LaunchConfig process_config{};

    [[nodiscard]] bool valid() const noexcept {
        return error == CompatibilityError::None;
    }
};

struct CompatibilityLaunchResult {
    CompatibilityError compatibility_error{CompatibilityError::None};
    Box64LaunchResult process_result{};

    [[nodiscard]] bool success() const noexcept {
        return compatibility_error == CompatibilityError::None &&
               process_result.success();
    }
};

// Builds a validated Box64 -> Wine ELF -> Windows executable launch plan.
// The prefix must already exist; this function never runs wineboot or mutates it.
[[nodiscard]] CompatibilityLaunchPlan build_compatibility_launch_plan(
    const CompatibilityConfig& config);

// Convenience wrapper that builds the plan and starts its child process.
[[nodiscard]] CompatibilityLaunchResult launch_compatibility(
    const CompatibilityConfig& config);

} // namespace nex
