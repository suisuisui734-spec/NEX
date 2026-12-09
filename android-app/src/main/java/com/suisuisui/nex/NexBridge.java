package com.suisuisui.nex;

/**
 * Thin Java facade for the NEX ARM64 native runtime.
 *
 * Runtime handles are owned by the caller and must be destroyed exactly once.
 */
public final class NexBridge {
    static {
        System.loadLibrary("nex_android");
    }

    private NexBridge() {}

    private static native long nativeCreateRuntime();
    private static native boolean nativeInitializeRuntime(
            long handle, int profile, int logLevel,
            boolean telemetry, boolean preferMali);
    private static native boolean nativeStartRuntime(long handle);
    private static native boolean nativeStopRuntime(long handle);
    private static native int nativeRuntimeState(long handle);
    private static native void nativeDestroyRuntime(long handle);
    private static native String nativeGraphicsSummary();

    public static long createRuntime() {
        return nativeCreateRuntime();
    }

    public static boolean initializeRuntime(
            long handle, int profile, int logLevel,
            boolean telemetry, boolean preferMali) {
        return nativeInitializeRuntime(handle, profile, logLevel, telemetry, preferMali);
    }

    public static boolean startRuntime(long handle) {
        return nativeStartRuntime(handle);
    }

    public static boolean stopRuntime(long handle) {
        return nativeStopRuntime(handle);
    }

    public static int runtimeState(long handle) {
        return nativeRuntimeState(handle);
    }

    public static void destroyRuntime(long handle) {
        nativeDestroyRuntime(handle);
    }

    public static String graphicsSummary() {
        return nativeGraphicsSummary();
    }
}
