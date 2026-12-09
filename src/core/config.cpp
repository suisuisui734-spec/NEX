#include "nex/core/config.hpp"

namespace nex {
ValidationResult validate_config(const RuntimeConfig& config) {
    ValidationResult result{true, {}};
    if (config.log_level > 5U) {
        result.valid = false;
        result.errors.emplace_back("log_level must be between 0 and 5");
    }
    switch (config.profile) {
    case PerformanceProfile::Stability:
    case PerformanceProfile::Balanced:
    case PerformanceProfile::Performance:
        break;
    default:
        result.valid = false;
        result.errors.emplace_back("unsupported performance profile");
        break;
    }
    return result;
}

const char* profile_name(PerformanceProfile profile) noexcept {
    switch (profile) {
    case PerformanceProfile::Stability: return "stability";
    case PerformanceProfile::Balanced: return "balanced";
    case PerformanceProfile::Performance: return "performance";
    }
    return "unknown";
}
} // namespace nex
