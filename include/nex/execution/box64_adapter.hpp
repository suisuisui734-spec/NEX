#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace nex {

struct ProcessEnvironmentVariable {
    std::string name;
    std::string value;
};

struct Box64LaunchConfig {
    std::string box64_path;
    std::string wine_path;
    std::string windows_executable;
    std::string working_directory;
    std::vector<std::string> game_arguments;
    std::vector<ProcessEnvironmentVariable> environment_overrides;
};

enum class LaunchError : std::uint8_t {
    None,
    InvalidPath,
    Box64NotExecutable,
    WineNotExecutable,
    GameExecutableNotFound,
    WorkingDirectoryNotFound,
    InvalidArgument,
    ForkFailed
};

struct ProcessHandle {
    int pid{-1};
    [[nodiscard]] bool valid() const noexcept { return pid > 0; }
};

struct ProcessWaitResult {
    bool completed{false};
    bool timed_out{false};
    int exit_code{-1};
    int termination_signal{0};
    int system_error{0};
};

struct Box64LaunchResult {
    ProcessHandle process{};
    LaunchError error{LaunchError::None};
    int system_error{0};
    [[nodiscard]] bool success() const noexcept {
        return error == LaunchError::None && process.valid();
    }
};

// Launches without a shell. Environment overrides apply only to the child.
[[nodiscard]] Box64LaunchResult launch_box64(const Box64LaunchConfig& config);

// timeout_ms == 0 performs a non-blocking poll.
[[nodiscard]] ProcessWaitResult wait_for_process(
    ProcessHandle& process,
    std::uint64_t timeout_ms);

[[nodiscard]] bool terminate_process(
    const ProcessHandle& process,
    int signal_number = 15) noexcept;

} // namespace nex
