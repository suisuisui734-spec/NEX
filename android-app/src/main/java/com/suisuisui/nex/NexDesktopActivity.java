package com.suisuisui.nex;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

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

    private final Handler handler = new Handler(Looper.getMainLooper());
    private long processHandle;
    private XServer xServer;
    private XServerView xServerView;
    private XConnectorEpoll connector;
    private TextView statusView;
    private boolean leftButtonDown;

    private final Runnable pollProcess = this::pollProcess;

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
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
        buildDisplayUi();
        startDesktopSession();
    }

    private void buildDisplayUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(9, 13, 19));

        LinearLayout toolbar = new LinearLayout(this);
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setGravity(android.view.Gravity.CENTER_VERTICAL);
        toolbar.setPadding(dp(12), dp(4), dp(8), dp(4));
        toolbar.setBackgroundColor(Color.rgb(19, 28, 38));

        TextView title = new TextView(this);
        title.setText("NEX DESKTOP");
        title.setTextColor(Color.WHITE);
        title.setTextSize(14);
        title.setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD);
        toolbar.addView(title, new LinearLayout.LayoutParams(0, dp(44), 1f));

        statusView = new TextView(this);
        statusView.setText("Menyiapkan X Server...");
        statusView.setTextColor(Color.rgb(155, 178, 190));
        statusView.setTextSize(11);
        toolbar.addView(statusView);

        Button close = new Button(this);
        close.setText("Tutup");
        close.setAllCaps(false);
        close.setTextSize(12);
        close.setOnClickListener(view -> finish());
        toolbar.addView(close, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));

        root.addView(toolbar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));

        FrameLayout displayFrame = new FrameLayout(this);
        root.addView(displayFrame, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        android.util.DisplayMetrics metrics = getResources().getDisplayMetrics();
        int width = Math.max(ScreenInfo.MIN_WIDTH, metrics.widthPixels);
        int height = Math.max(ScreenInfo.MIN_HEIGHT, metrics.heightPixels - dp(48));
        xServer = new XServer(this, new ScreenInfo(width, height));
        xServer.setWindowFocusController((className, handle) -> { });
        xServerView = new XServerView(this, xServer);
        xServer.setRenderer(xServerView.getRenderer());
        displayFrame.addView(xServerView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        xServerView.setFocusable(true);
        xServerView.setFocusableInTouchMode(true);
        xServerView.requestFocus();
        xServerView.setOnTouchListener(this::onDisplayTouch);
    }

    private boolean onDisplayTouch(View view, MotionEvent event) {
        if (xServer == null) return false;
        int x = Math.round(event.getX() * xServer.screenInfo.width /
                Math.max(1, view.getWidth()));
        int y = Math.round(event.getY() * xServer.screenInfo.height /
                Math.max(1, view.getHeight()));
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                xServer.injectPointerMove(x, y);
                xServer.injectPointerButtonPress(Pointer.Button.BUTTON_LEFT);
                leftButtonDown = true;
                return true;
            case MotionEvent.ACTION_MOVE:
                xServer.injectPointerMove(x, y);
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                xServer.injectPointerMove(x, y);
                if (leftButtonDown) {
                    xServer.injectPointerButtonRelease(Pointer.Button.BUTTON_LEFT);
                    leftButtonDown = false;
                }
                return true;
            default:
                return true;
        }
    }

    private void startDesktopSession() {
        try {
            String rootfsPath = required(EXTRA_ROOTFS);
            File guestSocketDirectory = new File(rootfsPath, "tmp/.X11-unix");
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

            statusView.setText("X Server aktif · memulai Wine...");
            String[] args = getIntent().getStringArrayExtra(EXTRA_ARGUMENTS);
            String[] names = getIntent().getStringArrayExtra(EXTRA_ENV_NAMES);
            String[] values = getIntent().getStringArrayExtra(EXTRA_ENV_VALUES);
            NexBridge.ProotLaunchResult launch = NexBridge.launchProot(
                    required(EXTRA_PROOT), rootfsPath, required(EXTRA_BOX64),
                    required(EXTRA_WINE), required(EXTRA_PREFIX),
                    required(EXTRA_EXECUTABLE), required(EXTRA_WORKDIR),
                    socketDirectory.getAbsolutePath(),
                    args == null ? new String[0] : args,
                    names == null ? new String[0] : names,
                    values == null ? new String[0] : values,
                    getIntent().getIntExtra(EXTRA_PREFIX_ARCH, 1));
            if (!launch.success()) {
                statusView.setText("Peluncuran gagal · kode " + launch.launchError +
                        " · errno " + launch.systemError);
                return;
            }
            processHandle = launch.handle;
            statusView.setText("Desktop aktif · menunggu jendela game...");
            handler.postDelayed(pollProcess, 1500L);
        } catch (Exception error) {
            statusView.setText("Desktop gagal dimulai: " +
                    (error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage()));
        }
    }

    private String required(String key) {
        String value = getIntent().getStringExtra(key);
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException("Parameter desktop hilang: " + key);
        }
        return value;
    }

    private void pollProcess() {
        if (processHandle == 0L) return;
        NexBridge.ProcessStatus status = NexBridge.pollProcess(processHandle);
        if (status.running()) {
            handler.postDelayed(pollProcess, 1500L);
        } else if (status.completed()) {
            statusView.setText("Proses game berhenti · exit " + status.exitCode +
                    " · signal " + status.terminationSignal);
            releaseProcess();
        } else {
            statusView.setText("Status proses gagal diperiksa · errno " + status.systemError);
        }
    }

    private void releaseProcess() {
        handler.removeCallbacks(pollProcess);
        if (processHandle != 0L) {
            NexBridge.destroyProcess(processHandle);
            processHandle = 0L;
        }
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
    }

    @Override
    protected void onPause() {
        if (xServerView != null) xServerView.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(pollProcess);
        if (processHandle != 0L) {
            NexBridge.terminateProcess(processHandle);
            releaseProcess();
        }
        if (connector != null) {
            connector.destroy();
            connector = null;
        }
        super.onDestroy();
    }
}
