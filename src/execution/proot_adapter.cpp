#include "nex/execution/proot_adapter.hpp"

#include <algorithm>
#include <cerrno>
#include <cctype>
#include <cstdlib>
#include <cstring>
#include <fcntl.h>
#include <limits.h>
#include <stdio.h>
#include <string>
#include <string_view>
#include <vector>

#include <sys/stat.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <unistd.h>

extern char** environ;

namespace nex {
namespace {

bool has_nul(const std::string& value) {
    return value.find('\0') != std::string::npos;
}

bool absolute_host_path(const std::string& value) {
    return !value.empty() && value.front() == '/' && !has_nul(value);
}

bool valid_drive_letter(char value) {
    return value >= 'D' && value <= 'Z';
}

bool valid_guest_path(const std::string& value) {
    if (value.size() < 2U || value.front() != '/' || value.back() == '/' ||
        has_nul(value) || value.find('\\') != std::string::npos ||
        value.find(':') != std::string::npos) {
        return false;
    }
    std::size_t start = 1U;
    while (start <= value.size()) {
        const auto end = value.find('/', start);
        const auto segment = value.substr(
            start, end == std::string::npos ? std::string::npos : end - start);
        if (segment.empty() || segment == "." || segment == "..") return false;
        if (end == std::string::npos) break;
        start = end + 1U;
    }
    return true;
}

bool is_directory(const std::string& path) {
    struct stat metadata {};
    return stat(path.c_str(), &metadata) == 0 && S_ISDIR(metadata.st_mode);
}

bool is_unix_socket(const std::string& path) {
    struct stat metadata {};
    return lstat(path.c_str(), &metadata) == 0 && S_ISSOCK(metadata.st_mode);
}

bool is_wine_builtin_executable(const std::string& value) {
    constexpr std::string_view prefix = "wine:";
    if (value.compare(0U, prefix.size(), prefix) != 0) return false;
    const std::string_view name(value.data() + prefix.size(), value.size() - prefix.size());
    if (name.empty() || name.find('/') != std::string_view::npos ||
        name.find('\\') != std::string_view::npos ||
        name.find(':') != std::string_view::npos || name == "." || name == "..") {
        return false;
    }
    return std::all_of(name.begin(), name.end(), [](unsigned char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
               (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.';
    });
}

bool is_regular_file(const std::string& path) {
    struct stat metadata {};
    return stat(path.c_str(), &metadata) == 0 && S_ISREG(metadata.st_mode);
}

bool is_executable(const std::string& path) {
    return is_regular_file(path) && access(path.c_str(), X_OK) == 0;
}

bool canonical_path(const std::string& input, std::string& output) {
    char resolved[PATH_MAX] {};
    if (realpath(input.c_str(), resolved) == nullptr) return false;
    output.assign(resolved);
    return true;
}

bool executable_guest_file(const std::string& rootfs, const std::string& guest_path) {
    std::string current = rootfs;
    const std::string relative = guest_path.substr(1U);
    std::size_t start = 0U;
    for (;;) {
        const auto end = relative.find('/', start);
        const std::string segment = relative.substr(
            start, end == std::string::npos ? std::string::npos : end - start);
        if (segment.empty()) return false;
        current += "/" + segment;
        struct stat metadata {};
        if (lstat(current.c_str(), &metadata) != 0) return false;
        if (end == std::string::npos) {
            return S_ISREG(metadata.st_mode) && access(current.c_str(), X_OK) == 0;
        }
        if (!S_ISDIR(metadata.st_mode)) return false;
        start = end + 1U;
    }
}

bool valid_environment_name(const std::string& name) {
    if (name.empty() || has_nul(name)) return false;
    const auto first = static_cast<unsigned char>(name.front());
    if (std::isalpha(first) == 0 && name.front() != '_') return false;
    for (const char value : name) {
        const auto character = static_cast<unsigned char>(value);
        if (std::isalnum(character) == 0 && value != '_') return false;
    }
    return true;
}

bool reserved_environment_name(const std::string& name) {
    return name.rfind("LD_", 0U) == 0U ||
           name == "WINEPREFIX" || name == "WINEARCH" ||
           name == "WINEDEBUG" || name == "HOME" || name == "TMPDIR" ||
           name == "PROOT_TMP_DIR" || name == "BOX64_NOBANNER" ||
           name == "BOX64_LD_LIBRARY_PATH" || name == "BOX64_PATH" ||
           name == "DISPLAY";
}

std::vector<std::string> merged_environment(
    const std::vector<ProcessEnvironmentVariable>& overrides) {
    std::vector<std::string> environment;
    std::vector<bool> applied(overrides.size(), false);
    for (char** current = environ; current != nullptr && *current != nullptr; ++current) {
        const std::string entry(*current);
        const auto separator = entry.find('=');
        if (separator == std::string::npos) continue;
        const auto key = entry.substr(0U, separator);
        // Android dynamic-loader variables belong to the host Bionic process.
        // Never leak host LD_* settings into the Debian/glibc guest.
        if (key.rfind("LD_", 0U) == 0U) continue;
        bool replaced = false;
        for (std::size_t index = 0U; index < overrides.size(); ++index) {
            if (overrides[index].name == key) {
                environment.emplace_back(key + "=" + overrides[index].value);
                applied[index] = true;
                replaced = true;
                break;
            }
        }
        if (!replaced) environment.emplace_back(entry);
    }
    for (std::size_t index = 0U; index < overrides.size(); ++index) {
        if (!applied[index]) {
            environment.emplace_back(
                overrides[index].name + "=" + overrides[index].value);
        }
    }
    return environment;
}

} // namespace

ProotLaunchPlan build_proot_launch_plan(const ProotLaunchConfig& config) {
    ProotLaunchPlan plan{};

    const bool wine_builtin = is_wine_builtin_executable(config.windows_executable);
    if (!absolute_host_path(config.proot_path) ||
        !absolute_host_path(config.rootfs_path) ||
        !absolute_host_path(config.prefix_path) ||
        (!wine_builtin && !absolute_host_path(config.windows_executable)) ||
        !absolute_host_path(config.working_directory) ||
        (!config.x_server_directory_path.empty() &&
         !absolute_host_path(config.x_server_directory_path)) ||
        (!config.log_file_path.empty() && !absolute_host_path(config.log_file_path)) ||
        !valid_guest_path(config.box64_guest_path) ||
        !valid_guest_path(config.wine_guest_path)) {
        plan.error = ProotLaunchError::InvalidPath;
        return plan;
    }

    if (!is_executable(config.proot_path)) {
        plan.error = ProotLaunchError::ProotNotExecutable;
        return plan;
    }
    if (!is_directory(config.rootfs_path)) {
        plan.error = ProotLaunchError::RootfsNotFound;
        return plan;
    }
    if (!is_directory(config.rootfs_path + "/tmp")) {
        plan.error = ProotLaunchError::RootfsNotFound;
        return plan;
    }
    if (!is_directory(config.prefix_path)) {
        plan.error = ProotLaunchError::PrefixNotFound;
        return plan;
    }
    if (!is_directory(config.working_directory)) {
        plan.error = ProotLaunchError::WorkingDirectoryNotFound;
        return plan;
    }
    if (!config.x_server_directory_path.empty()) {
        const std::string socket_path = config.x_server_directory_path + "/X0";
        if (!is_directory(config.x_server_directory_path) ||
            !is_unix_socket(socket_path)) {
            plan.error = ProotLaunchError::InvalidPath;
            return plan;
        }
    }
    if (!wine_builtin && !is_regular_file(config.windows_executable)) {
        plan.error = ProotLaunchError::GameExecutableNotFound;
        return plan;
    }

    std::string rootfs;
    std::string prefix;
    std::string game_directory;
    std::string game_executable;
    std::string x_server_directory;
    std::vector<ProotDriveMapping> drive_mappings;
    if (config.drive_mappings.size() > 16U) {
        plan.error = ProotLaunchError::InvalidPath;
        return plan;
    }
    std::vector<bool> used_drive_letters(26U, false);
    drive_mappings.reserve(config.drive_mappings.size());
    for (const auto& mapping : config.drive_mappings) {
        if (!valid_drive_letter(mapping.drive_letter) ||
            !absolute_host_path(mapping.host_path) ||
            mapping.host_path.find(':') != std::string::npos ||
            !is_directory(mapping.host_path) || access(mapping.host_path.c_str(), R_OK | X_OK) != 0) {
            plan.error = ProotLaunchError::InvalidPath;
            return plan;
        }
        const std::size_t letter_index =
            static_cast<std::size_t>(mapping.drive_letter - 'A');
        if (used_drive_letters[letter_index]) {
            plan.error = ProotLaunchError::InvalidPath;
            return plan;
        }
        used_drive_letters[letter_index] = true;
        std::string canonical_host;
        if (!canonical_path(mapping.host_path, canonical_host) ||
            canonical_host.find(':') != std::string::npos) {
            plan.error = ProotLaunchError::InvalidPath;
            return plan;
        }
        drive_mappings.push_back(ProotDriveMapping{mapping.drive_letter,
                                                   std::move(canonical_host)});
    }
    if (!canonical_path(config.rootfs_path, rootfs) ||
        !canonical_path(config.prefix_path, prefix) ||
        !canonical_path(config.working_directory, game_directory) ||
        (!wine_builtin && !canonical_path(config.windows_executable, game_executable)) ||
        (!config.x_server_directory_path.empty() &&
         !canonical_path(config.x_server_directory_path, x_server_directory))) {
        plan.error = ProotLaunchError::InvalidPath;
        return plan;
    }

    std::string relative_executable;
    if (wine_builtin) {
        relative_executable = config.windows_executable.substr(5U);
    } else {
        const std::string game_directory_prefix =
            game_directory == "/" ? "/" : game_directory + "/";
        if (game_executable.size() < game_directory_prefix.size() ||
            game_executable.compare(0U, game_directory_prefix.size(),
                                    game_directory_prefix) != 0) {
            plan.error = ProotLaunchError::GameExecutableNotFound;
            return plan;
        }
        relative_executable = game_executable.substr(game_directory_prefix.size());
    }

    if (rootfs.find(':') != std::string::npos ||
        prefix.find(':') != std::string::npos ||
        game_directory.find(':') != std::string::npos ||
        x_server_directory.find(':') != std::string::npos) {
        plan.error = ProotLaunchError::InvalidPath;
        return plan;
    }
    if (!executable_guest_file(rootfs, config.box64_guest_path)) {
        plan.error = ProotLaunchError::Box64NotFound;
        return plan;
    }
    // Box64 is an AArch64 glibc ELF. execve reports ENOENT when its PT_INTERP
    // loader is absent, even if the Box64 binary itself exists.
    const std::string arm64_loader = rootfs + "/lib/ld-linux-aarch64.so.1";
    if (!is_regular_file(arm64_loader) || access(arm64_loader.c_str(), X_OK) != 0) {
        plan.error = ProotLaunchError::RootfsLoaderNotFound;
        return plan;
    }
    if (!executable_guest_file(rootfs, config.wine_guest_path)) {
        plan.error = ProotLaunchError::WineNotFound;
        return plan;
    }

    for (std::size_t index = 0U; index < config.environment_overrides.size(); ++index) {
        const auto& variable = config.environment_overrides[index];
        const bool valid_managed_rcfile =
            variable.name == "BOX64_RCFILE" &&
            (variable.value == "/tmp/nex-box64-bootstrap.box64rc" ||
             variable.value == "/tmp/nex-container.box64rc");
        if (!valid_environment_name(variable.name) ||
            has_nul(variable.value) ||
            (reserved_environment_name(variable.name) && !valid_managed_rcfile) ||
            (variable.name == "BOX64_RCFILE" && !valid_managed_rcfile)) {
            plan.error = ProotLaunchError::InvalidEnvironment;
            return plan;
        }
        for (std::size_t previous = 0U; previous < index; ++previous) {
            if (config.environment_overrides[previous].name == variable.name) {
                plan.error = ProotLaunchError::InvalidEnvironment;
                return plan;
            }
        }
    }

    plan.proot_path = config.proot_path;
    plan.arguments = {
        "-0",
        "--kill-on-exit",
        "--ashmem-memfd",
        "-r", rootfs,
        "-b", "/dev",
        "-b", "/proc",
        "-b", "/sys",
        "-b", game_directory + ":/mnt/nex-game",
        "-b", prefix + ":/mnt/nex-prefix",
        "-w", "/mnt/nex-game",
        config.box64_guest_path,
        config.wine_guest_path,
        wine_builtin ? relative_executable : "/mnt/nex-game/" + relative_executable
    };
    if (!drive_mappings.empty()) {
        std::vector<std::string> mount_arguments;
        mount_arguments.reserve(drive_mappings.size() * 2U);
        for (const auto& mapping : drive_mappings) {
            const char lower_letter = static_cast<char>(
                std::tolower(static_cast<unsigned char>(mapping.drive_letter)));
            mount_arguments.emplace_back("-b");
            mount_arguments.emplace_back(mapping.host_path + ":/mnt/nex-drive-" +
                                         lower_letter);
        }
        plan.arguments.insert(plan.arguments.begin() + 15,
                              mount_arguments.begin(), mount_arguments.end());
    }
    if (!x_server_directory.empty()) {
        const std::vector<std::string> mount_arguments{
            "-b", x_server_directory + ":/tmp/.X11-unix"
        };
        plan.arguments.insert(plan.arguments.begin() + 15,
                              mount_arguments.begin(), mount_arguments.end());
    }
    for (const auto& argument : config.game_arguments) {
        if (has_nul(argument)) {
            plan.error = ProotLaunchError::InvalidEnvironment;
            plan.arguments.clear();
            return plan;
        }
        plan.arguments.emplace_back(argument);
    }

    plan.environment_overrides = {
        {"WINEPREFIX", "/mnt/nex-prefix"},
        {"WINEARCH", config.prefix_architecture == PrefixArchitecture::Win32
            ? "win32" : "win64"},
        {"WINEDEBUG", "+timestamp,+pid,+tid,+err"},
        {"HOME", "/root"},
        {"TMPDIR", "/tmp"},
        {"BOX64_NOBANNER", "1"},
        {"BOX64_LD_LIBRARY_PATH",
            "/usr/lib/box64-x86_64-linux-gnu:/lib/x86_64-linux-gnu:"
            "/usr/lib/x86_64-linux-gnu:/opt/wine/lib/wine/x86_64-unix:/opt/wine/lib"},
        {"BOX64_PATH", "/opt/wine/bin:/usr/local/bin:/usr/bin:/bin"},
        {"PATH", "/opt/wine/bin:/usr/local/bin:/usr/bin:/bin"},
        {"BOX64_LOG", "1"},
        {"WINEDLLPATH", "/opt/wine/lib/wine"}
    };
    if (!config.log_file_path.empty()) {
        const auto separator = config.log_file_path.find_last_of('/');
        const std::string parent = separator == 0U
            ? std::string("/") : config.log_file_path.substr(0U, separator);
        plan.proot_tmp_directory_path =
            (parent == "/" ? parent : parent + "/") + "nex-proot-tmp";
        plan.environment_overrides.emplace_back(
            ProcessEnvironmentVariable{"PROOT_TMP_DIR", plan.proot_tmp_directory_path});
    }
    if (!x_server_directory.empty()) {
        plan.environment_overrides.emplace_back(
            ProcessEnvironmentVariable{"DISPLAY", ":0"});
    }
    for (const auto& variable : config.environment_overrides) {
        plan.environment_overrides.emplace_back(variable);
    }
    return plan;
}

ProotLaunchResult launch_proot(const ProotLaunchConfig& config) {
    const auto plan = build_proot_launch_plan(config);
    ProotLaunchResult result{};
    if (!plan.valid()) {
        result.error = plan.error;
        return result;
    }

    std::vector<std::string> arguments;
    arguments.reserve(plan.arguments.size() + 1U);
    arguments.emplace_back(plan.proot_path);
    arguments.insert(arguments.end(), plan.arguments.begin(), plan.arguments.end());

    std::vector<char*> argv;
    argv.reserve(arguments.size() + 1U);
    for (auto& argument : arguments) argv.push_back(argument.data());
    argv.push_back(nullptr);

    auto environment = merged_environment(plan.environment_overrides);
    std::vector<char*> envp;
    envp.reserve(environment.size() + 1U);
    for (auto& entry : environment) envp.push_back(entry.data());
    envp.push_back(nullptr);

    // PRoot runs on Android/Bionic, where /tmp may not exist. Give PRoot an
    // app-private scratch directory for its glue rootfs and F2FS workaround.
    if (!plan.proot_tmp_directory_path.empty()) {
        if (mkdir(plan.proot_tmp_directory_path.c_str(), S_IRWXU) != 0 &&
            errno != EEXIST) {
            result.error = ProotLaunchError::ProotTempDirectoryFailed;
            result.system_error = errno;
            return result;
        }
        if (chmod(plan.proot_tmp_directory_path.c_str(), S_IRWXU) != 0 ||
            !is_directory(plan.proot_tmp_directory_path) ||
            access(plan.proot_tmp_directory_path.c_str(), W_OK | X_OK) != 0) {
            result.error = ProotLaunchError::ProotTempDirectoryFailed;
            result.system_error = errno == 0 ? EACCES : errno;
            return result;
        }
    }

    // Open the log before fork: the child then performs only async-signal-safe
    // descriptor operations before execve, which is important in the Android VM.
    int log_fd = -1;
    if (!config.log_file_path.empty()) {
        log_fd = open(config.log_file_path.c_str(),
                      O_WRONLY | O_CREAT | O_APPEND | O_CLOEXEC,
                      S_IRUSR | S_IWUSR);
        if (log_fd >= 0) (void)fchmod(log_fd, S_IRUSR | S_IWUSR);
    }

    const pid_t child = fork();
    if (child < 0) {
        const int error = errno;
        if (log_fd >= 0) close(log_fd);
        result.error = ProotLaunchError::ForkFailed;
        result.system_error = error;
        return result;
    }
    if (child == 0) {
        if (log_fd >= 0) {
            (void)dup2(log_fd, STDOUT_FILENO);
            (void)dup2(log_fd, STDERR_FILENO);
            close(log_fd);
            static constexpr char marker[] = "\n[NEX] PRoot process started; guest cwd will be set by PRoot to /mnt/nex-game.\n";
            (void)write(STDERR_FILENO, marker, sizeof(marker) - 1U);
        }
        // The game directory is bind-mounted at /mnt/nex-game and PRoot's -w
        // option changes directory inside the guest. The Android host process
        // must not chdir into external storage before execve: Android scoped
        // storage can allow file access while denying use as the process cwd.
        execve(plan.proot_path.c_str(), argv.data(), envp.data());
        static constexpr char message[] = "[NEX] execve of PRoot failed.\n";
        (void)write(STDERR_FILENO, message, sizeof(message) - 1U);
        _exit(127);
    }
    if (log_fd >= 0) close(log_fd);

    result.process.pid = static_cast<int>(child);
    return result;
}

} // namespace nex
