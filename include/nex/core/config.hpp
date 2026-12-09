#pragma once
#include <cstdint>
#include <string>
#include <vector>

namespace nex {
enum class PerformanceProfile : std::uint8_t { Stability, Balanced, Performance };

struct RuntimeConfig {
    PerformanceProfile profile{PerformanceProfile::Balanced};
    std::uint32_t log_level{2};
    bool enable_telemetry{true};
    bool prefer_mali_backend{true};
};

struct ValidationResult {
    bool valid{false};
    std::vector<std::string> errors;
};

[[nodiscard]] ValidationResult validate_config(const RuntimeConfig& config);
[[nodiscard]] const char* profile_name(PerformanceProfile profile) noexcept;
} // namespace nex
