# Graphics capability detection

NEX probes the Android system Vulkan implementation; it does not install or replace a vendor driver.

## Current probe

On Android, the native probe creates a minimal Vulkan instance and enumerates physical devices. It records the device name, vendor/device identifiers, Vulkan API and driver versions, device-local heap size, integrated/discrete classification, and the availability of timeline-semaphore and descriptor-indexing support.

GPU vendor identification uses the Vulkan vendor identifier first and a conservative device-name fallback second. An unrecognized device stays `Unknown`; NEX must not guess a driver from the Android model name.

On non-Android hosts, the probe returns `UnsupportedPlatform`. Vendor classification remains unit-testable on the host.

## Mali policy

- ARM Mali/Immortalis devices are identified as ARM GPUs.
- Use the Vulkan implementation exposed by Android/the device vendor.
- Never force Qualcomm Turnip on Mali.
- Do not claim DXVK, VKD3D-Proton, or game compatibility based only on enumeration. Those require separate runtime and feature validation.
- Vulkan enumeration does not prove that a window surface can be created or that a game will render correctly.

## Next validation

A device integration test should capture the physical-device name, Vulkan API/driver versions, extension support, and actual surface/swapchain creation on representative ARM Mali devices. Performance decisions must use measured frame-time and thermal data.
