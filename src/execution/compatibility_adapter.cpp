#include "nex/execution/compatibility_adapter.hpp"

#include <cctype>
#include <string>
#include <sys/stat.h>
#include <unistd.h>
#include <utility>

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

bool reserved_environment_name(const std::string& name) {
    return name == "WINEPREFIX";
}

} // namespace

CompatibilityLaunchPlan build_compatibility_launch_plan(
    const CompatibilityConfig& config) {
    CompatibilityLaunchPlan plan{};
    plan.runtime_kind = config.runtime_kind;
    plan.prefix_architecture = config.prefix_architecture;

#if defined(__ANDROID__)
    // Standard Linux Box64 and Wine binaries require a glibc Linux userspace.
    // Android/Bionic cannot directly host that execution path; use the PRoot
    // adapter once it is implemented instead of attempting an invalid execve.
    (void)config;
    plan.error = CompatibilityError::UnsupportedExecutionModel;
    return plan;
#endif

    if (!is_absolute_path(config.box64_path) ||
        !is_absolute_path(config.runtime_wine_binary_path) ||
        !is_absolute_path(config.prefix_path) ||
        !is_absolute_path(config.windows_executable) ||
        !is_absolute_path(config.working_directory)) {
        plan.error = CompatibilityError::InvalidPath;
        return plan;
    }

    if (!is_executable_file(config.box64_path)) {
        plan.error = CompatibilityError::Box64NotExecutable;
        return plan;
    }
    if (!is_executable_file(config.runtime_wine_binary_path)) {
        plan.error = CompatibilityError::RuntimeNotExecutable;
        return plan;
    }
    if (!is_directory(config.prefix_path)) {
        plan.error = CompatibilityError::PrefixNotFound;
        return plan;
    }
    if (!is_regular_file(config.windows_executable)) {
        plan.error = CompatibilityError::GameExecutableNotFound;
        return plan;
    }
    if (!is_directory(config.working_directory)) {
        plan.error = CompatibilityError::WorkingDirectoryNotFound;
        return plan;
    }

    for (std::size_t index = 0U;
         index < config.environment_overrides.size(); ++index) {
        const auto& variable = config.environment_overrides[index];
        if (!valid_environment_name(variable.name) ||
            has_embedded_nul(variable.value) ||
            reserved_environment_name(variable.name) ||
            (config.disable_wine_debug && variable.name == "WINEDEBUG")) {
            plan.error = CompatibilityError::InvalidEnvironment;
            return plan;
        }
        for (std::size_t previous = 0U; previous < index; ++previous) {
            if (config.environment_overrides[previous].name == variable.name) {
                plan.error = CompatibilityError::InvalidEnvironment;
                return plan;
            }
        }
    }

    plan.process_config.box64_path = config.box64_path;
    plan.process_config.wine_path = config.runtime_wine_binary_path;
    plan.process_config.windows_executable = config.windows_executable;
    plan.process_config.working_directory = config.working_directory;
    plan.process_config.game_arguments = config.game_arguments;
    plan.process_config.environment_overrides.reserve(
        config.environment_overrides.size() + 2U);
    plan.process_config.environment_overrides.push_back(
        ProcessEnvironmentVariable{"WINEPREFIX", config.prefix_path});
    if (config.disable_wine_debug) {
        plan.process_config.environment_overrides.push_back(
            ProcessEnvironmentVariable{"WINEDEBUG", "-all"});
    }
    for (const auto& variable : config.environment_overrides) {
        plan.process_config.environment_overrides.push_back(variable);
    }

    return plan;
}

CompatibilityLaunchResult launch_compatibility(
    const CompatibilityConfig& config) {
    const auto plan = build_compatibility_launch_plan(config);
    CompatibilityLaunchResult result{};
    if (!plan.valid()) {
        result.compatibility_error = plan.error;
        return result;
    }
    result.process_result = launch_box64(plan.process_config);
    return result;
}

} // namespace nex
