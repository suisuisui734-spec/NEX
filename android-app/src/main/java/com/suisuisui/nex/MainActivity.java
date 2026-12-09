package com.suisuisui.nex;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int REQUEST_RUNTIME_PACK = 4102;
    private static final String PREFS_RUNTIME = "nex_runtime_pack";

    private long runtimeHandle = 0L;
    private long processHandle = 0L;
    private final ExecutorService runtimePackExecutor = Executors.newSingleThreadExecutor();

    private EditText prootPath;
    private EditText rootfsPath;
    private EditText box64Path;
    private EditText winePath;
    private EditText prefixPath;
    private EditText gamePath;
    private EditText workingDirectory;
    private EditText gameArguments;
    private EditText environmentOverrides;
    private EditText packSha256;
    private Spinner runtimeKind;
    private Spinner prefixArchitecture;
    private TextView statusView;
    private TextView packStatusView;

    private EditText addPathField(LinearLayout parent, String hint) {
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setTextSize(13.0f);
        field.setHint(hint);
        field.setPadding(16, 10, 16, 10);
        parent.addView(field, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return field;
    }

    private TextView addLabel(LinearLayout parent, String value) {
        TextView label = new TextView(this);
        label.setText(value);
        label.setTextSize(14.0f);
        label.setPadding(2, 12, 2, 2);
        parent.addView(label);
        return label;
    }

    private Button addButton(LinearLayout parent, String title) {
        Button button = new Button(this);
        button.setText(title);
        parent.addView(button, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return button;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(20, 20, 20, 28);

        TextView title = new TextView(this);
        title.setText("NEX — Native Execution System");
        title.setTextSize(20.0f);
        title.setGravity(Gravity.START);
        content.addView(title);

        TextView explanation = new TextView(this);
        explanation.setText(
                "ARM64 runtime bridge • Mali-first Vulkan detection\n" +
                "Import a trusted PRoot + glibc-rootfs .nexpak package. The Android " +
                "PRoot launch bridge is still under development, so game execution is disabled."
        );
        explanation.setTextSize(12.0f);
        explanation.setPadding(2, 8, 2, 10);
        content.addView(explanation);

        addLabel(content, "Runtime Pack — SHA-256 from trusted release");
        packSha256 = addPathField(content, "64-character archive SHA-256");
        Button installPackButton = addButton(content, "Import & verify Runtime Pack (.nexpak)");
        packStatusView = addLabel(content, "No runtime pack imported in this session.");
        installPackButton.setOnClickListener(view -> chooseRuntimePack());

        addLabel(content, "PRoot Android executable");
        prootPath = addPathField(content, "/private/runtime/path/proot");

        addLabel(content, "Linux glibc rootfs");
        rootfsPath = addPathField(content, "/private/runtime/path/rootfs");

        addLabel(content, "Box64 AArch64 glibc binary (inside rootfs)");
        box64Path = addPathField(content, "/private/runtime/path/rootfs/usr/local/bin/box64");

        addLabel(content, "Wine x86_64 guest binary (inside rootfs)");
        winePath = addPathField(content, "/private/runtime/path/rootfs/opt/wine/bin/wine64");

        restoreInstalledRuntimePaths();

        addLabel(content, "Existing Wine prefix");
        prefixPath = addPathField(content, "/absolute/path/to/prefix");

        addLabel(content, "Windows game executable");
        gamePath = addPathField(content, "/absolute/path/to/game.exe");

        addLabel(content, "Game working directory");
        workingDirectory = addPathField(content, "/absolute/path/to/game-folder");

        addLabel(content, "Compatibility runtime");
        runtimeKind = new Spinner(this);
        runtimeKind.setAdapter(new ArrayAdapter<>(
                this,
                android.R.layout.simple_spinner_dropdown_item,
                new String[] {
                        "Wine ELF",
                        "Proton distribution Wine ELF (manual environment)"
                }));
        content.addView(runtimeKind);

        addLabel(content, "Wine prefix architecture");
        prefixArchitecture = new Spinner(this);
        prefixArchitecture.setAdapter(new ArrayAdapter<>(
                this,
                android.R.layout.simple_spinner_dropdown_item,
                new String[] {"Win32", "Win64"}));
        prefixArchitecture.setSelection(1);
        content.addView(prefixArchitecture);

        addLabel(content, "Game arguments (one argument per line)");
        gameArguments = new EditText(this);
        gameArguments.setTextSize(13.0f);
        gameArguments.setSingleLine(false);
        gameArguments.setMinLines(2);
        gameArguments.setMaxLines(5);
        gameArguments.setHint("--example\n-value");
        content.addView(gameArguments);

        addLabel(content, "Extra environment (KEY=VALUE, one per line)");
        environmentOverrides = new EditText(this);
        environmentOverrides.setTextSize(13.0f);
        environmentOverrides.setSingleLine(false);
        environmentOverrides.setMinLines(2);
        environmentOverrides.setMaxLines(5);
        environmentOverrides.setHint("DXVK_ASYNC=1");
        content.addView(environmentOverrides);

        Button launchButton = addButton(content, "Game launch — PRoot bridge pending");
        Button pollButton = addButton(content, "Check process");
        Button stopButton = addButton(content, "Stop process");
        launchButton.setEnabled(false);
        pollButton.setEnabled(false);
        stopButton.setEnabled(false);

        statusView = new TextView(this);
        statusView.setTextSize(12.0f);
        statusView.setPadding(2, 18, 2, 8);
        statusView.setText("Initializing native runtime...");
        content.addView(statusView);

        ScrollView scrollView = new ScrollView(this);
        scrollView.addView(content);
        setContentView(scrollView);

        launchButton.setOnClickListener(view -> launchGame());
        pollButton.setOnClickListener(view -> checkProcess());
        stopButton.setOnClickListener(view -> stopProcess());

        initializeNex();
    }

    private void restoreInstalledRuntimePaths() {
        SharedPreferences preferences = getSharedPreferences(PREFS_RUNTIME, MODE_PRIVATE);
        String proot = preferences.getString("proot", "");
        String rootfs = preferences.getString("rootfs", "");
        String box64 = preferences.getString("box64", "");
        String wine = preferences.getString("wine", "");
        if (isExecutableFile(proot) && new File(rootfs).isDirectory() &&
                isExecutableFile(box64) && isExecutableFile(wine)) {
            prootPath.setText(proot);
            rootfsPath.setText(rootfs);
            box64Path.setText(box64);
            winePath.setText(wine);
        } else {
            preferences.edit().clear().apply();
        }
    }

    private boolean isExecutableFile(String path) {
        if (path == null || path.isEmpty()) return false;
        File file = new File(path);
        return file.isFile() && file.canExecute();
    }

    private void chooseRuntimePack() {
        String digest = packSha256.getText().toString().trim();
        if (!digest.matches("(?i)[0-9a-f]{64}")) {
            packStatusView.setText(
                    "Paste the 64-character SHA-256 published separately with the trusted release.");
            return;
        }
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        try {
            startActivityForResult(intent, REQUEST_RUNTIME_PACK);
        } catch (RuntimeException error) {
            packStatusView.setText("File picker unavailable: " + error.getMessage());
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_RUNTIME_PACK || resultCode != RESULT_OK ||
                data == null || data.getData() == null) {
            return;
        }
        installRuntimePack(data.getData());
    }

    private void installRuntimePack(Uri source) {
        if (processHandle != 0L) {
            packStatusView.setText("Stop the tracked process before replacing runtime files.");
            return;
        }
        final String expectedDigest = packSha256.getText().toString().trim();
        packStatusView.setText("Verifying archive digest, manifest, ABI and component files...");
        runtimePackExecutor.execute(() -> {
            try {
                RuntimePackManager.InstalledPack pack = RuntimePackManager.install(
                        getApplicationContext(), source, expectedDigest);
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    prootPath.setText(pack.prootExecutable.getAbsolutePath());
                    rootfsPath.setText(pack.rootfsDirectory.getAbsolutePath());
                    box64Path.setText(pack.box64Executable.getAbsolutePath());
                    winePath.setText(pack.wineExecutable.getAbsolutePath());
                    getSharedPreferences(PREFS_RUNTIME, MODE_PRIVATE).edit()
                            .putString("proot", pack.prootExecutable.getAbsolutePath())
                            .putString("rootfs", pack.rootfsDirectory.getAbsolutePath())
                            .putString("box64", pack.box64Executable.getAbsolutePath())
                            .putString("wine", pack.wineExecutable.getAbsolutePath())
                            .apply();
                    packStatusView.setText(
                            "Installed " + pack.packId + " v" + pack.version +
                            " • " + pack.fileCount + " verified files\n" +
                            "PRoot: Android ARM64/Bionic\n" +
                            "Box64: AArch64/glibc inside Linux rootfs\n" +
                            "Wine: x86_64 Linux guest ELF\n" +
                            "Import and verification succeeded. Game launch remains disabled " +
                            "until the PRoot process bridge is implemented."
                    );
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (!isFinishing()) {
                        packStatusView.setText("Runtime pack rejected: " + error.getMessage());
                    }
                });
            }
        });
    }

    private void initializeNex() {
        try {
            runtimeHandle = NexBridge.createRuntime();
            if (runtimeHandle == 0L) {
                statusView.setText("NEX native runtime creation failed.");
                return;
            }

            boolean initialized = NexBridge.initializeRuntime(
                    runtimeHandle, 1, 2, true, true);
            if (!initialized) {
                statusView.setText("NEX runtime initialization failed.");
                return;
            }

            boolean started = NexBridge.startRuntime(runtimeHandle);
            statusView.setText(
                    "NEX runtime ready: " + started + "\n" +
                    "Runtime state: " + NexBridge.runtimeState(runtimeHandle) + "\n" +
                    "Vulkan: " + NexBridge.graphicsSummary()
            );
        } catch (UnsatisfiedLinkError error) {
            statusView.setText("NEX native library could not be loaded:\n" +
                    error.getMessage());
        } catch (RuntimeException error) {
            statusView.setText("NEX initialization error:\n" + error.getMessage());
        }
    }

    private String[] parseLines(EditText field) {
        String text = field.getText().toString();
        if (text.trim().isEmpty()) return new String[0];

        String[] lines = text.split("\\r?\\n");
        ArrayList<String> values = new ArrayList<>();
        for (String line : lines) {
            String value = line.trim();
            if (!value.isEmpty()) values.add(value);
        }
        return values.toArray(new String[0]);
    }

    private String[][] parseEnvironment() {
        ArrayList<String> names = new ArrayList<>();
        ArrayList<String> values = new ArrayList<>();
        for (String line : parseLines(environmentOverrides)) {
            int separator = line.indexOf('=');
            if (separator <= 0) {
                statusView.setText("Invalid environment entry: " + line);
                return null;
            }
            names.add(line.substring(0, separator).trim());
            values.add(line.substring(separator + 1));
        }
        return new String[][] {
                names.toArray(new String[0]),
                values.toArray(new String[0])
        };
    }

    private void launchGame() {
        statusView.setText(
                "Game launch is disabled until the PRoot-based Linux/glibc execution " +
                "bridge is implemented. Directly starting a Linux Box64 binary from " +
                "the Android/Bionic process is not a valid substitute."
        );
    }

    private void checkProcess() {
        if (processHandle == 0L) {
            statusView.setText("No active NEX process.");
            return;
        }

        NexBridge.ProcessStatus result = NexBridge.pollProcess(processHandle);
        if (result.running()) {
            statusView.setText("Game process is still running.");
        } else if (result.completed()) {
            statusView.setText(
                    "Game process completed.\nExit code: " + result.exitCode +
                    "\nTermination signal: " + result.terminationSignal
            );
            releaseProcessHandle();
        } else {
            statusView.setText("Process polling failed. System error: " +
                    result.systemError);
        }
    }

    private void stopProcess() {
        if (processHandle == 0L) {
            statusView.setText("No active NEX process.");
            return;
        }

        boolean requested = NexBridge.terminateProcess(processHandle);
        NexBridge.ProcessStatus result = NexBridge.waitForProcess(processHandle, 1000L);
        if (result.completed()) {
            statusView.setText("Game process stopped. Exit code: " + result.exitCode +
                    ", signal: " + result.terminationSignal);
            releaseProcessHandle();
        } else {
            statusView.setText("Stop requested: " + requested +
                    ". Process may still be shutting down; check again.");
        }
    }

    private void releaseProcessHandle() {
        if (processHandle != 0L) {
            NexBridge.destroyProcess(processHandle);
            processHandle = 0L;
        }
    }

    @Override
    protected void onDestroy() {
        releaseProcessHandle();
        runtimePackExecutor.shutdownNow();
        if (runtimeHandle != 0L) {
            if (NexBridge.runtimeState(runtimeHandle) == 2) {
                NexBridge.stopRuntime(runtimeHandle);
            }
            NexBridge.destroyRuntime(runtimeHandle);
            runtimeHandle = 0L;
        }
        super.onDestroy();
    }
}
