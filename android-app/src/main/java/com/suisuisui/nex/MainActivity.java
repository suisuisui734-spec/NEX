package com.suisuisui.nex;

import android.app.Activity;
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

public final class MainActivity extends Activity {
    private long runtimeHandle = 0L;
    private long processHandle = 0L;

    private EditText box64Path;
    private EditText winePath;
    private EditText prefixPath;
    private EditText gamePath;
    private EditText workingDirectory;
    private EditText gameArguments;
    private Spinner runtimeKind;
    private Spinner prefixArchitecture;
    private TextView statusView;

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
                "ARM64 runtime bridge • Mali-first Vulkan detection\\n" +
                "The launcher requires existing, app-accessible absolute paths. " +
                "This APK does not include Box64/Wine binaries or create a Wine prefix."
        );
        explanation.setTextSize(12.0f);
        explanation.setPadding(2, 8, 2, 10);
        content.addView(explanation);

        addLabel(content, "Box64 executable");
        box64Path = addPathField(content, "/absolute/path/to/box64");

        addLabel(content, "Wine ELF binary");
        winePath = addPathField(content, "/absolute/path/to/wine");

        addLabel(content, "Existing Wine prefix");
        prefixPath = addPathField(content, "/absolute/path/to/prefix");

        addLabel(content, "Windows game executable");
        gamePath = addPathField(content, "/absolute/path/to/game.exe");

        addLabel(content, "Game working directory");
        workingDirectory = addPathField(content, "/absolute/path/to/game-folder");

        addLabel(content, "Runtime type");
        runtimeKind = new Spinner(this);
        runtimeKind.setAdapter(new ArrayAdapter<>(
                this,
                android.R.layout.simple_spinner_dropdown_item,
                new String[] {"Wine ELF", "Proton distribution Wine ELF"}));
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
        gameArguments.setHint("--example\\n-value");
        content.addView(gameArguments);

        Button launchButton = addButton(content, "Launch through NEX");
        Button pollButton = addButton(content, "Check process");
        Button stopButton = addButton(content, "Stop process");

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
                    "NEX runtime ready: " + started + "\\n" +
                    "Runtime state: " + NexBridge.runtimeState(runtimeHandle) + "\\n" +
                    "Vulkan: " + NexBridge.graphicsSummary()
            );
        } catch (UnsatisfiedLinkError error) {
            statusView.setText("NEX native library could not be loaded:\\n" +
                    error.getMessage());
        } catch (RuntimeException error) {
            statusView.setText("NEX initialization error:\\n" + error.getMessage());
        }
    }

    private String[] parseArguments() {
        String text = gameArguments.getText().toString();
        if (text.trim().isEmpty()) return new String[0];

        String[] lines = text.split("\\r?\\n");
        java.util.ArrayList<String> values = new java.util.ArrayList<>();
        for (String line : lines) {
            String value = line.trim();
            if (!value.isEmpty()) values.add(value);
        }
        return values.toArray(new String[0]);
    }

    private void launchGame() {
        if (runtimeHandle == 0L || NexBridge.runtimeState(runtimeHandle) != 2) {
            statusView.setText("Initialize NEX runtime before launching.");
            return;
        }
        if (processHandle != 0L) {
            statusView.setText("A process is already tracked. Check or stop it first.");
            return;
        }

        try {
            NexBridge.LaunchResult result = NexBridge.launchCompatibility(
                    box64Path.getText().toString().trim(),
                    winePath.getText().toString().trim(),
                    prefixPath.getText().toString().trim(),
                    gamePath.getText().toString().trim(),
                    workingDirectory.getText().toString().trim(),
                    parseArguments(),
                    new String[0],
                    new String[0],
                    runtimeKind.getSelectedItemPosition(),
                    prefixArchitecture.getSelectedItemPosition(),
                    true
            );

            if (!result.success()) {
                statusView.setText(
                        "Launch rejected.\\n" +
                        "Compatibility error: " + result.compatibilityError + "\\n" +
                        "Process error: " + result.launchError + "\\n" +
                        "System error: " + result.systemError + "\\n" +
                        "Check that all paths are absolute, accessible, and executable."
                );
                return;
            }

            processHandle = result.handle;
            statusView.setText("NEX started process. Handle: " + processHandle +
                    "\\nUse Check process to inspect its status.");
        } catch (UnsatisfiedLinkError error) {
            statusView.setText("Native launch API unavailable: " + error.getMessage());
        } catch (RuntimeException error) {
            statusView.setText("Launch error: " + error.getMessage());
        }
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
                    "Game process completed.\\nExit code: " + result.exitCode +
                    "\\nTermination signal: " + result.terminationSignal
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
