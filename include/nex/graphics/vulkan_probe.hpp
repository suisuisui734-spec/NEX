#pragma once

#include <cstdint>
#include <string>
#include <vector>

namespace nex {

enum class GpuVendor : std::uint8_t {
    Unknown,
    Arm,
    Qualcomm,
    Imagination,
    Nvidia,
    Amd,
    Intel
};

enum class VulkanProbeStatus : std::uint8_t {
    Success,
    Unavailable,
    UnsupportedPlatform,
    Error
};

struct VulkanDeviceInfo {
    std::string name;
    GpuVendor vendor{GpuVendor::Unknown};
    std::uint32_t vendor_id{0};
    std::uint32_t device_id{0};
    std::uint32_t api_version{0};
    std::uint32_t driver_version{0};
    std::uint64_t device_local_memory_bytes{0};
    bool integrated{false};
    bool supports_timeline_semaphore{false};
    bool supports_descriptor_indexing{false};
};

struct VulkanProbeResult {
    VulkanProbeStatus status{VulkanProbeStatus::UnsupportedPlatform};
    std::int32_t native_result{0};
    std::vector<VulkanDeviceInfo> devices;
};

[[nodiscard]] GpuVendor classify_gpu_vendor(
    std::uint32_t vendor_id,
    const std::string& device_name);

[[nodiscard]] const char* gpu_vendor_name(GpuVendor vendor) noexcept;

// Android builds query the system Vulkan loader and physical devices.
// Non-Android builds return UnsupportedPlatform, keeping host tests portable.
[[nodiscard]] VulkanProbeResult probe_vulkan_devices();

} // namespace nex
