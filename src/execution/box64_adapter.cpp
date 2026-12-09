#include "nex/execution/box64_adapter.hpp"

#include <cerrno>
#include <cctype>
#include <chrono>
#include <cstdlib>
#include <string>
#include <thread>
#include <vector>

#include <sys/stat.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <unistd.h>

extern char** environ;

namespace nex {
namespace {

bool has_embedded_nul(const std::string& value) {
    return value.find('\0') != std::string::npos;
}

bool is_absolute_path(const std::string& value) {
    return !value.empty() && value.front() == '/' && !has_embedded_nul(value);
}

bool is_regular_file(const std::string& path) {
    struct stat metadata {};
    return stat(path.c_str(), &metadata) == 0 && S_ISREG(metadata.st_mode);
}

bool is_directory(const std::string& path) {
    struct stat metadata {};
    return stat(path.c_str(), &metadata) == 0 && S_ISDIR(metadata.st_mode);
}

bool is_executable_file(const std::string& path) {
    return is_regular_file(path) && access(path.c_str(), X_OK) == 0;
}

bool valid_environment_name(const std::string& name) {
    if (name.empty() || has_embedded_nul(name)) {
        return false;
    }
    const auto first = static_cast<unsigned char>(name.front());
    if (!(std::isalpha(first) != 0 || name.front() == '_')) {
        return false;
    }
    for (const char character : name) {
        const auto value = static_cast<unsigned char>(character);
        if (!(std::isalnum(value) != 0 || character == '_')) {
            return false;
        }
    }
    return true;
}

} // namespace

Box64LaunchResult launch_box64(const Box64LaunchConfig& config) {
    Box64LaunchResult result{};

    if (!is_absolute_path(config.box64_path) ||
        !is_absolute_path(config.wine_path) ||
        !is_absolute_path(config.windows_executable) ||
        !is_absolute_path(config.working_directory)) {
        result.error = LaunchError::InvalidPath;
        return result;
    }

    if (!is_executable_file(config.box64_path)) {
        result.error = LaunchError::Box64NotExecutable;
        result.system_error = errno;
        return result;
    }
    if (!is_executable_file(config.wine_path)) {
        result.error = LaunchError::WineNotExecutable;
        result.system_error = errno;
        return result;
    }
    if (!is_regular_file(config.windows_executable)) {
        result.error = LaunchError::GameExecutableNotFound;
        result.system_error = errno;
        return result;
    }
    if (!is_directory(config.working_directory)) {
        result.error = LaunchError::WorkingDirectoryNotFound;
        result.system_error = errno;
        return result;
    }

    for (const auto& variable : config.environment_overrides) {
        if (!valid_environment_name(variable.name) ||
            has_embedded_nul(variable.value)) {
            result.error = LaunchError::InvalidArgument;
            return result;
        }
    }

    std::vector<std::string> arguments;
    arguments.reserve(config.game_arguments.size() + 3U);
    arguments.emplace_back(config.box64_path);
    arguments.emplace_back(config.wine_path);
    arguments.emplace_back(config.windows_executable);
    for (const auto& argument : config.game_arguments) {
        if (has_embedded_nul(argument)) {
            result.error = LaunchError::InvalidArgument;
            return result;
        }
        arguments.emplace_back(argument);
    }

    std::vector<char*> argv;
    argv.reserve(arguments.size() + 1U);
    for (auto& argument : arguments) {
        argv.push_back(argument.data());
    }
    argv.push_back(nullptr);

    // Prepare the complete environment before fork so the child only performs
    // async-signal-safe setup before execve.
    std::vector<std::string> environment;
    std::vector<bool> override_applied(config.environment_overrides.size(), false);
    for (char** current = environ; current != nullptr && *current != nullptr; ++current) {
        std::string entry(*current);
        const auto separator = entry.find('=');
        if (separator == std::string::npos) {
            continue;
        }
        const std::string key = entry.substr(0U, separator);
        bool replaced = false;
        for (std::size_t index = 0U;
             index < config.environment_overrides.size(); ++index) {
            const auto& variable = config.environment_overrides[index];
            if (variable.name == key) {
                environment.emplace_back(variable.name + "=" + variable.value);
                override_applied[index] = true;
                replaced = true;
                break;
            }
        }
        if (!replaced) {
            environment.emplace_back(entry);
        }
    }
    for (std::size_t index = 0U;
         index < config.environment_overrides.size(); ++index) {
        if (!override_applied[index]) {
            const auto& variable = config.environment_overrides[index];
            environment.emplace_back(variable.name + "=" + variable.value);
        }
    }

    std::vector<char*> envp;
    envp.reserve(environment.size() + 1U);
    for (auto& entry : environment) {
        envp.push_back(entry.data());
    }
    envp.push_back(nullptr);

    const pid_t child = fork();
    if (child < 0) {
        result.error = LaunchError::ForkFailed;
        result.system_error = errno;
        return result;
    }

    if (child == 0) {
        if (chdir(config.working_directory.c_str()) != 0) {
            _exit(126);
        }
        for (const auto& variable : config.environment_overrides) {
        }
        execve(config.box64_path.c_str(), argv.data(), envp.data());
        _exit(127);
    }

    result.process.pid = static_cast<int>(child);
    return result;
}

ProcessWaitResult wait_for_process(ProcessHandle& process, std::uint64_t timeout_ms) {
    ProcessWaitResult result{};
    if (!process.valid()) {
        result.system_error = EINVAL;
        return result;
    }

    const auto start = std::chrono::steady_clock::now();
    const auto timeout = std::chrono::milliseconds(timeout_ms);

    for (;;) {
        int status = 0;
        const pid_t waited = waitpid(static_cast<pid_t>(process.pid), &status, WNOHANG);
        if (waited == static_cast<pid_t>(process.pid)) {
            result.completed = true;
            if (WIFEXITED(status)) {
                result.exit_code = WEXITSTATUS(status);
            } else if (WIFSIGNALED(status)) {
                result.termination_signal = WTERMSIG(status);
            }
            process.pid = -1;
            return result;
        }
        if (waited < 0) {
            if (errno == EINTR) {
                continue;
            }
            result.system_error = errno;
            return result;
        }

        if (timeout_ms == 0U ||
            std::chrono::steady_clock::now() - start >= timeout) {
            result.timed_out = timeout_ms != 0U;
            return result;
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(2));
    }
}

bool terminate_process(const ProcessHandle& process, int signal_number) noexcept {
    if (!process.valid() || signal_number <= 0) {
        return false;
    }
    return kill(static_cast<pid_t>(process.pid), signal_number) == 0;
}

} // namespace nex
