#include "nex/graphics/vulkan_probe.hpp"

#include <algorithm>
#include <cctype>
#include <limits>
#include <string_view>
#include <utility>
#include <vector>

#if defined(__ANDROID__)
#include <vulkan/vulkan.h>
#endif

namespace nex {

GpuVendor classify_gpu_vendor(std::uint32_t vendor_id, const std::string& device_name) {
    // PCI-style IDs commonly exposed by Vulkan drivers.
    switch (vendor_id) {
    case 0x13B5U: return GpuVendor::Arm;
    case 0x5143U: return GpuVendor::Qualcomm;
    case 0x1010U: return GpuVendor::Imagination;
    case 0x10DEU: return GpuVendor::Nvidia;
    case 0x1002U: return GpuVendor::Amd;
    case 0x8086U: return GpuVendor::Intel;
    default: break;
    }

    std::string lowered;
    lowered.reserve(device_name.size());
    for (const unsigned char character : device_name) {
        lowered.push_back(static_cast<char>(std::tolower(character)));
    }

    if (lowered.find("mali") != std::string::npos ||
        lowered.find("immortalis") != std::string::npos ||
        lowered.find("arm") != std::string::npos) {
        return GpuVendor::Arm;
    }
    if (lowered.find("adreno") != std::string::npos ||
        lowered.find("qualcomm") != std::string::npos) {
        return GpuVendor::Qualcomm;
    }
    if (lowered.find("powervr") != std::string::npos ||
        lowered.find("imagination") != std::string::npos) {
        return GpuVendor::Imagination;
    }
    if (lowered.find("nvidia") != std::string::npos ||
        lowered.find("geforce") != std::string::npos) {
        return GpuVendor::Nvidia;
    }
    if (lowered.find("radeon") != std::string::npos ||
        lowered.find("amd") != std::string::npos) {
        return GpuVendor::Amd;
    }
    if (lowered.find("intel") != std::string::npos) {
        return GpuVendor::Intel;
    }
    return GpuVendor::Unknown;
}

const char* gpu_vendor_name(GpuVendor vendor) noexcept {
    switch (vendor) {
    case GpuVendor::Arm: return "ARM";
    case GpuVendor::Qualcomm: return "Qualcomm";
    case GpuVendor::Imagination: return "Imagination";
    case GpuVendor::Nvidia: return "NVIDIA";
    case GpuVendor::Amd: return "AMD";
    case GpuVendor::Intel: return "Intel";
    case GpuVendor::Unknown: return "Unknown";
    }
    return "Unknown";
}

#if defined(__ANDROID__)
namespace {

bool has_extension(const std::vector<VkExtensionProperties>& extensions,
                   std::string_view requested) {
    return std::any_of(extensions.begin(), extensions.end(),
        [requested](const VkExtensionProperties& extension) {
            return requested == extension.extensionName;
        });
}

bool api_at_least(std::uint32_t version, std::uint32_t major, std::uint32_t minor) {
    const auto actual_major = VK_VERSION_MAJOR(version);
    const auto actual_minor = VK_VERSION_MINOR(version);
    return actual_major > major || (actual_major == major && actual_minor >= minor);
}

std::uint64_t device_local_memory(const VkPhysicalDeviceMemoryProperties& memory) {
    std::uint64_t total = 0;
    for (std::uint32_t i = 0; i < memory.memoryHeapCount; ++i) {
        const auto& heap = memory.memoryHeaps[i];
        if ((heap.flags & VK_MEMORY_HEAP_DEVICE_LOCAL_BIT) == 0U) {
            continue;
        }
        const auto bytes = static_cast<std::uint64_t>(heap.size);
        if (bytes > std::numeric_limits<std::uint64_t>::max() - total) {
            return std::numeric_limits<std::uint64_t>::max();
        }
        total += bytes;
    }
    return total;
}

} // namespace
#endif

VulkanProbeResult probe_vulkan_devices() {
    VulkanProbeResult result{};
#if defined(__ANDROID__)
    VkApplicationInfo application_info{};
    application_info.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
    application_info.pApplicationName = "NEX";
    application_info.applicationVersion = 1U;
    application_info.pEngineName = "NEX";
    application_info.engineVersion = 1U;
    application_info.apiVersion = VK_API_VERSION_1_0;

    VkInstanceCreateInfo instance_info{};
    instance_info.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
    instance_info.pApplicationInfo = &application_info;

    VkInstance instance = VK_NULL_HANDLE;
    const VkResult create_result = vkCreateInstance(&instance_info, nullptr, &instance);
    result.native_result = static_cast<std::int32_t>(create_result);
    if (create_result != VK_SUCCESS) {
        result.status = (create_result == VK_ERROR_INCOMPATIBLE_DRIVER ||
                         create_result == VK_ERROR_INITIALIZATION_FAILED)
                            ? VulkanProbeStatus::Unavailable
                            : VulkanProbeStatus::Error;
        return result;
    }

    std::uint32_t device_count = 0;
    VkResult enumerate_result = vkEnumeratePhysicalDevices(instance, &device_count, nullptr);
    if (enumerate_result != VK_SUCCESS || device_count == 0U) {
        result.status = VulkanProbeStatus::Unavailable;
        result.native_result = static_cast<std::int32_t>(enumerate_result);
        vkDestroyInstance(instance, nullptr);
        return result;
    }

    std::vector<VkPhysicalDevice> physical_devices(device_count);
    enumerate_result = vkEnumeratePhysicalDevices(
        instance, &device_count, physical_devices.data());
    if (enumerate_result != VK_SUCCESS && enumerate_result != VK_INCOMPLETE) {
        result.status = VulkanProbeStatus::Error;
        result.native_result = static_cast<std::int32_t>(enumerate_result);
        vkDestroyInstance(instance, nullptr);
        return result;
    }
    physical_devices.resize(device_count);

    result.devices.reserve(physical_devices.size());
    for (const VkPhysicalDevice physical_device : physical_devices) {
        VkPhysicalDeviceProperties properties{};
        vkGetPhysicalDeviceProperties(physical_device, &properties);

        VkPhysicalDeviceMemoryProperties memory_properties{};
        vkGetPhysicalDeviceMemoryProperties(physical_device, &memory_properties);

        std::uint32_t extension_count = 0;
        std::vector<VkExtensionProperties> extensions;
        if (vkEnumerateDeviceExtensionProperties(
                physical_device, nullptr, &extension_count, nullptr) == VK_SUCCESS &&
            extension_count > 0U) {
            extensions.resize(extension_count);
            const VkResult extension_result = vkEnumerateDeviceExtensionProperties(
                physical_device, nullptr, &extension_count, extensions.data());
            if (extension_result == VK_SUCCESS || extension_result == VK_INCOMPLETE) {
                extensions.resize(extension_count);
            } else {
                extensions.clear();
            }
        }

        VulkanDeviceInfo device{};
        device.name = properties.deviceName;
        device.vendor_id = properties.vendorID;
        device.device_id = properties.deviceID;
        device.vendor = classify_gpu_vendor(device.vendor_id, device.name);
        device.api_version = properties.apiVersion;
        device.driver_version = properties.driverVersion;
        device.device_local_memory_bytes = device_local_memory(memory_properties);
        device.integrated = properties.deviceType == VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU;
        device.supports_timeline_semaphore =
            api_at_least(properties.apiVersion, 1U, 2U) ||
            has_extension(extensions, "VK_KHR_timeline_semaphore");
        device.supports_descriptor_indexing =
            api_at_least(properties.apiVersion, 1U, 2U) ||
            has_extension(extensions, "VK_EXT_descriptor_indexing");
        result.devices.emplace_back(std::move(device));
    }

    vkDestroyInstance(instance, nullptr);
    result.status = result.devices.empty()
        ? VulkanProbeStatus::Unavailable
        : VulkanProbeStatus::Success;
    result.native_result = static_cast<std::int32_t>(VK_SUCCESS);
#else
    result.status = VulkanProbeStatus::UnsupportedPlatform;
#endif
    return result;
}

} // namespace nex
