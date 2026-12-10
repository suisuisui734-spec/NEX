package com.suisuisui.nex;

/**
 * Thin Java facade for the NEX ARM64 native runtime.
 * Every successful native handle must be released exactly once.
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

    private static native long[] nativeLaunchCompatibility(
            String box64Path,
            String wineBinaryPath,
            String prefixPath,
            String windowsExecutable,
            String workingDirectory,
            String[] gameArguments,
            String[] environmentNames,
            String[] environmentValues,
            int runtimeKind,
            int prefixArchitecture,
            boolean disableWineDebug);
    private static native long[] nativeLaunchProot(
            String prootPath, String rootfsPath, String box64GuestPath,
            String wineGuestPath, String prefixPath, String windowsExecutable,
            String workingDirectory, String xServerDirectoryPath, String logFilePath,
            String[] gameArguments, String[] environmentNames, String[] environmentValues,
            String[] driveHostPaths, String[] driveLetters, int prefixArchitecture);
    private static native int nativePollProcess(long handle, int[] result);
    private static native int nativeWaitProcess(long handle, long timeoutMs, int[] result);
    private static native boolean nativeTerminateProcess(long handle);
    private static native void nativeDestroyProcess(long handle);

    public static final class LaunchResult {
        public final long handle;
        public final int compatibilityError;
        public final int launchError;
        public final int systemError;

        private LaunchResult(long handle, int compatibilityError,
                             int launchError, int systemError) {
            this.handle = handle;
            this.compatibilityError = compatibilityError;
            this.launchError = launchError;
            this.systemError = systemError;
        }

        public boolean success() {
            return handle != 0L && compatibilityError == 0 && launchError == 0;
        }
    }

    public static final class ProotLaunchResult {
        public final long handle;
        public final int launchError;
        public final int systemError;

        private ProotLaunchResult(long handle, int launchError, int systemError) {
            this.handle = handle;
            this.launchError = launchError;
            this.systemError = systemError;
        }

        public boolean success() {
            return handle != 0L && launchError == 0;
        }
    }

    public static final class ProcessStatus {
        /** 1 = completed, 0 = running or timed out, -1 = error. */
        public final int status;
        public final int exitCode;
        public final int terminationSignal;
        public final int systemError;

        private ProcessStatus(int status, int[] result) {
            this.status = status;
            this.exitCode = result[0];
            this.terminationSignal = result[1];
            this.systemError = result[2];
        }

        public boolean completed() {
            return status == 1;
        }

        public boolean running() {
            return status == 0;
        }
    }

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

    public static LaunchResult launchCompatibility(
            String box64Path,
            String wineBinaryPath,
            String prefixPath,
            String windowsExecutable,
            String workingDirectory,
            String[] gameArguments,
            String[] environmentNames,
            String[] environmentValues,
            int runtimeKind,
            int prefixArchitecture,
            boolean disableWineDebug) {
        long[] values = nativeLaunchCompatibility(
                box64Path, wineBinaryPath, prefixPath, windowsExecutable,
                workingDirectory, gameArguments, environmentNames, environmentValues,
                runtimeKind, prefixArchitecture, disableWineDebug);
        if (values == null || values.length < 4) {
            return new LaunchResult(0L, 7, 0, 0);
        }
        return new LaunchResult(
                values[0], (int) values[1], (int) values[2], (int) values[3]);
    }

    public static ProotLaunchResult launchProot(
            String prootPath, String rootfsPath, String box64GuestPath,
            String wineGuestPath, String prefixPath, String windowsExecutable,
            String workingDirectory, String[] gameArguments,
            String[] environmentNames, String[] environmentValues,
            int prefixArchitecture) {
        return launchProot(prootPath, rootfsPath, box64GuestPath, wineGuestPath,
                prefixPath, windowsExecutable, workingDirectory, null, gameArguments,
                environmentNames, environmentValues, prefixArchitecture);
    }

    public static ProotLaunchResult launchProot(
            String prootPath, String rootfsPath, String box64GuestPath,
            String wineGuestPath, String prefixPath, String windowsExecutable,
            String workingDirectory, String xServerDirectoryPath,
            String[] gameArguments, String[] environmentNames,
            String[] environmentValues, int prefixArchitecture) {
        return launchProot(prootPath, rootfsPath, box64GuestPath, wineGuestPath,
                prefixPath, windowsExecutable, workingDirectory, xServerDirectoryPath,
                null, gameArguments, environmentNames, environmentValues, prefixArchitecture);
    }

    public static ProotLaunchResult launchProot(
            String prootPath, String rootfsPath, String box64GuestPath,
            String wineGuestPath, String prefixPath, String windowsExecutable,
            String workingDirectory, String xServerDirectoryPath, String logFilePath,
            String[] gameArguments, String[] environmentNames,
            String[] environmentValues, int prefixArchitecture) {
        return launchProot(prootPath, rootfsPath, box64GuestPath, wineGuestPath,
                prefixPath, windowsExecutable, workingDirectory, xServerDirectoryPath,
                logFilePath, gameArguments, environmentNames, environmentValues,
                new String[0], new String[0], prefixArchitecture);
    }

    public static ProotLaunchResult launchProot(
            String prootPath, String rootfsPath, String box64GuestPath,
            String wineGuestPath, String prefixPath, String windowsExecutable,
            String workingDirectory, String xServerDirectoryPath, String logFilePath,
            String[] gameArguments, String[] environmentNames, String[] environmentValues,
            String[] driveHostPaths, String[] driveLetters, int prefixArchitecture) {
        long[] values = nativeLaunchProot(
                prootPath, rootfsPath, box64GuestPath, wineGuestPath, prefixPath,
                windowsExecutable, workingDirectory, xServerDirectoryPath, logFilePath,
                gameArguments, environmentNames, environmentValues,
                driveHostPaths, driveLetters, prefixArchitecture);
        if (values == null || values.length < 3) {
            return new ProotLaunchResult(0L, 9, 0);
        }
        return new ProotLaunchResult(values[0], (int) values[1], (int) values[2]);
    }

    public static ProcessStatus pollProcess(long handle) {
        int[] result = new int[] {-1, 0, 0};
        int status = nativePollProcess(handle, result);
        return new ProcessStatus(status, result);
    }

    public static ProcessStatus waitForProcess(long handle, long timeoutMs) {
        int[] result = new int[] {-1, 0, 0};
        int status = nativeWaitProcess(handle, timeoutMs, result);
        return new ProcessStatus(status, result);
    }

    public static boolean terminateProcess(long handle) {
        return nativeTerminateProcess(handle);
    }

    public static void destroyProcess(long handle) {
        nativeDestroyProcess(handle);
    }
}
