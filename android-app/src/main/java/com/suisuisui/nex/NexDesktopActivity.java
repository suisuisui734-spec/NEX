package com.suisuisui.nex;

import android.app.Activity;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import java.io.RandomAccessFile;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.winlator.renderer.ViewTransformation;
import com.winlator.widget.XServerView;
import com.winlator.xconnector.UnixSocketConfig;
import com.winlator.xconnector.XConnectorEpoll;
import com.winlator.xserver.Pointer;
import com.winlator.xserver.ScreenInfo;
import com.winlator.xserver.XClientConnectionHandler;
import com.winlator.xserver.XClientRequestHandler;
import com.winlator.xserver.XKeycode;
import com.winlator.xserver.XServer;

import java.io.File;

public final class NexDesktopActivity extends Activity {
    public static final String EXTRA_PROOT = "nex.proot";
    public static final String EXTRA_ROOTFS = "nex.rootfs";
    public static final String EXTRA_BOX64 = "nex.box64";
    public static final String EXTRA_WINE = "nex.wine";
    public static final String EXTRA_PREFIX = "nex.prefix";
    public static final String EXTRA_EXECUTABLE = "nex.exe";
    public static final String EXTRA_WORKDIR = "nex.workdir";
    public static final String EXTRA_ARGUMENTS = "nex.args";
    public static final String EXTRA_ENV_NAMES = "nex.env.names";
    public static final String EXTRA_ENV_VALUES = "nex.env.values";
    public static final String EXTRA_PREFIX_ARCH = "nex.prefix.arch";
    public static final String EXTRA_BOX64_MAXCPU = "nex.box64.maxcpu";
    public static final String EXTRA_START_GAME = "nex.start_game";
    public static final String EXTRA_DISPLAY_WIDTH = "nex.display.width";
    public static final String EXTRA_DISPLAY_HEIGHT = "nex.display.height";
    public static final String EXTRA_DRIVE_HOST_PATHS = "nex.drive.host_paths";
    public static final String EXTRA_DRIVE_LETTERS = "nex.drive.letters";

    private final Handler handler = new Handler(Looper.getMainLooper());
    private long prefixInitHandle;
    private long desktopShellHandle;
    private long processHandle;
    private String sessionRootfsPath;
    private String sessionWorkdir;
    private String sessionSocketPath;
    private File sessionLogFile;
    private RandomAccessFile sessionLockHandle;
    private FileLock sessionFileLock;
    private String[] sessionEnvironmentNames;
    private String[] sessionEnvironmentValues;
    private String[] sessionDriveHostPaths = new String[0];
    private String[] sessionDriveLetters = new String[0];
    private int sessionArchitecture;
    private boolean sessionStartGame = true;
    private XServer xServer;
    private XServerView xServerView;
    private XConnectorEpoll connector;
    private TextView statusView;
    private TextView telemetryView;
    private boolean leftButtonDown;
    private int lastReportedWindowCount = -1;

    private final Runnable pollProcess = this::pollProcess;
    private final Runnable memoryDiagnostics = new Runnable() {
        @Override
        public void run() {
            if (prefixInitHandle == 0L || isFinishing() || isDestroyed()) return;
            appendMemorySnapshot("wineboot-running");
            handler.postDelayed(this, 5000L);
        }
    };

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
    private final Runnable telemetryUpdate = new Runnable() {
        @Override
        public void run() {
            if (telemetryView == null || isFinishing() || isDestroyed()) return;
            float fps = xServerView == null ? 0.0f :
                    xServerView.getRenderer().getFramesPerSecond();
            Intent battery = registerReceiver(
                    null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            int rawTemperature = battery == null ? -1 :
                    battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1);
            String temperature = rawTemperature >= 0
                    ? (rawTemperature / 10) + "°C" : "--";
            telemetryView.setText(String.format(
                    java.util.Locale.US, "FPS %.1f   BAT_TEMP %s", fps, temperature));
            handler.postDelayed(this, 1000L);
        }
    };

    private GradientDrawable hudBackground(int color) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(14));
        drawable.setStroke(dp(1), Color.argb(72, 255, 255, 255));
        return drawable;
    }


    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_FULLSCREEN |
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION |
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY |
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE |
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN |
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        try {
            buildDisplayUi();
            startDesktopSession();
        } catch (Throwable error) {
            reportStartupFailure(error);
        }
    }

    private void buildDisplayUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        setContentView(root);

        android.util.DisplayMetrics metrics = getResources().getDisplayMetrics();
        int requestedWidth = getIntent().getIntExtra(EXTRA_DISPLAY_WIDTH, 0);
        int requestedHeight = getIntent().getIntExtra(EXTRA_DISPLAY_HEIGHT, 0);
        int width = requestedWidth > 0 ? requestedWidth : metrics.widthPixels;
        int height = requestedHeight > 0 ? requestedHeight : metrics.heightPixels;
        width = Math.max(ScreenInfo.MIN_WIDTH, Math.min(width, 1920));
        height = Math.max(ScreenInfo.MIN_HEIGHT, Math.min(height, 1200));

        xServer = new XServer(this, new ScreenInfo(width, height));
        xServer.setWindowFocusController((className, handle) -> { });
        xServerView = new XServerView(this, xServer);
        xServer.setRenderer(xServerView.getRenderer());
        root.addView(xServerView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        xServerView.setFocusable(true);
        xServerView.setFocusableInTouchMode(true);
        xServerView.requestFocus();
        xServerView.setOnTouchListener(this::onDisplayTouch);

        // Keep the guest desktop unobstructed. Diagnostics and session controls
        // float above the X11 canvas instead of consuming a permanent toolbar row.
        statusView = new TextView(this);
        statusView.setText("Menyiapkan desktop Windows...");
        statusView.setTextColor(Color.WHITE);
        statusView.setTextSize(10);
        statusView.setPadding(dp(10), dp(6), dp(10), dp(6));
        statusView.setBackground(hudBackground(Color.argb(205, 10, 14, 20)));
        FrameLayout.LayoutParams statusParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.TOP | android.view.Gravity.START);
        statusParams.setMargins(dp(8), dp(8), dp(8), 0);
        root.addView(statusView, statusParams);

        telemetryView = new TextView(this);
        telemetryView.setText("FPS --   BAT_TEMP --");
        telemetryView.setTextColor(Color.WHITE);
        telemetryView.setTextSize(11);
        telemetryView.setTypeface(android.graphics.Typeface.MONOSPACE,
                android.graphics.Typeface.BOLD);
        telemetryView.setPadding(dp(12), dp(6), dp(12), dp(6));
        telemetryView.setBackground(hudBackground(Color.argb(205, 10, 14, 20)));
        FrameLayout.LayoutParams telemetryParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.TOP | android.view.Gravity.CENTER_HORIZONTAL);
        telemetryParams.topMargin = dp(6);
        root.addView(telemetryView, telemetryParams);

        TextView menuButton = new TextView(this);
        menuButton.setText("⋮");
        menuButton.setGravity(android.view.Gravity.CENTER);
        menuButton.setTextColor(Color.WHITE);
        menuButton.setTextSize(22);
        menuButton.setBackground(hudBackground(Color.argb(205, 10, 14, 20)));
        FrameLayout.LayoutParams menuParams = new FrameLayout.LayoutParams(
                dp(40), dp(40),
                android.view.Gravity.TOP | android.view.Gravity.END);
        menuParams.setMargins(0, dp(6), dp(8), 0);
        root.addView(menuButton, menuParams);
        menuButton.setOnClickListener(view -> {
            android.widget.PopupMenu menu = new android.widget.PopupMenu(this, menuButton);
            menu.getMenu().add("Salin diagnostik").setOnMenuItemClickListener(item -> {
                copySessionLog();
                return true;
            });
            menu.getMenu().add("Tutup desktop").setOnMenuItemClickListener(item -> {
                finish();
                return true;
            });
            menu.show();
        });
    }

    private boolean mapDisplayTouch(MotionEvent event, int[] guestPoint) {
        if (xServer == null || xServerView == null ||
                xServerView.getWidth() <= 0 || xServerView.getHeight() <= 0) {
            return false;
        }

        ViewTransformation transform = xServerView.getRenderer().viewTransformation;
        float contentWidth = transform.viewWidth;
        float contentHeight = transform.viewHeight;
        float offsetX = transform.viewOffsetX;
        float offsetY = transform.viewOffsetY;

        // GLRenderer letterboxes the guest surface to preserve its aspect ratio.
        // Fall back to the same fit calculation until its first surface callback.
        if (contentWidth <= 0.0f || contentHeight <= 0.0f) {
            float scale = Math.min(
                    xServerView.getWidth() / (float) xServer.screenInfo.width,
                    xServerView.getHeight() / (float) xServer.screenInfo.height);
            contentWidth = xServer.screenInfo.width * scale;
            contentHeight = xServer.screenInfo.height * scale;
            offsetX = (xServerView.getWidth() - contentWidth) * 0.5f;
            offsetY = (xServerView.getHeight() - contentHeight) * 0.5f;
        }

        float localX = event.getX() - offsetX;
        float localY = event.getY() - offsetY;
        boolean inside = localX >= 0.0f && localY >= 0.0f &&
                localX < contentWidth && localY < contentHeight;

        guestPoint[0] = Math.max(0, Math.min(xServer.screenInfo.width - 1,
                Math.round(localX * xServer.screenInfo.width / contentWidth)));
        guestPoint[1] = Math.max(0, Math.min(xServer.screenInfo.height - 1,
                Math.round(localY * xServer.screenInfo.height / contentHeight)));
        return inside;
    }

    private boolean onDisplayTouch(View view, MotionEvent event) {
        if (xServer == null) return false;
        int[] point = new int[2];
        boolean insideGuestSurface = mapDisplayTouch(event, point);
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                if (!insideGuestSurface) return true;
                xServer.injectPointerMove(point[0], point[1]);
                xServer.injectPointerButtonPress(Pointer.Button.BUTTON_LEFT);
                leftButtonDown = true;
                return true;
            case MotionEvent.ACTION_MOVE:
                if (leftButtonDown || insideGuestSurface) {
                    xServer.injectPointerMove(point[0], point[1]);
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (leftButtonDown) {
                    xServer.injectPointerMove(point[0], point[1]);
                    xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_LEFT);
                    leftButtonDown = false;
                }
                return true;
            default:
                return true;
        }
    }

    private File prepareBootstrapBox64Rc(String rootfsPath) throws java.io.IOException {
        return prepareBox64Rc(rootfsPath, "nex-box64-bootstrap.box64rc", 4,
                "prefix bootstrap");
    }

    private File prepareContainerBox64Rc(String rootfsPath, int maxCpu)
            throws java.io.IOException {
        if (maxCpu != 2 && maxCpu != 4 && maxCpu != 6) {
            throw new java.io.IOException("Preset Box64 NEX tidak valid: " + maxCpu);
        }
        return prepareBox64Rc(rootfsPath, "nex-container.box64rc", maxCpu,
                "container profile");
    }

    private File prepareBox64Rc(
            String rootfsPath, String fileName, int maxCpu, String purpose)
            throws java.io.IOException {
        File systemConfig = new File(rootfsPath, "etc/box64.box64rc");
        if (!systemConfig.isFile() || !systemConfig.canRead()) {
            throw new java.io.IOException("Box64 system rcfile hilang/tidak terbaca: " +
                    systemConfig.getAbsolutePath());
        }

        String source = new String(
                java.nio.file.Files.readAllBytes(systemConfig.toPath()),
                java.nio.charset.StandardCharsets.UTF_8);
        String[] lines = source.split("\\r?\\n", -1);
        StringBuilder patched = new StringBuilder(source.length() + 96);
        String section = "";
        int wineSections = 0;
        int wine64Sections = 0;
        int wineMaxCpuSettings = 0;
        int wine64MaxCpuSettings = 0;

        for (int index = 0; index < lines.length; index++) {
            String line = lines[index];
            String trimmed = line.trim();
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                section = trimmed.substring(1, trimmed.length() - 1).trim();
                if ("wine".equalsIgnoreCase(section)) wineSections++;
                if ("wine64".equalsIgnoreCase(section)) wine64Sections++;
            } else {
                int equals = trimmed.indexOf('=');
                if (equals > 0 &&
                        "BOX64_MAXCPU".equalsIgnoreCase(trimmed.substring(0, equals).trim())) {
                    if ("wine".equalsIgnoreCase(section)) {
                        wineMaxCpuSettings++;
                        line = "BOX64_MAXCPU=" + maxCpu + " # NEX " + purpose;
                    } else if ("wine64".equalsIgnoreCase(section)) {
                        wine64MaxCpuSettings++;
                        line = "BOX64_MAXCPU=" + maxCpu + " # NEX " + purpose;
                    }
                }
            }

            patched.append(line);
            if (index + 1 < lines.length) patched.append('\n');
        }

        if (wineSections != 1 || wine64Sections != 1 ||
                wineMaxCpuSettings != 1 || wine64MaxCpuSettings != 1) {
            throw new java.io.IOException(
                    "Struktur [wine]/[wine64] BOX64_MAXCPU di rcfile tidak sesuai; " +
                    "profil tidak diubah agar nilai CPU tidak diam-diam terlewat.");
        }

        File managedConfig = new File(
                rootfsPath, "tmp/" + fileName);
        try (java.io.FileOutputStream output =
                     new java.io.FileOutputStream(managedConfig, false)) {
            output.write(patched.toString().getBytes(
                    java.nio.charset.StandardCharsets.UTF_8));
            output.flush();
            output.getFD().sync();
        }
        if (!managedConfig.isFile() || managedConfig.length() == 0L) {
            throw new java.io.IOException("Gagal menulis Box64 rcfile NEX.");
        }
        appendSessionLog("[NEX][BOX64] Managed rcfile=" +
                managedConfig.getAbsolutePath() + " maxCPU=" + maxCpu +
                " purpose=" + purpose);
        return managedConfig;
    }

    private File prefixInitializationMarker() throws java.io.IOException {
        File prefix = new File(required(EXTRA_PREFIX)).getCanonicalFile();
        if (!prefix.isDirectory()) {
            throw new java.io.IOException("Wine prefix folder tidak ditemukan: " +
                    prefix.getAbsolutePath());
        }
        return new File(prefix, ".nex-wine-initialized");
    }

    private String winePrefixHealthIssue() throws java.io.IOException {
        File prefix = new File(required(EXTRA_PREFIX)).getCanonicalFile();
        if (!prefix.isDirectory()) {
            return "Direktori Wine prefix tidak ditemukan.";
        }

        File systemRegistry = new File(prefix, "system.reg");
        File userRegistry = new File(prefix, "user.reg");
        if (!systemRegistry.isFile() || systemRegistry.length() == 0L ||
                !userRegistry.isFile() || userRegistry.length() == 0L) {
            return "Registry system.reg/user.reg belum dibuat atau kosong.";
        }

        File windowsDirectory = new File(prefix, "drive_c/windows");
        File system32Directory = new File(windowsDirectory, "system32");
        if (!windowsDirectory.isDirectory() || !system32Directory.isDirectory()) {
            return "Struktur drive_c/windows/system32 belum lengkap.";
        }

        File dosDevices = new File(prefix, "dosdevices");
        if (!dosDevices.isDirectory()) {
            return "Direktori dosdevices belum dibuat Wine.";
        }

        File cDrive = new File(dosDevices, "c:");
        try {
            android.system.StructStat metadata =
                    android.system.Os.lstat(cDrive.getAbsolutePath());
            boolean symbolicLink =
                    (metadata.st_mode & android.system.OsConstants.S_IFMT) ==
                            android.system.OsConstants.S_IFLNK;
            if (!symbolicLink) {
                return "dosdevices/c: bukan symbolic link Wine yang diharapkan.";
            }
        } catch (android.system.ErrnoException error) {
            if (error.errno == android.system.OsConstants.ENOENT) {
                return "Mapping drive C: Wine belum dibuat.";
            }
            throw new java.io.IOException(
                    "Tidak bisa memeriksa mapping drive C: " + error.getMessage(), error);
        }

        File expectedDriveC = new File(prefix, "drive_c").getCanonicalFile();
        File actualDriveC;
        try {
            actualDriveC = cDrive.getCanonicalFile();
        } catch (java.io.IOException error) {
            return "Mapping drive C: tidak dapat diresolusikan: " + error.getMessage();
        }
        if (!actualDriveC.equals(expectedDriveC) || !actualDriveC.isDirectory()) {
            return "Mapping dosdevices/c: tidak mengarah ke drive_c milik prefix ini.";
        }
        return null;
    }

    private boolean isWinePrefixInitialized() throws java.io.IOException {
        File prefix = new File(required(EXTRA_PREFIX)).getCanonicalFile();
        File marker = new File(prefix, ".nex-wine-initialized");
        return marker.isFile() && marker.length() > 0L &&
                winePrefixHealthIssue() == null;
    }

    private boolean markWinePrefixInitialized() {
        String healthIssue;
        try {
            healthIssue = winePrefixHealthIssue();
        } catch (java.io.IOException error) {
            healthIssue = "Pemeriksaan prefix gagal: " + error.getMessage();
        }
        if (healthIssue != null) {
            appendSessionLog("[NEX][WINE][PREFIX] wineboot exited successfully, " +
                    "but prefix validation failed: " + healthIssue);
            return false;
        }

        File temporary = null;
        try {
            File marker = prefixInitializationMarker();
            temporary = new File(marker.getParentFile(), marker.getName() + ".tmp");
            byte[] contents = ("NEX Wine prefix initialized" +
                    System.lineSeparator()).getBytes(
                    java.nio.charset.StandardCharsets.UTF_8);
            try (java.io.FileOutputStream output =
                         new java.io.FileOutputStream(temporary, false)) {
                output.write(contents);
                output.flush();
                output.getFD().sync();
            }
            if (marker.exists() && !marker.delete()) {
                throw new java.io.IOException("Tidak bisa mengganti marker prefix lama.");
            }
            if (!temporary.renameTo(marker)) {
                throw new java.io.IOException("Tidak bisa menyimpan marker prefix.");
            }
            appendSessionLog("[NEX][WINE] Prefix initialization marker committed.");
        } catch (java.io.IOException error) {
            appendSessionLog("[NEX][WINE] Prefix is structurally valid, but marker write failed: " +
                    error.getMessage() + "; next launch will safely re-run initialization.");
            if (temporary != null && temporary.exists()) {
                //noinspection ResultOfMethodCallIgnored
                temporary.delete();
            }
        }
        return true;
    }

    private boolean acquireSessionLock() throws java.io.IOException {
        if (sessionFileLock != null && sessionFileLock.isValid()) return true;
        File lockPath = new File(getFilesDir(), "nex-active-session.lock");
        sessionLockHandle = new RandomAccessFile(lockPath, "rw");
        try {
            sessionFileLock = sessionLockHandle.getChannel().tryLock();
        } catch (OverlappingFileLockException error) {
            sessionFileLock = null;
        }
        if (sessionFileLock == null) {
            sessionLockHandle.close();
            sessionLockHandle = null;
            return false;
        }
        sessionLockHandle.setLength(0L);
        sessionLockHandle.write(("NEX active Android session pid=" +
                android.os.Process.myPid() + System.lineSeparator())
                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        sessionLockHandle.getFD().sync();
        return true;
    }

    private void releaseSessionLock() {
        if (sessionFileLock != null) {
            try {
                sessionFileLock.release();
            } catch (java.io.IOException error) {
                appendSessionLog("[NEX][LIFECYCLE] Session lock release failed: " +
                        error.getMessage());
            }
            sessionFileLock = null;
        }
        if (sessionLockHandle != null) {
            try {
                sessionLockHandle.close();
            } catch (java.io.IOException error) {
                android.util.Log.e("NEX-DESKTOP",
                        "Cannot close session lock file", error);
            }
            sessionLockHandle = null;
        }
    }

    private void startDesktopSession() {
        try {
            if (!acquireSessionLock()) {
                android.util.Log.w("NEX-DESKTOP",
                        "Launch rejected because another NEX desktop session is active.");
                statusView.setText("Sesi NEX lain masih berjalan. Tutup sesi tersebut " +
                        "sebelum menjalankan game atau desktop baru.");
                return;
            }
            sessionLogFile = new File(getFilesDir(), "nex-session.log");
            try (java.io.FileOutputStream output =
                         new java.io.FileOutputStream(sessionLogFile, false)) {
                output.write(("NEX diagnostic session started" + System.lineSeparator())
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            appendSessionLog("[NEX][LIFECYCLE] Exclusive app session lock acquired.");
            String rootfsPath = required(EXTRA_ROOTFS);
            String box64GuestPath = required(EXTRA_BOX64);
            String wineGuestPath = required(EXTRA_WINE);
            if (!box64GuestPath.startsWith("/") || box64GuestPath.contains("\\") ||
                    !wineGuestPath.startsWith("/") || wineGuestPath.contains("\\")) {
                throw new java.io.IOException("Path guest Box64/Wine tidak valid.");
            }
            File box64HostFile = new File(rootfsPath,
                    box64GuestPath.substring(1).replace('/', File.separatorChar));
            File wineHostFile = new File(rootfsPath,
                    wineGuestPath.substring(1).replace('/', File.separatorChar));
            String runtimeProblem = RuntimePackManager.validateInstalledRuntime(
                    new File(required(EXTRA_PROOT)), new File(rootfsPath),
                    box64HostFile, wineHostFile);
            if (runtimeProblem != null) {
                throw new java.io.IOException("Runtime preflight gagal: " + runtimeProblem);
            }
            appendSessionLog("[NEX][PREFLIGHT] PRoot, glibc loaders, Box64 libraries, " +
                    "Wine libraries and WoW64 PE modules validated.");
            logWineBuiltinDiagnostics(rootfsPath);
            File guestTempDirectory = new File(rootfsPath, "tmp");
            if (!guestTempDirectory.isDirectory() && !guestTempDirectory.mkdirs()) {
                throw new IllegalStateException("Tidak bisa membuat /tmp di Linux rootfs.");
            }
            android.system.Os.chmod(guestTempDirectory.getAbsolutePath(), 01777);
            appendSessionLog("[NEX] Guest /tmp prepared with mode 01777.");

            File guestSocketDirectory = new File(guestTempDirectory, ".X11-unix");
            if (!guestSocketDirectory.isDirectory() && !guestSocketDirectory.mkdirs()) {
                throw new IllegalStateException("Tidak bisa menyiapkan direktori X11 dalam rootfs.");
            }

            File socketDirectory = new File(getFilesDir(), "nex-x11");
            if (!socketDirectory.isDirectory() && !socketDirectory.mkdirs()) {
                throw new IllegalStateException("Tidak bisa membuat direktori socket X11.");
            }
            UnixSocketConfig socketConfig = new UnixSocketConfig(
                    new File(socketDirectory, "X0").getAbsolutePath());
            connector = new XConnectorEpoll(socketConfig,
                    new XClientConnectionHandler(xServer), new XClientRequestHandler());
            connector.setInitialInputBufferCapacity(4096);
            connector.setInitialOutputBufferCapacity(4096);
            connector.setCanReceiveAncillaryMessages(true);
            connector.start();

            String[] names = getIntent().getStringArrayExtra(EXTRA_ENV_NAMES);
            String[] values = getIntent().getStringArrayExtra(EXTRA_ENV_VALUES);
            String[] safeNames = names == null ? new String[0] : names;
            String[] safeValues = values == null ? new String[0] : values;
            sessionRootfsPath = rootfsPath;
            sessionWorkdir = required(EXTRA_WORKDIR);
            sessionArchitecture = getIntent().getIntExtra(EXTRA_PREFIX_ARCH, 1);
            sessionStartGame = getIntent().getBooleanExtra(EXTRA_START_GAME, true);
            sessionSocketPath = socketDirectory.getAbsolutePath();
            String[] drivePaths = getIntent().getStringArrayExtra(EXTRA_DRIVE_HOST_PATHS);
            String[] driveLetters = getIntent().getStringArrayExtra(EXTRA_DRIVE_LETTERS);
            sessionDriveHostPaths = drivePaths == null ? new String[0] : drivePaths;
            sessionDriveLetters = driveLetters == null ? new String[0] : driveLetters;

            int box64MaxCpu = getIntent().getIntExtra(EXTRA_BOX64_MAXCPU, 4);
            File containerRcFile = prepareContainerBox64Rc(rootfsPath, box64MaxCpu);
            String[][] containerEnvironment = withEnvironmentOverride(
                    safeNames, safeValues, "BOX64_MAXCPU",
                    Integer.toString(box64MaxCpu));
            containerEnvironment = withEnvironmentOverride(
                    containerEnvironment[0], containerEnvironment[1],
                    "BOX64_RCFILE", "/tmp/nex-container.box64rc");
            sessionEnvironmentNames = containerEnvironment[0];
            sessionEnvironmentValues = containerEnvironment[1];
            appendSessionLog("[NEX][BOX64] Active container rcfile=" +
                    containerRcFile.getAbsolutePath() + "; game and Explorer use " +
                    box64MaxCpu + " Box64 worker CPUs; wineboot remains isolated at 4.");

            // A completed prefix is persistent across NEX sessions. Validate the
            // actual Wine directory structure instead of trusting the marker alone.
            if (isWinePrefixInitialized()) {
                appendSessionLog("[NEX][WINE] Existing initialized prefix detected; " +
                        "skipping wineboot and preserving the prefix.");
                startExplorerAndGame();
                return;
            }
            String existingPrefixIssue = winePrefixHealthIssue();
            if (existingPrefixIssue == null) {
                appendSessionLog("[NEX][WINE][PREFIX] Prefix structure is already healthy, " +
                        "but its NEX marker is missing. Recovering the marker without " +
                        "rerunning wineboot or modifying the existing prefix.");
                if (markWinePrefixInitialized()) {
                    startExplorerAndGame();
                } else {
                    statusView.setText("Wine prefix validasi ulang gagal. Game tidak dijalankan.");
                }
                return;
            }
            appendSessionLog("[NEX][WINE][PREFIX] Prefix is not initialized or is incomplete: " +
                    existingPrefixIssue + "; running wineboot --init.");

            // The first run uses Wine's explicit --init operation. The bootstrap
            // rcfile and four-core cap are confined to this one-time stage.
            // Prefix creation is a burst of Wine child processes. Use a conservative
            // CPU-count hint only for bootstrap; the selected game keeps the user's
            // normal BOX64_MAXCPU setting after wineboot completes.
            File bootstrapRcFile = prepareBootstrapBox64Rc(rootfsPath);
            String[][] bootEnvironment = withEnvironmentOverride(
                    safeNames, safeValues, "BOX64_MAXCPU", "4");
            bootEnvironment = withEnvironmentOverride(
                    bootEnvironment[0], bootEnvironment[1],
                    "BOX64_RCFILE", "/tmp/nex-box64-bootstrap.box64rc");
            appendSessionLog("[NEX][BOX64] Bootstrap rcfile=" +
                    bootstrapRcFile.getAbsolutePath() +
                    "; wineboot --init only; [wine]/[wine64] BOX64_MAXCPU=4; " +
                    "system rcfile and game profile stay unchanged.");
            appendMemorySnapshot("before-wineboot");

            // A newly created prefix is only an empty directory. Initialize it to
            // completion before Explorer and the selected game share WINEPREFIX.
            statusView.setText("X Server aktif · menginisialisasi Wine prefix...");
            NexBridge.ProotLaunchResult boot = NexBridge.launchProot(
                    required(EXTRA_PROOT), sessionRootfsPath, required(EXTRA_BOX64),
                    required(EXTRA_WINE), required(EXTRA_PREFIX),
                    "wine:wineboot.exe", sessionWorkdir, sessionSocketPath,
                    sessionLogFile.getAbsolutePath(),
                    new String[] {"-i"}, bootEnvironment[0], bootEnvironment[1], sessionArchitecture);
            if (!boot.success()) {
                appendSessionLog("[NEX][WINE][PREFIX] wineboot launch rejected: " +
                        describeLaunchError(boot.launchError) + " · code=" +
                        boot.launchError + " errno=" + boot.systemError);
                statusView.setText("Wineboot gagal: " +
                        describeLaunchError(boot.launchError) + " · code " +
                        boot.launchError + " · errno " + boot.systemError +
                        " · tekan LOG untuk menyalin diagnostik.");
                return;
            }
            prefixInitHandle = boot.handle;
            handler.removeCallbacks(memoryDiagnostics);
            handler.postDelayed(memoryDiagnostics, 5000L);
            scheduleProcessPoll();
        } catch (Throwable error) {
            reportStartupFailure(error);
        }
    }

    private void reportStartupFailure(Throwable error) {
        StringBuilder report = new StringBuilder();
        report.append("NEX Desktop startup failure").append(System.lineSeparator());
        report.append("SDK: ").append(android.os.Build.VERSION.SDK_INT).append(System.lineSeparator());
        report.append("Device: ").append(android.os.Build.MANUFACTURER).append(' ')
                .append(android.os.Build.MODEL).append(System.lineSeparator());
        // Include nested causes: class initialization failures frequently surface
        // as NoClassDefFoundError while the actionable UnsatisfiedLinkError is nested.
        java.util.Set<Throwable> seen = java.util.Collections.newSetFromMap(
                new java.util.IdentityHashMap<Throwable, Boolean>());
        boolean firstCause = true;
        for (Throwable cause = error; cause != null && seen.add(cause);
             cause = cause.getCause()) {
            if (firstCause) {
                report.append("Error: ");
                firstCause = false;
            } else {
                report.append("Caused by: ");
            }
            report.append(cause.getClass().getName()).append(": ")
                    .append(String.valueOf(cause.getMessage()))
                    .append(System.lineSeparator());
            for (StackTraceElement frame : cause.getStackTrace()) {
                report.append("  at ").append(frame.toString()).append(System.lineSeparator());
            }
        }
        try {
            java.io.File log = new java.io.File(getFilesDir(), "nex-desktop-crash.txt");
            try (java.io.FileOutputStream output = new java.io.FileOutputStream(log, true)) {
                output.write(report.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                output.write(System.lineSeparator().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {
            android.util.Log.e("NEX-DESKTOP", "Unable to save startup report", ignored);
        }

        android.util.Log.e("NEX-DESKTOP", report.toString(), error);
        LinearLayout fallback = new LinearLayout(this);
        fallback.setOrientation(LinearLayout.VERTICAL);
        fallback.setPadding(dp(20), dp(20), dp(20), dp(20));
        fallback.setBackgroundColor(Color.rgb(9, 13, 19));
        TextView heading = new TextView(this);
        heading.setText("Desktop gagal dibuka");
        heading.setTextColor(Color.WHITE);
        heading.setTextSize(20);
        fallback.addView(heading);
        TextView detail = new TextView(this);
        detail.setText(error.getClass().getSimpleName() + ": " +
                String.valueOf(error.getMessage()) +
                System.lineSeparator() + System.lineSeparator() +
                "Laporan tersimpan: files/nex-desktop-crash.txt");
        detail.setTextColor(Color.rgb(220, 225, 232));
        detail.setTextSize(13);
        fallback.addView(detail);
        Button copy = new Button(this);
        copy.setText("Salin laporan error");
        copy.setOnClickListener(view -> {
            android.content.ClipboardManager clipboard =
                    (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (clipboard != null) {
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText(
                        "NEX crash report", report.toString()));
                android.widget.Toast.makeText(this, "Laporan disalin", android.widget.Toast.LENGTH_SHORT).show();
            }
        });
        fallback.addView(copy);
        Button copyDiagnostics = new Button(this);
        copyDiagnostics.setText("Salin diagnostik lengkap");
        copyDiagnostics.setOnClickListener(view -> copySessionLog());
        fallback.addView(copyDiagnostics);
        Button close = new Button(this);
        close.setText("Kembali");
        close.setOnClickListener(view -> finish());
        fallback.addView(close);
        setContentView(fallback);
    }


    private void prepareDriveLinks() throws java.io.IOException {
        if (sessionDriveHostPaths == null || sessionDriveLetters == null ||
                sessionDriveHostPaths.length != sessionDriveLetters.length ||
                sessionDriveHostPaths.length > 16) {
            throw new java.io.IOException("Daftar drive tidak valid.");
        }

        File prefix = new File(required(EXTRA_PREFIX)).getCanonicalFile();
        if (!prefix.isDirectory()) {
            throw new java.io.IOException("Wine prefix tidak ditemukan.");
        }
        File dosDevices = new File(prefix, "dosdevices");
        if (!dosDevices.exists() && !dosDevices.mkdirs()) {
            throw new java.io.IOException("Tidak bisa menyiapkan folder dosdevices.");
        }
        File canonicalDosDevices = dosDevices.getCanonicalFile();
        if (!canonicalDosDevices.isDirectory() ||
                !canonicalDosDevices.getPath().startsWith(prefix.getPath() + File.separator)) {
            throw new java.io.IOException("Folder dosdevices berada di luar Wine prefix.");
        }

        File rootfs = new File(sessionRootfsPath).getCanonicalFile();
        if (!rootfs.isDirectory()) {
            throw new java.io.IOException("Linux rootfs tidak ditemukan.");
        }
        File mountRoot = new File(rootfs, "mnt");
        if (!mountRoot.exists() && !mountRoot.mkdirs()) {
            throw new java.io.IOException("Tidak bisa menyiapkan folder /mnt pada rootfs.");
        }
        File canonicalMountRoot = mountRoot.getCanonicalFile();
        if (!canonicalMountRoot.isDirectory() ||
                !canonicalMountRoot.getPath().startsWith(rootfs.getPath() + File.separator)) {
            throw new java.io.IOException("Mount root /mnt berada di luar Linux rootfs.");
        }

        java.util.HashMap<String, String> mappings = new java.util.HashMap<>();
        for (int index = 0; index < sessionDriveHostPaths.length; index++) {
            String letter = sessionDriveLetters[index] == null ? "" :
                    sessionDriveLetters[index].trim().toUpperCase(java.util.Locale.ROOT);
            if (!letter.matches("[D-Z]")) {
                throw new java.io.IOException("Huruf drive hanya boleh D sampai Z.");
            }
            String hostPath = sessionDriveHostPaths[index];
            if (hostPath == null || hostPath.trim().isEmpty()) {
                throw new java.io.IOException("Path drive " + letter + ": kosong.");
            }
            File folder = new File(hostPath).getCanonicalFile();
            if (!folder.isDirectory() || !folder.canRead() || !folder.canExecute() ||
                    folder.getPath().contains(":")) {
                throw new java.io.IOException("Folder drive " + letter +
                        ": tidak tersedia atau tidak dapat dibaca.");
            }
            if (mappings.put(letter, folder.getPath()) != null) {
                throw new java.io.IOException("Huruf drive " + letter + ": duplikat.");
            }
            File mountPoint = new File(canonicalMountRoot,
                    "nex-drive-" + letter.toLowerCase(java.util.Locale.ROOT));
            if (!mountPoint.exists() && !mountPoint.mkdirs()) {
                throw new java.io.IOException("Tidak bisa membuat mount point untuk " +
                        letter + ":.");
            }
            File canonicalMountPoint = mountPoint.getCanonicalFile();
            if (!canonicalMountPoint.isDirectory() ||
                    !canonicalMountPoint.getPath().startsWith(
                            canonicalMountRoot.getPath() + File.separator)) {
                throw new java.io.IOException("Mount point " + letter +
                        ": berada di luar rootfs /mnt.");
            }
        }

        // Clean up only symlinks created by NEX. Leave all other Wine prefix
        // drive links untouched unless the user explicitly maps that letter.
        for (char drive = 'D'; drive <= 'Z'; drive++) {
            String letter = Character.toString(drive);
            String lower = letter.toLowerCase(java.util.Locale.ROOT);
            File link = new File(canonicalDosDevices, lower + ":");
            String mappedHost = mappings.get(letter);
            boolean exists = true;
            android.system.StructStat metadata;
            try {
                metadata = android.system.Os.lstat(link.getAbsolutePath());
            } catch (android.system.ErrnoException error) {
                if (error.errno == android.system.OsConstants.ENOENT) {
                    exists = false;
                    metadata = null;
                } else {
                    throw new java.io.IOException("Tidak bisa memeriksa drive " +
                            letter + ": " + error.getMessage(), error);
                }
            }

            if (exists && metadata != null) {
                boolean symbolicLink = (metadata.st_mode & android.system.OsConstants.S_IFMT) ==
                        android.system.OsConstants.S_IFLNK;
                if (!symbolicLink) {
                    if (mappedHost != null) {
                        throw new java.io.IOException("Drive " + letter +
                                ": sudah berisi file/folder fisik di prefix. Mapping tidak menimpanya.");
                    }
                    continue;
                }
                String target;
                try {
                    target = android.system.Os.readlink(link.getAbsolutePath());
                } catch (android.system.ErrnoException error) {
                    throw new java.io.IOException("Tidak bisa membaca symlink drive " +
                            letter + ": " + error.getMessage(), error);
                }
                boolean nexOwnedTarget = target.matches("/mnt/nex-drive-[d-z]");
                if (mappedHost != null || nexOwnedTarget) {
                    try {
                        android.system.Os.remove(link.getAbsolutePath());
                    } catch (android.system.ErrnoException error) {
                        throw new java.io.IOException("Tidak bisa memperbarui symlink drive " +
                                letter + ": " + error.getMessage(), error);
                    }
                } else {
                    continue;
                }
            }

            if (mappedHost != null) {
                String target = "/mnt/nex-drive-" + lower;
                try {
                    android.system.Os.symlink(target, link.getAbsolutePath());
                } catch (android.system.ErrnoException error) {
                    throw new java.io.IOException("Tidak bisa membuat symlink " +
                            letter + ": -> " + target + ": " + error.getMessage(), error);
                }
                appendSessionLog("[NEX][DRIVE] " + letter + ": -> " + target +
                        " host=" + mappedHost);
            }
        }
    }

    private String describeLaunchError(int code) {
        switch (code) {
            case 1: return "path atau parameter tidak valid";
            case 2: return "executable PRoot tidak tersedia";
            case 3: return "Linux rootfs tidak ditemukan";
            case 4: return "Box64 tidak ditemukan atau bukan executable";
            case 5: return "Wine guest tidak ditemukan atau bukan executable";
            case 6: return "Wine prefix tidak ditemukan";
            case 7: return "Windows EXE tidak ditemukan";
            case 8: return "folder kerja game tidak ditemukan";
            case 9: return "environment launch ditolak";
            case 10: return "proses PRoot gagal dibuat";
            case 11: return "direktori temporary PRoot gagal dibuat";
            case 12: return "loader glibc ARM64 tidak ditemukan";
            default: return "kesalahan launch tidak dikenal";
        }
    }

    private void startExplorerAndGame() {
        if (isFinishing() || isDestroyed()) return;
        try {
            prepareDriveLinks();
        } catch (java.io.IOException error) {
            appendSessionLog("[NEX][DRIVE] Mapping setup failed: " + error.getMessage());
            statusView.setText("Drive Mapping gagal: " + error.getMessage());
            return;
        }

        // Play mode starts the selected executable directly after wineboot has
        // completed. Desktop mode is a separate, Explorer-only session.
        if (sessionStartGame) {
            statusView.setText("Wine prefix siap · menjalankan game...");
            handler.postDelayed(this::launchGameProcess, 100L);
            scheduleProcessPoll();
            return;
        }

        appendSessionLog("[NEX] Desktop-only mode selected; no game EXE is scheduled. " +
                "Use PLAY in the library to launch the registered executable directly.");
        statusView.setText("Wine prefix siap · membuka desktop...");
        NexBridge.ProotLaunchResult shell = NexBridge.launchProot(
                required(EXTRA_PROOT), sessionRootfsPath, required(EXTRA_BOX64),
                required(EXTRA_WINE), required(EXTRA_PREFIX),
                "wine:explorer.exe", sessionWorkdir, sessionSocketPath,
                sessionLogFile.getAbsolutePath(),
                new String[] {"/desktop=NEX," + xServer.screenInfo.width +
                        "x" + xServer.screenInfo.height},
                sessionEnvironmentNames, sessionEnvironmentValues,
                sessionDriveHostPaths, sessionDriveLetters, sessionArchitecture);
        if (shell.success()) {
            desktopShellHandle = shell.handle;
            statusView.setText("Explorer berjalan · menunggu jendela X11...");
            appendSessionLog("[NEX] Explorer process launched; waiting for mapped X11 windows.");
        } else {
            appendSessionLog("[NEX][DESKTOP] Explorer launch rejected: " +
                    describeLaunchError(shell.launchError) + " · code=" +
                    shell.launchError + " errno=" + shell.systemError);
            statusView.setText("Desktop Explorer gagal: " +
                    describeLaunchError(shell.launchError) + " · code " +
                    shell.launchError + " · errno " + shell.systemError);
        }
        scheduleProcessPoll();
    }

    private void launchGameProcess() {
        if (isFinishing() || isDestroyed()) return;
        String executable = required(EXTRA_EXECUTABLE);
        String[] gameArguments = getIntent().getStringArrayExtra(EXTRA_ARGUMENTS);
        if (gameArguments == null) gameArguments = new String[0];
        appendSessionLog("[NEX][GAME] Launch requested: exe=" + executable +
                " workdir=" + sessionWorkdir + " arguments=" + gameArguments.length +
                " mappedDrives=" + sessionDriveLetters.length);
        NexBridge.ProotLaunchResult launch = NexBridge.launchProot(
                required(EXTRA_PROOT), sessionRootfsPath, required(EXTRA_BOX64),
                required(EXTRA_WINE), required(EXTRA_PREFIX),
                executable, sessionWorkdir, sessionSocketPath,
                sessionLogFile.getAbsolutePath(),
                gameArguments, sessionEnvironmentNames, sessionEnvironmentValues,
                sessionDriveHostPaths, sessionDriveLetters, sessionArchitecture);
        if (!launch.success()) {
            appendSessionLog("[NEX][GAME] Launch rejected: " +
                    describeLaunchError(launch.launchError) + " · code=" +
                    launch.launchError + " errno=" + launch.systemError);
            statusView.setText("Game gagal: " +
                    describeLaunchError(launch.launchError) + " · code " +
                    launch.launchError + " · errno " + launch.systemError);
            scheduleProcessPoll();
            return;
        }
        processHandle = launch.handle;
        appendSessionLog("[NEX][GAME] PRoot process started; handle=" + processHandle);
        statusView.setText(desktopShellHandle != 0L
                ? "Desktop Wine aktif · game sedang dimulai..."
                : "X Server aktif · game sedang dimulai...");
        scheduleProcessPoll();
    }

    private void appendSessionLog(String message) {
        if (sessionLogFile == null) return;
        try (java.io.FileOutputStream output =
                     new java.io.FileOutputStream(sessionLogFile, true)) {
            output.write((message + System.lineSeparator())
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (java.io.IOException error) {
            android.util.Log.e("NEX-DESKTOP", "Cannot append session diagnostic", error);
        }
    }

    private void logWineBuiltinDiagnostics(String rootfsPath) {
        appendSessionLog("[NEX][WINE] Checking installed PE builtin modules before wineboot.");
        String[] architectures = {"x86_64", "i386"};
        String[] modules = {
                "start.exe", "ntdll.dll", "kernel32.dll",
                "user32.dll", "shell32.dll", "ucrtbase.dll"
        };
        for (String architecture : architectures) {
            File directory = new File(rootfsPath,
                    "opt/wine/lib/wine/" + architecture + "-windows");
            appendSessionLog("[NEX][WINE] PE directory " + architecture +
                    " exists=" + directory.isDirectory() +
                    " readable=" + directory.canRead());
            for (String module : modules) {
                File file = new File(directory, module);
                appendSessionLog("[NEX][WINE] " + architecture + "/" + module +
                        " exists=" + file.isFile() +
                        " readable=" + file.canRead() +
                        " bytes=" + (file.isFile() ? file.length() : 0L));
            }
        }
    }

    private void appendMemorySnapshot(String stage) {
        try {
            android.app.ActivityManager manager =
                    (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
            android.app.ActivityManager.MemoryInfo memory =
                    new android.app.ActivityManager.MemoryInfo();
            if (manager != null) manager.getMemoryInfo(memory);
            long appPssMb = android.os.Debug.getPss() / 1024L;
            long nativeHeapMb = android.os.Debug.getNativeHeapAllocatedSize() /
                    (1024L * 1024L);
            long javaHeapMb = (Runtime.getRuntime().totalMemory() -
                    Runtime.getRuntime().freeMemory()) / (1024L * 1024L);
            appendSessionLog(String.format(java.util.Locale.US,
                    "[NEX][MEM] stage=%s avail=%dMB total=%dMB threshold=%dMB lowMemory=%s appPss=%dMB nativeHeap=%dMB javaHeap=%dMB",
                    stage, memory.availMem / (1024L * 1024L),
                    memory.totalMem / (1024L * 1024L),
                    memory.threshold / (1024L * 1024L), memory.lowMemory,
                    appPssMb, nativeHeapMb, javaHeapMb));
        } catch (Throwable error) {
            appendSessionLog("[NEX][MEM] snapshot failed at " + stage + ": " +
                    error.getClass().getSimpleName() + ": " + error.getMessage());
        }
    }

    private String[][] withEnvironmentOverride(
            String[] names, String[] values, String overrideName, String overrideValue) {
        java.util.LinkedHashMap<String, String> merged = new java.util.LinkedHashMap<>();
        if (names != null && values != null) {
            int count = Math.min(names.length, values.length);
            for (int index = 0; index < count; index++) {
                if (names[index] != null && !names[index].isEmpty()) {
                    merged.put(names[index], values[index] == null ? "" : values[index]);
                }
            }
        }
        merged.put(overrideName, overrideValue);
        String[] resultNames = new String[merged.size()];
        String[] resultValues = new String[merged.size()];
        int index = 0;
        for (java.util.Map.Entry<String, String> entry : merged.entrySet()) {
            resultNames[index] = entry.getKey();
            resultValues[index] = entry.getValue();
            index++;
        }
        return new String[][] {resultNames, resultValues};
    }

    private void copySessionLog() {
        if (sessionLogFile == null || !sessionLogFile.isFile()) {
            android.widget.Toast.makeText(this, "Log belum tersedia",
                    android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            byte[] data;
            try (java.io.RandomAccessFile input =
                         new java.io.RandomAccessFile(sessionLogFile, "r")) {
                long length = input.length();
                int count = (int) Math.min(length, 512L * 1024L);
                data = new byte[count];
                input.seek(Math.max(0L, length - count));
                input.readFully(data);
            }
            String log = new String(data, java.nio.charset.StandardCharsets.UTF_8);
            android.content.ClipboardManager clipboard =
                    (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (clipboard != null) {
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText(
                        "NEX diagnostic log", log));
                android.widget.Toast.makeText(this, "Log diagnostik disalin",
                        android.widget.Toast.LENGTH_SHORT).show();
            }
        } catch (java.io.IOException error) {
            android.widget.Toast.makeText(this, "Gagal membaca log: " + error.getMessage(),
                    android.widget.Toast.LENGTH_LONG).show();
        }
    }

    private String required(String key) {
        String value = getIntent().getStringExtra(key);
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException("Parameter desktop hilang: " + key);
        }
        return value;
    }

    private void scheduleProcessPoll() {
        handler.removeCallbacks(pollProcess);
        if (prefixInitHandle != 0L || desktopShellHandle != 0L || processHandle != 0L) {
            handler.postDelayed(pollProcess, 1200L);
        }
    }

    private void pollProcess() {
        boolean anyRunning = false;
        if (prefixInitHandle != 0L) {
            NexBridge.ProcessStatus boot = NexBridge.pollProcess(prefixInitHandle);
            if (boot.running()) {
                anyRunning = true;
                statusView.setText("Wine prefix sedang disiapkan...");
            } else if (boot.completed()) {
                handler.removeCallbacks(memoryDiagnostics);
                appendMemorySnapshot("wineboot-complete");
                NexBridge.destroyProcess(prefixInitHandle);
                prefixInitHandle = 0L;
                if (boot.exitCode == 0 && boot.terminationSignal == 0) {
                    if (markWinePrefixInitialized()) {
                        appendSessionLog("[NEX][WINE][PREFIX] Prefix structure verified: " +
                                "registry files, Windows system32 and dosdevices/c: are valid.");
                        startExplorerAndGame();
                    } else {
                        String issue;
                        try {
                            issue = winePrefixHealthIssue();
                        } catch (java.io.IOException error) {
                            issue = "Pemeriksaan prefix gagal: " + error.getMessage();
                        }
                        statusView.setText("Wineboot selesai, tetapi Wine prefix belum sehat: " +
                                (issue == null ? "validasi prefix gagal." : issue) +
                                " Game tidak dijalankan. Tekan LOG untuk diagnostik.");
                    }
                } else {
                    appendSessionLog("[NEX] wineboot exited: code=" + boot.exitCode +
                            " signal=" + boot.terminationSignal);
                    if (boot.exitCode == 137 || boot.terminationSignal == 9) {
                        appendSessionLog("[NEX][WINE] PRoot reports guest vpid 1 ended by SIGKILL " +
                                "(wineboot exit 137). This exit code does not identify who sent SIGKILL; " +
                                "the Android global free-memory snapshot cannot prove or exclude a per-app/cgroup OOM.");
                        statusView.setText("Wineboot menerima SIGKILL (137). Sumber belum diketahui; " +
                                "log lifecycle dan memori tersedia lewat LOG.");
                    } else {
                        statusView.setText("Wineboot gagal · exit " + boot.exitCode +
                                " · signal " + boot.terminationSignal +
                                ". Game dihentikan. Tekan LOG untuk menyalin diagnostik.");
                    }
                }
            } else {
                anyRunning = true;
                statusView.setText("Status inisialisasi Wine gagal diperiksa · errno " +
                        boot.systemError);
            }
        }
        if (desktopShellHandle != 0L) {
            NexBridge.ProcessStatus shell = NexBridge.pollProcess(desktopShellHandle);
            if (shell.running()) {
                anyRunning = true;
                int visibleWindows = xServerView != null
                        ? xServerView.getRenderer().getRenderableWindowCount() : 0;
                if (visibleWindows != lastReportedWindowCount) {
                    lastReportedWindowCount = visibleWindows;
                    appendSessionLog("[NEX] X11 renderable windows=" + visibleWindows);
                }
                statusView.setText(visibleWindows > 0
                        ? "Desktop Windows aktif · " + visibleWindows + " jendela"
                        : "Explorer berjalan · belum ada jendela yang dirender");
            } else if (shell.completed()) {
                NexBridge.destroyProcess(desktopShellHandle);
                desktopShellHandle = 0L;
                statusView.setText("Shell Wine berhenti · exit " + shell.exitCode +
                        " · signal " + shell.terminationSignal);
            } else {
                anyRunning = true;
                statusView.setText("Status shell gagal diperiksa · errno " + shell.systemError);
            }
        }
        if (processHandle != 0L) {
            NexBridge.ProcessStatus game = NexBridge.pollProcess(processHandle);
            if (game.running()) {
                anyRunning = true;
            } else if (game.completed()) {
                NexBridge.destroyProcess(processHandle);
                processHandle = 0L;
                appendSessionLog("[NEX][GAME] Process completed: exit=" + game.exitCode +
                        " signal=" + game.terminationSignal);
                statusView.setText("Game berhenti · exit " + game.exitCode +
                        " · signal " + game.terminationSignal);
            } else {
                anyRunning = true;
                statusView.setText("Status game gagal diperiksa · errno " + game.systemError);
            }
        }
        handler.removeCallbacks(pollProcess);
        if (anyRunning) handler.postDelayed(pollProcess, 1500L);
    }

    private void terminateProcess(long handle) {
        if (handle == 0L) return;
        boolean requested = NexBridge.terminateProcess(handle);
        NexBridge.ProcessStatus result = NexBridge.waitForProcess(handle, 1200L);
        appendSessionLog("[NEX][LIFECYCLE] onDestroy cleanup: SIGTERM requested=" +
                requested + " completed=" + result.completed() +
                " exit=" + result.exitCode + " signal=" + result.terminationSignal +
                " errno=" + result.systemError +
                (result.completed() ? "" :
                        "; escalating through native process-handle cleanup (SIGTERM, then SIGKILL)."));
        // Destroy always reaps the native process handle. If the first graceful
        // wait did not finish, nex_process_destroy performs a bounded SIGTERM /
        // SIGKILL escalation before the exclusive session lock is released.
        NexBridge.destroyProcess(handle);
    }

    private XKeycode mapKey(int code) {
        switch (code) {
            case KeyEvent.KEYCODE_ESCAPE: return XKeycode.KEY_ESC;
            case KeyEvent.KEYCODE_ENTER: return XKeycode.KEY_ENTER;
            case KeyEvent.KEYCODE_SPACE: return XKeycode.KEY_SPACE;
            case KeyEvent.KEYCODE_TAB: return XKeycode.KEY_TAB;
            case KeyEvent.KEYCODE_DEL: return XKeycode.KEY_BKSP;
            case KeyEvent.KEYCODE_DPAD_UP: return XKeycode.KEY_UP;
            case KeyEvent.KEYCODE_DPAD_DOWN: return XKeycode.KEY_DOWN;
            case KeyEvent.KEYCODE_DPAD_LEFT: return XKeycode.KEY_LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return XKeycode.KEY_RIGHT;
            case KeyEvent.KEYCODE_HOME: return XKeycode.KEY_HOME;
            case KeyEvent.KEYCODE_MOVE_END: return XKeycode.KEY_END;
            default: return XKeycode.KEY_NONE;
        }
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        XKeycode key = mapKey(keyCode);
        if (xServer != null && key != XKeycode.KEY_NONE) {
            xServer.injectKeyPress(key);
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        XKeycode key = mapKey(keyCode);
        if (xServer != null && key != XKeycode.KEY_NONE) {
            xServer.injectKeyRelease(key);
            return true;
        }
        return super.onKeyUp(keyCode, event);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (xServerView != null) xServerView.onResume();
        handler.removeCallbacks(telemetryUpdate);
        handler.post(telemetryUpdate);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(telemetryUpdate);
        if (xServerView != null) xServerView.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(pollProcess);
        handler.removeCallbacks(memoryDiagnostics);
        handler.removeCallbacks(telemetryUpdate);
        appendSessionLog("[NEX][LIFECYCLE] NexDesktopActivity.onDestroy; bootHandleActive=" +
                (prefixInitHandle != 0L) + " shellHandleActive=" +
                (desktopShellHandle != 0L) + " gameHandleActive=" +
                (processHandle != 0L));
        terminateProcess(prefixInitHandle);
        terminateProcess(processHandle);
        terminateProcess(desktopShellHandle);
        prefixInitHandle = 0L;
        processHandle = 0L;
        desktopShellHandle = 0L;
        if (connector != null) {
            connector.destroy();
            connector = null;
        }
        releaseSessionLock();
        super.onDestroy();
    }
}
