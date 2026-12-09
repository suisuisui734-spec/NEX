package com.suisuisui.nex;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.ScrollView;
import android.widget.TextView;

public final class MainActivity extends Activity {
    private long runtimeHandle = 0L;
    private TextView statusView;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        statusView = new TextView(this);
        statusView.setTextSize(15.0f);
        statusView.setPadding(28, 36, 28, 36);
        statusView.setGravity(Gravity.START);
        statusView.setText("NEX Native Bridge\\nInitializing...");

        ScrollView container = new ScrollView(this);
        container.addView(statusView);
        setContentView(container);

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
                    runtimeHandle,
                    1,      // Balanced profile
                    2,      // Info log level
                    true,   // Telemetry enabled
                    true    // Prefer Mali-aware graphics policy
            );
            if (!initialized) {
                statusView.setText("NEX runtime initialization failed.");
                return;
            }

            boolean started = NexBridge.startRuntime(runtimeHandle);
            int state = NexBridge.runtimeState(runtimeHandle);
            String gpu = NexBridge.graphicsSummary();

            statusView.setText(
                    "NEX Android Bridge\\n\\n" +
                    "Native library: loaded\\n" +
                    "Runtime initialized: yes\\n" +
                    "Runtime started: " + started + "\\n" +
                    "Runtime state: " + state + "\\n\\n" +
                    "Vulkan device summary:\\n" + gpu
            );
        } catch (UnsatisfiedLinkError error) {
            statusView.setText("NEX native library could not be loaded:\\n" +
                    error.getMessage());
        } catch (RuntimeException error) {
            statusView.setText("NEX initialization error:\\n" + error.getMessage());
        }
    }

    @Override
    protected void onDestroy() {
        if (runtimeHandle != 0L) {
            int state = NexBridge.runtimeState(runtimeHandle);
            if (state == 2) {
                NexBridge.stopRuntime(runtimeHandle);
            }
            NexBridge.destroyRuntime(runtimeHandle);
            runtimeHandle = 0L;
        }
        super.onDestroy();
    }
}
