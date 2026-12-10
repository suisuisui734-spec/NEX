#include <jni.h>

#include "nex/core/config.hpp"
#include "nex/graphics/vulkan_probe.hpp"
#include "nex/nex.h"

#include <array>
#include <cstdint>
#include <cstdio>
#include <exception>
#include <sstream>
#include <string>
#include <utility>
#include <vector>

namespace {

constexpr std::size_t kMaxJniArguments = 1024U;
constexpr std::size_t kMaxJniEnvironment = 128U;

bool to_utf8(JNIEnv* env, jstring value, std::string& output) {
    if (env == nullptr || value == nullptr) return false;
    const char* chars = env->GetStringUTFChars(value, nullptr);
    if (chars == nullptr) return false;
    output.assign(chars);
    env->ReleaseStringUTFChars(value, chars);
    return true;
}

bool to_string_vector(
    JNIEnv* env,
    jobjectArray array,
    std::size_t maximum,
    std::vector<std::string>& output) {
    output.clear();
    if (array == nullptr) return true;
    const jsize length = env->GetArrayLength(array);
    if (length < 0 || static_cast<std::size_t>(length) > maximum) return false;
    output.reserve(static_cast<std::size_t>(length));

    for (jsize index = 0; index < length; ++index) {
        auto item = static_cast<jstring>(env->GetObjectArrayElement(array, index));
        if (item == nullptr) return false;
        std::string converted;
        const bool valid = to_utf8(env, item, converted);
        env->DeleteLocalRef(item);
        if (!valid) return false;
        output.emplace_back(std::move(converted));
    }
    return true;
}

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

jlongArray native_launch_compatibility(
    JNIEnv* env, jclass,
    jstring box64_path,
    jstring wine_binary_path,
    jstring prefix_path,
    jstring windows_executable,
    jstring working_directory,
    jobjectArray game_arguments,
    jobjectArray environment_names,
    jobjectArray environment_values,
    jint runtime_kind,
    jint prefix_architecture,
    jboolean disable_wine_debug) noexcept {
    std::array<jlong, 4> result_values{0, 1, 0, 0};
    try {
        if (runtime_kind < 0 || runtime_kind > 1 ||
            prefix_architecture < 0 || prefix_architecture > 1) {
            result_values[1] = 1;
        } else {
            std::string box64;
            std::string wine;
            std::string prefix;
            std::string executable;
            std::string working;

            const bool paths_valid =
                to_utf8(env, box64_path, box64) &&
                to_utf8(env, wine_binary_path, wine) &&
                to_utf8(env, prefix_path, prefix) &&
                to_utf8(env, windows_executable, executable) &&
                to_utf8(env, working_directory, working);

            std::vector<std::string> arguments;
            std::vector<std::string> names;
            std::vector<std::string> values;
            const bool arrays_valid =
                to_string_vector(env, game_arguments, kMaxJniArguments, arguments) &&
                to_string_vector(env, environment_names, kMaxJniEnvironment, names) &&
                to_string_vector(env, environment_values, kMaxJniEnvironment, values);

            if (!paths_valid || !arrays_valid || names.size() != values.size()) {
                result_values[1] = 7;
            } else {
                std::vector<const char*> argument_pointers;
                std::vector<const char*> name_pointers;
                std::vector<const char*> value_pointers;
                argument_pointers.reserve(arguments.size());
                name_pointers.reserve(names.size());
                value_pointers.reserve(values.size());

                for (const auto& argument : arguments)
                    argument_pointers.push_back(argument.c_str());
                for (const auto& name : names)
                    name_pointers.push_back(name.c_str());
                for (const auto& value : values)
                    value_pointers.push_back(value.c_str());

                NexCompatibilityLaunchConfig config{};
                config.runtime_kind = static_cast<unsigned int>(runtime_kind);
                config.prefix_architecture = static_cast<unsigned int>(prefix_architecture);
                config.box64_path = box64.c_str();
                config.wine_binary_path = wine.c_str();
                config.prefix_path = prefix.c_str();
                config.windows_executable = executable.c_str();
                config.working_directory = working.c_str();
                config.game_arguments = argument_pointers.data();
                config.game_argument_count = argument_pointers.size();
                config.environment_names = name_pointers.data();
                config.environment_values = value_pointers.data();
                config.environment_count = name_pointers.size();
                config.disable_wine_debug = disable_wine_debug == JNI_TRUE;

                unsigned int compatibility_error = 0U;
                unsigned int launch_error = 0U;
                int system_error = 0;
                void* process = nex_compatibility_launch(
                    &config, &compatibility_error, &launch_error, &system_error);
                result_values[0] = static_cast<jlong>(
                    reinterpret_cast<std::uintptr_t>(process));
                result_values[1] = static_cast<jlong>(compatibility_error);
                result_values[2] = static_cast<jlong>(launch_error);
                result_values[3] = static_cast<jlong>(system_error);
            }
        }
    } catch (...) {
        result_values = {0, 7, 0, 0};
    }

    jlongArray output = env->NewLongArray(static_cast<jsize>(result_values.size()));
    if (output == nullptr) return nullptr;
    env->SetLongArrayRegion(output, 0, static_cast<jsize>(result_values.size()),
                            result_values.data());
    return output;
}

jlongArray native_launch_proot(
    JNIEnv* env, jclass,
    jstring proot_path,
    jstring rootfs_path,
    jstring box64_guest_path,
    jstring wine_guest_path,
    jstring prefix_path,
    jstring windows_executable,
    jstring working_directory,
    jstring x_server_directory_path,
    jstring log_file_path,
    jobjectArray game_arguments,
    jobjectArray environment_names,
    jobjectArray environment_values,
    jobjectArray drive_host_paths,
    jobjectArray drive_letter_array,
    jint prefix_architecture) noexcept {
    std::array<jlong, 3> result_values{0, 1, 0};
    try {
        if (prefix_architecture < 0 || prefix_architecture > 1) {
            result_values[1] = 1;
        } else {
            std::string proot;
            std::string rootfs;
            std::string box64;
            std::string wine;
            std::string prefix;
            std::string executable;
            std::string working;
            std::string x_server_directory;
            std::string log_path;
            const bool paths_valid =
                to_utf8(env, proot_path, proot) &&
                to_utf8(env, rootfs_path, rootfs) &&
                to_utf8(env, box64_guest_path, box64) &&
                to_utf8(env, wine_guest_path, wine) &&
                to_utf8(env, prefix_path, prefix) &&
                to_utf8(env, windows_executable, executable) &&
                to_utf8(env, working_directory, working) &&
                (x_server_directory_path == nullptr ||
                 to_utf8(env, x_server_directory_path, x_server_directory)) &&
                (log_file_path == nullptr || to_utf8(env, log_file_path, log_path));

            std::vector<std::string> arguments;
            std::vector<std::string> names;
            std::vector<std::string> values;
            std::vector<std::string> drive_paths;
            std::vector<std::string> drive_letters;
            const bool arrays_valid =
                to_string_vector(env, game_arguments, kMaxJniArguments, arguments) &&
                to_string_vector(env, environment_names, kMaxJniEnvironment, names) &&
                to_string_vector(env, environment_values, kMaxJniEnvironment, values) &&
                to_string_vector(env, drive_host_paths, 16U, drive_paths) &&
                to_string_vector(env, drive_letter_array, 16U, drive_letters);
            bool drive_letters_valid = true;
            for (const auto& letter : drive_letters) {
                if (letter.size() != 1U) drive_letters_valid = false;
            }

            if (!paths_valid || !arrays_valid || names.size() != values.size() ||
                drive_paths.size() != drive_letters.size() || !drive_letters_valid) {
                result_values[1] = 9;
            } else {
                std::vector<const char*> argument_pointers;
                std::vector<const char*> name_pointers;
                std::vector<const char*> value_pointers;
                std::vector<NexProotDriveMapping> drive_mappings;
                for (const auto& argument : arguments) argument_pointers.push_back(argument.c_str());
                for (const auto& name : names) name_pointers.push_back(name.c_str());
                for (const auto& value : values) value_pointers.push_back(value.c_str());
                for (std::size_t index = 0U; index < drive_paths.size(); ++index) {
                    drive_mappings.push_back(NexProotDriveMapping{
                        drive_paths[index].c_str(), drive_letters[index][0]});
                }

                NexProotLaunchConfig config{};
                config.proot_path = proot.c_str();
                config.rootfs_path = rootfs.c_str();
                config.box64_guest_path = box64.c_str();
                config.wine_guest_path = wine.c_str();
                config.prefix_path = prefix.c_str();
                config.windows_executable = executable.c_str();
                config.working_directory = working.c_str();
                config.x_server_directory_path = x_server_directory.empty()
                    ? nullptr : x_server_directory.c_str();
                config.log_file_path = log_path.empty() ? nullptr : log_path.c_str();
                config.prefix_architecture = static_cast<unsigned int>(prefix_architecture);
                config.game_arguments = argument_pointers.data();
                config.game_argument_count = argument_pointers.size();
                config.environment_names = name_pointers.data();
                config.environment_values = value_pointers.data();
                config.environment_count = name_pointers.size();
                config.drive_mappings = drive_mappings.data();
                config.drive_mapping_count = drive_mappings.size();

                unsigned int launch_error = 0U;
                int system_error = 0;
                void* process = nex_proot_launch(&config, &launch_error, &system_error);
                result_values[0] = static_cast<jlong>(
                    reinterpret_cast<std::uintptr_t>(process));
                result_values[1] = static_cast<jlong>(launch_error);
                result_values[2] = static_cast<jlong>(system_error);
            }
        }
    } catch (...) {
        result_values = {0, 9, 0};
    }

    jlongArray output = env->NewLongArray(static_cast<jsize>(result_values.size()));
    if (output == nullptr) return nullptr;
    env->SetLongArrayRegion(output, 0, static_cast<jsize>(result_values.size()),
                            result_values.data());
    return output;
}

jint process_result_to_java(
    JNIEnv* env, jint status, const NexProcessResult& result, jintArray output) {
    if (output != nullptr && env->GetArrayLength(output) >= 3) {
        const jint values[3] = {
            static_cast<jint>(result.exit_code),
            static_cast<jint>(result.termination_signal),
            static_cast<jint>(result.system_error)
        };
        env->SetIntArrayRegion(output, 0, 3, values);
    }
    return status;
}

jint native_poll_process(JNIEnv* env, jclass, jlong handle, jintArray output) noexcept {
    if (handle == 0 || output == nullptr || env->GetArrayLength(output) < 3) return -1;
    NexProcessResult result{-1, 0, 0};
    const int status = nex_process_poll(
        reinterpret_cast<void*>(static_cast<std::uintptr_t>(handle)), &result);
    return process_result_to_java(env, status, result, output);
}

jint native_wait_process(
    JNIEnv* env, jclass, jlong handle, jlong timeout_ms, jintArray output) noexcept {
    if (handle == 0 || timeout_ms < 0 || output == nullptr ||
        env->GetArrayLength(output) < 3) return -1;
    NexProcessResult result{-1, 0, 0};
    const int status = nex_process_wait(
        reinterpret_cast<void*>(static_cast<std::uintptr_t>(handle)),
        static_cast<std::uint64_t>(timeout_ms), &result);
    return process_result_to_java(env, status, result, output);
}

jboolean native_terminate_process(JNIEnv*, jclass, jlong handle) noexcept {
    if (handle == 0) return JNI_FALSE;
    return nex_process_terminate(
        reinterpret_cast<void*>(static_cast<std::uintptr_t>(handle))) == 1
        ? JNI_TRUE : JNI_FALSE;
}

void native_destroy_process(JNIEnv*, jclass, jlong handle) noexcept {
    if (handle == 0) return;
    nex_process_destroy(reinterpret_cast<void*>(static_cast<std::uintptr_t>(handle)));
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
     reinterpret_cast<void*>(native_graphics_summary)},
    {const_cast<char*>("nativeLaunchCompatibility"),
     const_cast<char*>("(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/String;[Ljava/lang/String;[Ljava/lang/String;IIZ)[J"),
     reinterpret_cast<void*>(native_launch_compatibility)},
    {const_cast<char*>("nativeLaunchProot"),
     const_cast<char*>("(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;[Ljava/lang/String;[Ljava/lang/String;[Ljava/lang/String;[Ljava/lang/String;[Ljava/lang/String;I)[J"),
     reinterpret_cast<void*>(native_launch_proot)},
    {const_cast<char*>("nativePollProcess"), const_cast<char*>("(J[I)I"),
     reinterpret_cast<void*>(native_poll_process)},
    {const_cast<char*>("nativeWaitProcess"), const_cast<char*>("(JJ[I)I"),
     reinterpret_cast<void*>(native_wait_process)},
    {const_cast<char*>("nativeTerminateProcess"), const_cast<char*>("(J)Z"),
     reinterpret_cast<void*>(native_terminate_process)},
    {const_cast<char*>("nativeDestroyProcess"), const_cast<char*>("(J)V"),
     reinterpret_cast<void*>(native_destroy_process)}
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
