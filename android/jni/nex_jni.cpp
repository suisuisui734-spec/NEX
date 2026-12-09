#include <jni.h>

#include "nex/core/config.hpp"
#include "nex/graphics/vulkan_probe.hpp"
#include "nex/nex.h"

#include <cstdint>
#include <cstdio>
#include <exception>
#include <sstream>
#include <string>

namespace {

jlong native_create_runtime(JNIEnv*, jclass) noexcept {
    try {
        return static_cast<jlong>(
            reinterpret_cast<std::uintptr_t>(nex_runtime_create()));
    } catch (...) {
        return 0;
    }
}

jboolean native_initialize_runtime(
    JNIEnv*, jclass, jlong handle, jint profile, jint log_level,
    jboolean telemetry, jboolean prefer_mali) noexcept {
    if (handle == 0 || profile < 0 || profile > 2 ||
        log_level < 0 || log_level > 5) {
        return JNI_FALSE;
    }

    NexRuntimeConfig config{};
    config.profile = static_cast<unsigned int>(profile);
    config.log_level = static_cast<unsigned int>(log_level);
    config.enable_telemetry = telemetry == JNI_TRUE;
    config.prefer_mali_backend = prefer_mali == JNI_TRUE;

    return nex_runtime_initialize(
        reinterpret_cast<void*>(static_cast<std::uintptr_t>(handle)),
        &config) == 1 ? JNI_TRUE : JNI_FALSE;
}

jboolean native_start_runtime(JNIEnv*, jclass, jlong handle) noexcept {
    if (handle == 0) return JNI_FALSE;
    return nex_runtime_start(
        reinterpret_cast<void*>(static_cast<std::uintptr_t>(handle))) == 1
        ? JNI_TRUE : JNI_FALSE;
}

jboolean native_stop_runtime(JNIEnv*, jclass, jlong handle) noexcept {
    if (handle == 0) return JNI_FALSE;
    return nex_runtime_stop(
        reinterpret_cast<void*>(static_cast<std::uintptr_t>(handle))) == 1
        ? JNI_TRUE : JNI_FALSE;
}

jint native_runtime_state(JNIEnv*, jclass, jlong handle) noexcept {
    if (handle == 0) return 4;
    return static_cast<jint>(nex_runtime_state(
        reinterpret_cast<void*>(static_cast<std::uintptr_t>(handle))));
}

void native_destroy_runtime(JNIEnv*, jclass, jlong handle) noexcept {
    if (handle == 0) return;
    nex_runtime_destroy(
        reinterpret_cast<void*>(static_cast<std::uintptr_t>(handle)));
}

std::string json_escape(const std::string& input) {
    std::ostringstream output;
    for (const unsigned char value : input) {
        switch (value) {
        case '"': output << "\\\""; break;
        case '\\': output << "\\\\"; break;
        case '\n': output << "\\n"; break;
        case '\r': output << "\\r"; break;
        case '\t': output << "\\t"; break;
        default:
            if (value < 0x20U) {
                constexpr char hex[] = "0123456789abcdef";
                output << "\\u00" << hex[(value >> 4U) & 0x0FU]
                       << hex[value & 0x0FU];
            } else {
                output << static_cast<char>(value);
            }
            break;
        }
    }
    return output.str();
}

jstring native_graphics_summary(JNIEnv* env, jclass) noexcept {
    try {
        const auto result = nex::probe_vulkan_devices();
        std::ostringstream json;
        json << "{\"status\":" << static_cast<unsigned int>(result.status)
             << ",\"nativeResult\":" << result.native_result
             << ",\"devices\":[";
        for (std::size_t index = 0; index < result.devices.size(); ++index) {
            if (index != 0U) json << ',';
            const auto& device = result.devices[index];
            json << "{"
                 << "\"name\":\"" << json_escape(device.name) << "\","
                 << "\"vendor\":\"" << nex::gpu_vendor_name(device.vendor) << "\","
                 << "\"vendorId\":" << device.vendor_id << ','
                 << "\"deviceId\":" << device.device_id << ','
                 << "\"apiVersion\":" << device.api_version << ','
                 << "\"driverVersion\":" << device.driver_version << ','
                 << "\"deviceLocalMemoryBytes\":" << device.device_local_memory_bytes << ','
                 << "\"integrated\":" << (device.integrated ? "true" : "false") << ','
                 << "\"timelineSemaphore\":"
                 << (device.supports_timeline_semaphore ? "true" : "false") << ','
                 << "\"descriptorIndexing\":"
                 << (device.supports_descriptor_indexing ? "true" : "false")
                 << '}';
        }
        json << "]}";
        return env->NewStringUTF(json.str().c_str());
    } catch (...) {
        return env->NewStringUTF("{\"status\":3,\"devices\":[],\"error\":\"native_exception\"}");
    }
}

JNINativeMethod methods[] = {
    {const_cast<char*>("nativeCreateRuntime"), const_cast<char*>("()J"),
     reinterpret_cast<void*>(native_create_runtime)},
    {const_cast<char*>("nativeInitializeRuntime"), const_cast<char*>("(JIIZZ)Z"),
     reinterpret_cast<void*>(native_initialize_runtime)},
    {const_cast<char*>("nativeStartRuntime"), const_cast<char*>("(J)Z"),
     reinterpret_cast<void*>(native_start_runtime)},
    {const_cast<char*>("nativeStopRuntime"), const_cast<char*>("(J)Z"),
     reinterpret_cast<void*>(native_stop_runtime)},
    {const_cast<char*>("nativeRuntimeState"), const_cast<char*>("(J)I"),
     reinterpret_cast<void*>(native_runtime_state)},
    {const_cast<char*>("nativeDestroyRuntime"), const_cast<char*>("(J)V"),
     reinterpret_cast<void*>(native_destroy_runtime)},
    {const_cast<char*>("nativeGraphicsSummary"), const_cast<char*>("()Ljava/lang/String;"),
     reinterpret_cast<void*>(native_graphics_summary)}
};

} // namespace

extern "C" JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    if (vm == nullptr) return JNI_ERR;

    JNIEnv* env = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK ||
        env == nullptr) {
        return JNI_ERR;
    }

    jclass bridge_class = env->FindClass("com/suisuisui/nex/NexBridge");
    if (bridge_class == nullptr) {
        if (env->ExceptionCheck() == JNI_TRUE) env->ExceptionClear();
        return JNI_ERR;
    }

    const jint result = env->RegisterNatives(
        bridge_class,
        methods,
        static_cast<jint>(sizeof(methods) / sizeof(methods[0])));
    env->DeleteLocalRef(bridge_class);
    return result == JNI_OK ? JNI_VERSION_1_6 : JNI_ERR;
}
