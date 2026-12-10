package com.suisuisui.nex;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.provider.DocumentsContract;
import android.os.Environment;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.AdapterView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final class GameEntry {
        final String name;
        final String executable;
        final String root;
        final String box64Preset;
        final String resolution;
        final String arguments;
        final String environment;

        GameEntry(String name, String executable, String root) {
            this(name, executable, root, "INHERIT", "INHERIT", "", "");
        }

        GameEntry(String name, String executable, String root, String box64Preset,
                  String resolution, String arguments, String environment) {
            this.name = name;
            this.executable = executable;
            this.root = root;
            this.box64Preset = isValidGameBox64Preset(box64Preset)
                    ? box64Preset : "INHERIT";
            this.resolution = isValidGameResolution(resolution)
                    ? resolution : "INHERIT";
            this.arguments = arguments == null ? "" : arguments;
            this.environment = environment == null ? "" : environment;
        }
    }

    private static boolean isValidGameBox64Preset(String value) {
        return "INHERIT".equals(value) || "STABILITY".equals(value) ||
                "BALANCED".equals(value) || "PERFORMANCE".equals(value);
    }

    private static boolean isValidGameResolution(String value) {
        return "INHERIT".equals(value) || "AUTO".equals(value) ||
                "1280x720".equals(value) || "1024x768".equals(value) ||
                "960x540".equals(value);
    }

    private static final int REQUEST_RUNTIME_PACK = 4102;
    private static final int REQUEST_GAME_FOLDER = 4104;
    private static final int REQUEST_STORAGE_PERMISSION = 4105;
    private static final int REQUEST_DRIVE_FOLDER = 4106;
    private static final String PREFS_RUNTIME = "nex_runtime_pack";
    private static final String PREFS_SETTINGS = "nex_user_settings";

    private static final int COLOR_BACKGROUND = Color.rgb(10, 15, 21);
    private static final int COLOR_CARD = Color.rgb(20, 28, 38);
    private static final int COLOR_CARD_ALT = Color.rgb(25, 35, 46);
    private static final int COLOR_TEXT = Color.rgb(239, 244, 249);
    private static final int COLOR_MUTED = Color.rgb(153, 167, 181);
    private static final int COLOR_ACCENT = Color.rgb(40, 190, 160);
    private static final int COLOR_BORDER = Color.rgb(43, 57, 70);

    private long runtimeHandle = 0L;
    private long processHandle = 0L;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Runnable processPollRunnable = () -> checkProcess();
    private final ExecutorService runtimePackExecutor = Executors.newSingleThreadExecutor();

    // These paths are populated by the verified installer and are not user-editable.
    private EditText prootPath;
    private EditText rootfsPath;
    private EditText box64Path;
    private EditText winePath;

    private EditText prefixPath;
    private EditText gamePath;
    private EditText workingDirectory;
    private EditText gameArguments;
    private EditText environmentOverrides;
    private Spinner prefixArchitecture;
    private Spinner displayResolution;

    private Uri selectedRuntimePackUri;
    private String selectedRuntimePackName = "";
    private TextView runtimeInstalledView;
    private TextView gameLibraryStatus;
    private TextView containerStatusView;
    private TextView driveMappingStatusView;
    private String pendingDriveLetter = "";
    private ContainerManager containerManager;
    private TextView launchStatusView;
    private Button addGameButton;
    private Button desktopButton;
    private LinearLayout gameListContainer;
    private final ArrayList<GameEntry> gameEntries = new ArrayList<>();
    private TextView packFileView;
    private TextView packStatusView;
    private TextView statusView;

    private Button choosePackButton;
    private Button installRuntimeButton;
    private Button cancelPackButton;
    private ProgressBar packProgressBar;
    private LinearLayout advancedContainer;
    private Button advancedToggle;
    private Button launchButton;
    private Button pollButton;
    private Button stopButton;

    private volatile boolean runtimePackInProgress = false;
    private volatile boolean runtimePackCancelRequested = false;

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private GradientDrawable roundedBackground(int color, int strokeColor, int radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) drawable.setStroke(dp(1), strokeColor);
        return drawable;
    }

    private TextView text(String value, float sizeSp, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(sizeSp);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private LinearLayout verticalLayout() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout layout = verticalLayout();
        layout.setPadding(dp(16), dp(16), dp(16), dp(16));
        layout.setBackground(roundedBackground(COLOR_CARD, COLOR_BORDER, 18));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(14);
        parent.addView(layout, params);
        return layout;
    }

    private void addGap(LinearLayout parent, int heightDp) {
        View gap = new View(this);
        parent.addView(gap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp)));
    }

    private Button button(String title, boolean primary) {
        Button button = new Button(this);
        button.setText(title);
        button.setAllCaps(false);
        button.setTextSize(14);
        button.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        button.setTextColor(primary ? Color.rgb(5, 24, 22) : COLOR_TEXT);
        button.setPadding(dp(12), dp(8), dp(12), dp(8));
        button.setMinHeight(dp(48));
        button.setBackground(roundedBackground(
                primary ? COLOR_ACCENT : COLOR_CARD_ALT,
                primary ? 0 : COLOR_BORDER, 12));
        return button;
    }

    private Button addFullButton(LinearLayout parent, String title, boolean primary) {
        Button button = button(title, primary);
        parent.addView(button, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return button;
    }

    private EditText addPathField(LinearLayout parent, String hint) {
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setTextSize(14);
        field.setTextColor(COLOR_TEXT);
        field.setHintTextColor(COLOR_MUTED);
        field.setHint(hint);
        field.setPadding(dp(10), dp(8), dp(10), dp(8));
        field.setBackgroundTintList(android.content.res.ColorStateList.valueOf(COLOR_ACCENT));
        parent.addView(field, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return field;
    }

    private void addFieldLabel(LinearLayout parent, String value) {
        TextView label = text(value, 13, COLOR_MUTED, true);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(12);
        parent.addView(label, params);
    }

    private EditText hiddenPathField() {
        return new EditText(this);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        ScrollView scrollView = new ScrollView(this);
        scrollView.setFillViewport(true);
        scrollView.setBackgroundColor(COLOR_BACKGROUND);

        LinearLayout content = verticalLayout();
        content.setPadding(dp(18), dp(28), dp(18), dp(28));
        scrollView.addView(content);
        setContentView(scrollView);

        TextView brand = text("NEX", 30, COLOR_TEXT, true);
        content.addView(brand);
        TextView subtitle = text("Windows games on Android", 14, COLOR_MUTED, false);
        content.addView(subtitle);
        addGap(content, 20);

        LinearLayout runtimeCard = card(content);
        runtimeCard.addView(text("RUNTIME PACK", 11, COLOR_ACCENT, true));
        addGap(runtimeCard, 5);
        runtimeCard.addView(text("Pasang Wine 11 + Box64", 20, COLOR_TEXT, true));
        addGap(runtimeCard, 5);
        runtimeCard.addView(text(
                "Pilih ZIP artefak NEX dari GitHub Actions. Tidak perlu diekstrak.",
                13, COLOR_MUTED, false));
        addGap(runtimeCard, 14);

        runtimeInstalledView = text("RUNTIME BELUM DIPASANG", 12, COLOR_MUTED, true);
        runtimeCard.addView(runtimeInstalledView);
        addGap(runtimeCard, 12);

        choosePackButton = addFullButton(runtimeCard, "Pilih ZIP Runtime Pack", false);
        addGap(runtimeCard, 8);
        packFileView = text("Belum ada ZIP yang dipilih", 12, COLOR_MUTED, false);
        runtimeCard.addView(packFileView);
        addGap(runtimeCard, 12);

        installRuntimeButton = addFullButton(runtimeCard, "Pasang Runtime Pack", true);
        installRuntimeButton.setEnabled(false);
        packProgressBar = new ProgressBar(
                this, null, android.R.attr.progressBarStyleHorizontal);
        packProgressBar.setMax(100);
        packProgressBar.setVisibility(View.GONE);
        LinearLayout.LayoutParams progressParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(6));
        progressParams.topMargin = dp(12);
        runtimeCard.addView(packProgressBar, progressParams);

        packStatusView = text(
                "Unduh ZIP artefak NEX, lalu pilih ZIP tersebut di sini.",
                12, COLOR_MUTED, false);
        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statusParams.topMargin = dp(10);
        runtimeCard.addView(packStatusView, statusParams);

        cancelPackButton = addFullButton(runtimeCard, "Batalkan pemasangan", false);
        cancelPackButton.setVisibility(View.GONE);
        cancelPackButton.setOnClickListener(view -> {
            runtimePackCancelRequested = true;
            cancelPackButton.setEnabled(false);
            packStatusView.setText("Pembatalan diminta. Membersihkan file sementara...");
        });

        choosePackButton.setOnClickListener(view -> chooseRuntimePack());
        installRuntimeButton.setOnClickListener(view -> installRuntimePack());

        // Runtime paths are internal installation details, not fields users need to fill in.
        prootPath = hiddenPathField();
        rootfsPath = hiddenPathField();
        box64Path = hiddenPathField();
        winePath = hiddenPathField();
        restoreInstalledRuntimePaths();
        updateRuntimeInstalledView();

        LinearLayout libraryCard = card(content);
        libraryCard.addView(text("LIBRARY", 11, COLOR_ACCENT, true));
        addGap(libraryCard, 5);
        libraryCard.addView(text("Game Saya", 21, COLOR_TEXT, true));
        addGap(libraryCard, 4);
        gameLibraryStatus = text("Belum ada game.", 12, COLOR_MUTED, false);
        libraryCard.addView(gameLibraryStatus);
        addGap(libraryCard, 10);
        gameListContainer = verticalLayout();
        libraryCard.addView(gameListContainer);
        desktopButton = addFullButton(libraryCard, "Buka Desktop", false);
        desktopButton.setOnClickListener(view -> launchDesktop());
        addGap(libraryCard, 8);
        launchStatusView = text("Status: siap.", 12, COLOR_MUTED, false);
        LinearLayout.LayoutParams launchStatusParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        launchStatusParams.topMargin = dp(4);
        launchStatusParams.bottomMargin = dp(10);
        libraryCard.addView(launchStatusView, launchStatusParams);
        addGameButton = addFullButton(libraryCard, "+ Tambahkan Game", false);
        addGameButton.setOnClickListener(view -> chooseGameFolder());
        restoreGameLibrary();

        containerManager = new ContainerManager(this);
        LinearLayout containerCard = card(content);
        containerCard.addView(text("CONTAINERS", 11, COLOR_ACCENT, true));
        addGap(containerCard, 5);
        containerCard.addView(text("Profil lingkungan Windows", 19, COLOR_TEXT, true));
        addGap(containerCard, 4);
        containerStatusView = text("", 12, COLOR_MUTED, false);
        containerCard.addView(containerStatusView);
        addGap(containerCard, 10);
        Button switchContainerButton = addFullButton(containerCard, "Pilih Container", false);
        switchContainerButton.setOnClickListener(view -> showContainerPicker());
        addGap(containerCard, 8);
        Button createContainerButton = addFullButton(containerCard, "+ Buat Container", true);
        createContainerButton.setOnClickListener(view -> showCreateContainerDialog());
        addGap(containerCard, 8);
        Button editContainerButton = addFullButton(containerCard, "Atur Container Aktif", false);
        editContainerButton.setOnClickListener(view -> showEditContainerDialog());
        addGap(containerCard, 8);
        Button removeContainerButton = addFullButton(containerCard, "Hapus Profil Aktif", false);
        removeContainerButton.setOnClickListener(view -> removeActiveContainer());
        updateContainerStatus();

        LinearLayout driveCard = card(content);
        driveCard.addView(text("DRIVE MAPPING", 11, COLOR_ACCENT, true));
        addGap(driveCard, 5);
        driveCard.addView(text("Folder Windows tambahan", 19, COLOR_TEXT, true));
        addGap(driveCard, 4);
        driveMappingStatusView = text("Belum ada drive tambahan.", 12, COLOR_MUTED, false);
        driveCard.addView(driveMappingStatusView);
        addGap(driveCard, 10);
        Button manageDriveButton = addFullButton(driveCard, "Kelola Drive Mapping", false);
        manageDriveButton.setOnClickListener(view -> showDriveMappingDialog());
        updateDriveMappingStatus();

        prefixPath = hiddenPathField();
        gamePath = hiddenPathField();
        workingDirectory = hiddenPathField();

        LinearLayout settingsCard = card(content);
        settingsCard.addView(text("PENGATURAN", 11, COLOR_ACCENT, true));
        addGap(settingsCard, 5);
        settingsCard.addView(text("Tampilan & eksekusi", 20, COLOR_TEXT, true));

        addFieldLabel(settingsCard, "Resolusi desktop");
        displayResolution = new Spinner(this);
        displayResolution.setAdapter(new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_dropdown_item,
                new String[] {"Otomatis mengikuti layar", "1280 × 720",
                        "1024 × 768", "960 × 540"}));
        settingsCard.addView(displayResolution);

        addFieldLabel(settingsCard, "Arsitektur Wine prefix");
        prefixArchitecture = new Spinner(this);
        prefixArchitecture.setAdapter(new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_dropdown_item,
                new String[] {"Win64 WoW64 — aplikasi 32-bit & 64-bit"}));
        settingsCard.addView(prefixArchitecture);

        addFieldLabel(settingsCard, "Argumen game (satu per baris)");
        gameArguments = new EditText(this);
        gameArguments.setTextSize(14);
        gameArguments.setTextColor(COLOR_TEXT);
        gameArguments.setHintTextColor(COLOR_MUTED);
        gameArguments.setMinLines(2);
        gameArguments.setMaxLines(4);
        gameArguments.setHint("-windowed");
        gameArguments.setBackgroundTintList(
                android.content.res.ColorStateList.valueOf(COLOR_ACCENT));
        settingsCard.addView(gameArguments);

        addFieldLabel(settingsCard, "Environment tambahan (KEY=VALUE)");
        environmentOverrides = new EditText(this);
        environmentOverrides.setTextSize(14);
        environmentOverrides.setTextColor(COLOR_TEXT);
        environmentOverrides.setHintTextColor(COLOR_MUTED);
        environmentOverrides.setMinLines(2);
        environmentOverrides.setMaxLines(4);
        environmentOverrides.setHint("CUSTOM_VARIABLE=value");
        environmentOverrides.setBackgroundTintList(
                android.content.res.ColorStateList.valueOf(COLOR_ACCENT));
        settingsCard.addView(environmentOverrides);

        addGap(settingsCard, 10);
        statusView = text("NEX siap.", 12, COLOR_MUTED, false);
        settingsCard.addView(statusView);

        restoreUserSettings();
        displayResolution.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                applyResolutionSelection(position);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) { }
        });
        updateLaunchControls();
        initializeNex();
    }


    private void updateContainerStatus() {
        if (containerManager == null || containerStatusView == null) return;
        ContainerManager.Profile profile = containerManager.getActive();
        String resolution = profile.width == 0 ? "AUTO" :
                profile.width + "×" + profile.height;
        containerStatusView.setText(profile.name + "  •  Box64 " + profile.box64Preset +
                " (" + profile.box64MaxCpu() + " core)  •  " + resolution +
                "\nWine prefix: " + profile.prefixPath);
        updateDriveMappingStatus();
    }

    private void updateDriveMappingStatus() {
        if (driveMappingStatusView == null || containerManager == null) return;
        ContainerManager.Profile profile = containerManager.getActive();
        if (profile.driveMappings.isEmpty()) {
            driveMappingStatusView.setText("Belum ada drive tambahan. Tambahkan folder sebagai D: sampai Z:.");
            return;
        }
        StringBuilder summary = new StringBuilder();
        for (ContainerManager.DriveMapping mapping : profile.driveMappings) {
            if (summary.length() > 0) summary.append('\n');
            summary.append(mapping.letter).append(":  ").append(mapping.label)
                    .append('\n').append(mapping.path);
        }
        driveMappingStatusView.setText(summary.toString());
    }

    private int resolutionPosition(ContainerManager.Profile profile) {
        if (profile.width == 1280 && profile.height == 720) return 1;
        if (profile.width == 1024 && profile.height == 768) return 2;
        if (profile.width == 960 && profile.height == 540) return 3;
        return 0;
    }

    private void syncResolutionSpinner() {
        if (displayResolution != null && containerManager != null) {
            displayResolution.setSelection(resolutionPosition(containerManager.getActive()));
        }
    }

    private void applyResolutionSelection(int position) {
        if (containerManager == null) return;
        int width;
        int height;
        switch (position) {
            case 1: width = 1280; height = 720; break;
            case 2: width = 1024; height = 768; break;
            case 3: width = 960; height = 540; break;
            default: width = 0; height = 0; break;
        }
        ContainerManager.Profile profile = containerManager.getActive();
        if (profile.width == width && profile.height == height) return;
        if (containerManager.updateSettings(profile.id, profile.name,
                profile.box64Preset, width, height)) {
            updateContainerStatus();
        }
    }

    private void showContainerPicker() {
        java.util.List<ContainerManager.Profile> profiles = containerManager.list();
        String[] names = new String[profiles.size()];
        int selected = 0;
        String activeId = containerManager.getActive().id;
        for (int i = 0; i < profiles.size(); i++) {
            names[i] = profiles.get(i).name;
            if (profiles.get(i).id.equals(activeId)) selected = i;
        }
        new AlertDialog.Builder(this)
                .setTitle("Pilih Container")
                .setSingleChoiceItems(names, selected, (dialog, which) -> {
                    containerManager.setActive(profiles.get(which).id);
                    updateContainerStatus();
                    syncResolutionSpinner();
                    dialog.dismiss();
                })
                .setNegativeButton("Tutup", null)
                .show();
    }

    private void showDriveMappingDialog() {
        ContainerManager.Profile profile = containerManager.getActive();
        int mappingCount = profile.driveMappings.size();
        String[] choices = new String[mappingCount + 1];
        for (int i = 0; i < mappingCount; i++) {
            ContainerManager.DriveMapping mapping = profile.driveMappings.get(i);
            choices[i] = mapping.letter + ":  " + mapping.label + "  ·  Hapus";
        }
        choices[mappingCount] = "+ Tambahkan folder sebagai drive";
        new AlertDialog.Builder(this)
                .setTitle("Drive Mapping · " + profile.name)
                .setItems(choices, (dialog, which) -> {
                    if (which == mappingCount) {
                        showAddDriveMappingDialog();
                        return;
                    }
                    if (which < 0 || which >= mappingCount) return;
                    String letter = profile.driveMappings.get(which).letter;
                    new AlertDialog.Builder(this)
                            .setTitle("Hapus drive " + letter + "?")
                            .setMessage("Folder tidak dihapus. Hanya tautan drive dari container ini yang dilepas.")
                            .setPositiveButton("Hapus Mapping", (confirm, selected) -> {
                                if (containerManager.removeDriveMapping(profile.id, letter)) {
                                    updateContainerStatus();
                                    setExecutionStatus("Mapping " + letter + ": dihapus dari " + profile.name + ".");
                                }
                            })
                            .setNegativeButton("Batal", null)
                            .show();
                })
                .setNegativeButton("Tutup", null)
                .show();
    }

    private void showAddDriveMappingDialog() {
        if (containerManager.getActive().driveMappings.size() >= 16) {
            setExecutionStatus("Container ini sudah mencapai batas 16 drive mapping.");
            return;
        }
        EditText letterInput = new EditText(this);
        letterInput.setSingleLine(true);
        letterInput.setHint("D");
        letterInput.setText("D");
        new AlertDialog.Builder(this)
                .setTitle("Pilih huruf drive")
                .setMessage("Gunakan D sampai Z. C: dicadangkan untuk drive Windows sistem.")
                .setView(letterInput)
                .setPositiveButton("Pilih Folder", (dialog, which) -> {
                    String letter = letterInput.getText().toString().trim().toUpperCase(Locale.ROOT);
                    if (!letter.matches("[D-Z]")) {
                        setExecutionStatus("Huruf drive tidak valid. Gunakan D sampai Z.");
                        return;
                    }
                    for (ContainerManager.DriveMapping mapping : containerManager.getActive().driveMappings) {
                        if (mapping.letter.equals(letter)) {
                            setExecutionStatus("Drive " + letter + ": sudah digunakan. Hapus mapping lama terlebih dahulu.");
                            return;
                        }
                    }
                    pendingDriveLetter = letter;
                    Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
                    picker.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION |
                            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                    try {
                        startActivityForResult(picker, REQUEST_DRIVE_FOLDER);
                    } catch (RuntimeException error) {
                        pendingDriveLetter = "";
                        setExecutionStatus("Pemilih folder tidak tersedia: " + error.getMessage());
                    }
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    private void showCreateContainerDialog() {
        EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setHint("Nama container");
        new AlertDialog.Builder(this)
                .setTitle("Buat Container Baru")
                .setMessage("Container baru mendapat Wine prefix terpisah. Runtime Pack tetap digunakan bersama.")
                .setView(name)
                .setPositiveButton("Buat", (dialog, which) -> {
                    ContainerManager.Profile created = containerManager.create(name.getText().toString());
                    if (created == null) {
                        setExecutionStatus("Container gagal dibuat: prefix tidak dapat disiapkan.");
                    } else {
                        updateContainerStatus();
                        syncResolutionSpinner();
                        setExecutionStatus("Container " + created.name + " dibuat. Prefix masih perlu diinisialisasi Wine pada peluncuran pertama.");
                    }
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    private void showEditContainerDialog() {
        ContainerManager.Profile profile = containerManager.getActive();
        LinearLayout form = verticalLayout();
        form.setPadding(dp(8), dp(4), dp(8), dp(4));

        EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setText(profile.name);
        name.setHint("Nama container");
        form.addView(name);

        addFieldLabel(form, "Preset Box64");
        Spinner cpuPreset = new Spinner(this);
        String[] cpuLabels = {
                "Stability · 2 core",
                "Balanced · 4 core",
                "Performance · 6 core"
        };
        cpuPreset.setAdapter(new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_dropdown_item, cpuLabels));
        cpuPreset.setSelection("STABILITY".equals(profile.box64Preset) ? 0 :
                ("PERFORMANCE".equals(profile.box64Preset) ? 2 : 1));
        form.addView(cpuPreset);

        addFieldLabel(form, "Resolusi container");
        Spinner resolution = new Spinner(this);
        resolution.setAdapter(new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_dropdown_item,
                new String[] {"Otomatis mengikuti layar", "1280 × 720",
                        "1024 × 768", "960 × 540"}));
        resolution.setSelection(resolutionPosition(profile));
        form.addView(resolution);

        new AlertDialog.Builder(this)
                .setTitle("Pengaturan " + profile.name)
                .setMessage("Preset CPU diterapkan lewat rcfile Box64 khusus container. Preset ini tidak mengubah frekuensi CPU perangkat.")
                .setView(form)
                .setPositiveButton("Simpan", (dialog, which) -> {
                    String preset = cpuPreset.getSelectedItemPosition() == 0
                            ? "STABILITY" :
                            (cpuPreset.getSelectedItemPosition() == 2
                                    ? "PERFORMANCE" : "BALANCED");
                    int selectedResolution = resolution.getSelectedItemPosition();
                    int width = selectedResolution == 1 ? 1280 :
                            (selectedResolution == 2 ? 1024 :
                                    (selectedResolution == 3 ? 960 : 0));
                    int height = selectedResolution == 1 ? 720 :
                            (selectedResolution == 2 ? 768 :
                                    (selectedResolution == 3 ? 540 : 0));
                    boolean saved = containerManager.updateSettings(
                            profile.id, name.getText().toString(), preset, width, height);
                    if (saved) {
                        updateContainerStatus();
                        syncResolutionSpinner();
                        setExecutionStatus("Pengaturan container disimpan. Berlaku pada sesi berikutnya.");
                    } else {
                        setExecutionStatus("Pengaturan container tidak valid atau gagal disimpan.");
                    }
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    private void removeActiveContainer() {
        ContainerManager.Profile active = containerManager.getActive();
        if (containerManager.list().size() <= 1) {
            setExecutionStatus("Minimal satu container harus dipertahankan.");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("Hapus " + active.name + "?")
                .setMessage("Profil akan dihapus dari daftar. File Wine prefix tidak dihapus agar data tetap aman.")
                .setPositiveButton("Hapus Profil", (dialog, which) -> {
                    if (containerManager.remove(active.id)) {
                        updateContainerStatus();
                        syncResolutionSpinner();
                        setExecutionStatus("Profil dihapus. Prefix lama tetap tersimpan.");
                    }
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    private String runtimeReadinessIssue() {
        if (prootPath == null || rootfsPath == null ||
                box64Path == null || winePath == null) {
            return "Path Runtime Pack belum dipulihkan.";
        }
        return RuntimePackManager.validateInstalledRuntime(
                new File(prootPath.getText().toString().trim()),
                new File(rootfsPath.getText().toString().trim()),
                new File(box64Path.getText().toString().trim()),
                new File(winePath.getText().toString().trim()));
    }

    private boolean isRuntimeInstalled() {
        return runtimeReadinessIssue() == null;
    }

    private void updateRuntimeInstalledView() {
        String problem = runtimeReadinessIssue();
        boolean installed = problem == null;
        runtimeInstalledView.setText(installed
                ? "RUNTIME SIAP  •  PRoot + glibc + Box64 + Wine"
                : "RUNTIME BELUM SIAP  •  " + problem);
        runtimeInstalledView.setTextColor(installed ? COLOR_ACCENT : COLOR_MUTED);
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

    private void chooseGameFolder() {
        if (android.os.Build.VERSION.SDK_INT >= 23 &&
                checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[] {android.Manifest.permission.READ_EXTERNAL_STORAGE},
                    REQUEST_STORAGE_PERMISSION);
            return;
        }
        openGameFolderPicker();
    }

    private void openGameFolderPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION |
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        startActivityForResult(intent, REQUEST_GAME_FOLDER);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_STORAGE_PERMISSION && grantResults.length > 0 &&
                grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            openGameFolderPicker();
        } else if (requestCode == REQUEST_STORAGE_PERMISSION) {
            gameLibraryStatus.setText("Izin penyimpanan diperlukan agar proses PRoot dapat membaca folder game.");
        }
    }

    private void scanGameFolder(Uri treeUri) {
        gameLibraryStatus.setText("Memindai folder...");
        addGameButton.setEnabled(false);
        runtimePackExecutor.execute(() -> {
            ArrayList<String> foundExecutables = new ArrayList<>();
            String rootPath = "";
            String failure = null;
            try {
                String rootDocumentId = DocumentsContract.getTreeDocumentId(treeUri);
                rootPath = primaryStoragePath(rootDocumentId);
                if (rootPath == null) {
                    throw new java.io.IOException(
                            "Pilih folder di penyimpanan internal utama perangkat.");
                }
                String canonicalRoot = new File(rootPath).getCanonicalPath();
                ArrayDeque<String> pending = new ArrayDeque<>();
                HashSet<String> visited = new HashSet<>();
                pending.add(rootDocumentId);
                int inspected = 0;
                while (!pending.isEmpty() && inspected < 20000 &&
                        visited.size() < 512 && foundExecutables.size() < 50) {
                    String parentId = pending.removeFirst();
                    if (!visited.add(parentId)) continue;
                    Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
                            treeUri, parentId);
                    String[] projection = new String[] {
                            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                            DocumentsContract.Document.COLUMN_MIME_TYPE
                    };
                    try (Cursor cursor = getContentResolver().query(
                            childrenUri, projection, null, null, null)) {
                        if (cursor == null) continue;
                        while (cursor.moveToNext() && inspected++ < 20000 &&
                                foundExecutables.size() < 50) {
                            String documentId = cursor.getString(0);
                            String name = cursor.getString(1);
                            String mime = cursor.getString(2);
                            if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                                if (visited.size() + pending.size() < 512) {
                                    pending.addLast(documentId);
                                }
                            } else if (name != null &&
                                    name.toLowerCase(Locale.ROOT).endsWith(".exe")) {
                                String path = primaryStoragePath(documentId);
                                if (path != null) {
                                    String canonicalExe = new File(path).getCanonicalPath();
                                    if (canonicalExe.startsWith(canonicalRoot + File.separator) &&
                                            !foundExecutables.contains(canonicalExe)) {
                                        foundExecutables.add(canonicalExe);
                                    }
                                }
                            }
                        }
                    }
                }
                if (foundExecutables.isEmpty()) {
                    failure = "Tidak ada file .exe yang ditemukan di folder ini.";
                }
            } catch (Exception error) {
                failure = error.getMessage() == null
                        ? "Folder tidak dapat dibaca." : error.getMessage();
            }
            final ArrayList<String> executables = foundExecutables;
            final String root = rootPath;
            final String error = failure;
            runOnUiThread(() -> {
                addGameButton.setEnabled(true);
                if (error != null) {
                    gameLibraryStatus.setText(error);
                    return;
                }
                String[] labels = new String[executables.size()];
                String absoluteRoot = new File(root).getAbsolutePath();
                for (int i = 0; i < executables.size(); i++) {
                    String path = executables.get(i);
                    labels[i] = new File(path).getName() + "  ·  " +
                            path.substring(absoluteRoot.length());
                }
                new AlertDialog.Builder(this)
                        .setTitle("Pilih file game")
                        .setItems(labels, (dialog, which) -> {
                            String exe = executables.get(which);
                            String name = new File(exe).getName()
                                    .replaceAll("(?i)\\.exe$", "");
                            addGameEntry(new GameEntry(name, exe, root));
                        })
                        .setNegativeButton("Batal", null)
                        .show();
            });
        });
    }

    private String primaryStoragePath(String documentId) {
        if (documentId == null || !documentId.startsWith("primary:")) return null;
        String relative = documentId.substring("primary:".length());
        File base = Environment.getExternalStorageDirectory();
        File target = new File(base, relative).getAbsoluteFile();
        try {
            String basePath = base.getCanonicalPath() + File.separator;
            String targetPath = target.getCanonicalPath();
            return targetPath.startsWith(basePath) ? targetPath : null;
        } catch (java.io.IOException error) {
            return null;
        }
    }

    private String createGamePrefixPath(String gameName) {
        String safe = gameName == null ? "game" :
                gameName.replaceAll("[^A-Za-z0-9._-]", "_");
        File prefix = new File(getFilesDir(), "prefixes/" + safe + "-win64");
        if (!prefix.exists() && !prefix.mkdirs()) return "";
        return prefix.isDirectory() ? prefix.getAbsolutePath() : "";
    }

    private void addGameEntry(GameEntry game) {
        for (GameEntry existing : gameEntries) {
            if (existing.executable.equals(game.executable)) {
                gameLibraryStatus.setText("Game ini sudah ada di library.");
                return;
            }
        }
        gameEntries.add(game);
        saveGameLibrary();
        renderGameLibrary();
    }

    private void removeGameEntry(int index) {
        if (index < 0 || index >= gameEntries.size()) return;
        gameEntries.remove(index);
        saveGameLibrary();
        renderGameLibrary();
    }

    private void saveGameLibrary() {
        JSONArray values = new JSONArray();
        for (GameEntry game : gameEntries) {
            JSONObject item = new JSONObject();
            try {
                item.put("name", game.name);
                item.put("executable", game.executable);
                item.put("root", game.root);
                item.put("box64_preset", game.box64Preset);
                item.put("resolution", game.resolution);
                item.put("arguments", game.arguments);
                item.put("environment", game.environment);
                values.put(item);
            } catch (org.json.JSONException ignored) {
                // Keep other valid library entries if one record cannot be serialized.
            }
        }
        getSharedPreferences("nex_game_library", MODE_PRIVATE).edit()
                .putString("games_json", values.toString()).apply();
    }

    private void restoreGameLibrary() {
        SharedPreferences prefs = getSharedPreferences("nex_game_library", MODE_PRIVATE);
        String saved = prefs.getString("games_json", "");
        if (!saved.isEmpty()) {
            try {
                JSONArray values = new JSONArray(saved);
                for (int i = 0; i < values.length(); i++) {
                    JSONObject item = values.getJSONObject(i);
                    String exe = item.optString("executable", "");
                    String root = item.optString("root", "");
                    String name = item.optString("name", "");
                    if (!exe.isEmpty() && new File(exe).isFile() &&
                            !root.isEmpty() && new File(root).isDirectory()) {
                        gameEntries.add(new GameEntry(
                                name, exe, root,
                                item.optString("box64_preset", "INHERIT"),
                                item.optString("resolution", "INHERIT"),
                                item.optString("arguments", ""),
                                item.optString("environment", "")));
                    }
                }
            } catch (org.json.JSONException ignored) {
                gameEntries.clear();
            }
        } else {
            // Migrate the older single-game library without losing its entry.
            String exe = prefs.getString("exe", "");
            String root = prefs.getString("root", "");
            String name = prefs.getString("name", "");
            if (!exe.isEmpty() && new File(exe).isFile() &&
                    !root.isEmpty() && new File(root).isDirectory()) {
                gameEntries.add(new GameEntry(name, exe, root));
                saveGameLibrary();
            }
        }
        renderGameLibrary();
    }

    private void renderGameLibrary() {
        gameListContainer.removeAllViews();
        gameLibraryStatus.setText(gameEntries.isEmpty()
                ? "Belum ada game. Tambahkan folder game Windows."
                : gameEntries.size() + " game tersimpan");
        for (int i = 0; i < gameEntries.size(); i++) {
            final int index = i;
            GameEntry game = gameEntries.get(i);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(10), dp(8), dp(10));
            row.setBackground(roundedBackground(COLOR_CARD_ALT, COLOR_BORDER, 14));

            LinearLayout details = verticalLayout();
            details.addView(text(game.name, 15, COLOR_TEXT, true));
            String relative = game.executable.startsWith(game.root)
                    ? game.executable.substring(game.root.length())
                    : new File(game.executable).getName();
            TextView subtitle = text(relative, 11, COLOR_MUTED, false);
            subtitle.setSingleLine(true);
            subtitle.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            details.addView(subtitle);
            row.addView(details, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            Button settings = button("SET", false);
            LinearLayout.LayoutParams settingsParams = new LinearLayout.LayoutParams(dp(48), dp(42));
            settingsParams.leftMargin = dp(4);
            row.addView(settings, settingsParams);
            settings.setOnClickListener(view -> showGameSettingsDialog(game));

            Button desktop = button("Desk", false);
            LinearLayout.LayoutParams desktopParams = new LinearLayout.LayoutParams(dp(58), dp(42));
            desktopParams.leftMargin = dp(4);
            row.addView(desktop, desktopParams);
            desktop.setOnClickListener(view -> launchLibraryGame(game, false));

            Button play = button("PLAY", true);
            LinearLayout.LayoutParams playParams = new LinearLayout.LayoutParams(dp(58), dp(42));
            playParams.leftMargin = dp(4);
            row.addView(play, playParams);
            play.setOnClickListener(view -> launchLibraryGame(game, true));

            Button remove = button("×", false);
            LinearLayout.LayoutParams removeParams = new LinearLayout.LayoutParams(dp(38), dp(42));
            removeParams.leftMargin = dp(4);
            row.addView(remove, removeParams);
            remove.setOnClickListener(view -> removeGameEntry(index));

            LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowParams.bottomMargin = dp(8);
            gameListContainer.addView(row, rowParams);
        }
    }

    private void showGameSettingsDialog(GameEntry game) {
        String[] box64Labels = {
                "Ikuti Container", "Stability · 2 core",
                "Balanced · 4 core", "Performance · 6 core"
        };
        String[] box64Values = {"INHERIT", "STABILITY", "BALANCED", "PERFORMANCE"};
        String[] resolutionLabels = {
                "Ikuti Container", "Auto", "1280 × 720", "1024 × 768", "960 × 540"
        };
        String[] resolutionValues = {
                "INHERIT", "AUTO", "1280x720", "1024x768", "960x540"
        };

        LinearLayout form = verticalLayout();
        form.setPadding(dp(16), dp(8), dp(16), dp(8));
        form.addView(text("Box64 untuk game ini", 13, COLOR_TEXT, true));
        addGap(form, 4);
        Spinner box64 = new Spinner(this);
        ArrayAdapter<String> box64Adapter = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_item, box64Labels);
        box64Adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        box64.setAdapter(box64Adapter);
        box64.setSelection(indexOf(box64Values, game.box64Preset));
        form.addView(box64);
        addGap(form, 12);

        form.addView(text("Resolusi desktop", 13, COLOR_TEXT, true));
        addGap(form, 4);
        Spinner resolution = new Spinner(this);
        ArrayAdapter<String> resolutionAdapter = new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_item, resolutionLabels);
        resolutionAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        resolution.setAdapter(resolutionAdapter);
        resolution.setSelection(indexOf(resolutionValues, game.resolution));
        form.addView(resolution);
        addGap(form, 12);

        form.addView(text("Argumen game · satu argumen per baris", 13, COLOR_TEXT, true));
        EditText arguments = new EditText(this);
        arguments.setText(game.arguments);
        arguments.setHint("Kosong = ikuti argumen umum");
        arguments.setTextColor(COLOR_TEXT);
        arguments.setHintTextColor(COLOR_MUTED);
        arguments.setSingleLine(false);
        arguments.setMinLines(2);
        arguments.setGravity(android.view.Gravity.TOP | android.view.Gravity.START);
        arguments.setInputType(android.text.InputType.TYPE_CLASS_TEXT |
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        form.addView(arguments, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        addGap(form, 12);

        form.addView(text("Environment khusus · KEY=VALUE per baris", 13, COLOR_TEXT, true));
        EditText environment = new EditText(this);
        environment.setText(game.environment);
        environment.setHint("Contoh: DXVK_ASYNC=1\nKosong = ikuti environment umum");
        environment.setTextColor(COLOR_TEXT);
        environment.setHintTextColor(COLOR_MUTED);
        environment.setSingleLine(false);
        environment.setMinLines(3);
        environment.setGravity(android.view.Gravity.TOP | android.view.Gravity.START);
        environment.setInputType(android.text.InputType.TYPE_CLASS_TEXT |
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE |
                android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        form.addView(environment, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView scroller = new ScrollView(this);
        scroller.setFillViewport(true);
        scroller.addView(form);
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Pengaturan Game · " + game.name)
                .setView(scroller)
                .setPositiveButton("Simpan", null)
                .setNeutralButton("Reset ke Container", null)
                .setNegativeButton("Batal", null)
                .create();
        dialog.setOnShowListener(ignored -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
                String gameEnvironment = environment.getText().toString();
                if (!isValidGameEnvironmentText(gameEnvironment)) {
                    setExecutionStatus("Environment game tidak valid. Gunakan KEY=VALUE, tanpa key duplikat atau variabel sistem NEX.");
                    return;
                }
                saveGameSettings(game, box64Values[box64.getSelectedItemPosition()],
                        resolutionValues[resolution.getSelectedItemPosition()],
                        arguments.getText().toString(), gameEnvironment);
                dialog.dismiss();
            });
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> {
                saveGameSettings(game, "INHERIT", "INHERIT", "", "");
                dialog.dismiss();
            });
        });
        dialog.show();
    }

    private int indexOf(String[] values, String selected) {
        for (int index = 0; index < values.length; index++) {
            if (values[index].equals(selected)) return index;
        }
        return 0;
    }

    private void saveGameSettings(GameEntry original, String box64Preset,
                                  String resolution, String arguments, String environment) {
        for (int index = 0; index < gameEntries.size(); index++) {
            GameEntry current = gameEntries.get(index);
            if (current == original || current.executable.equals(original.executable)) {
                gameEntries.set(index, new GameEntry(
                        current.name, current.executable, current.root,
                        box64Preset, resolution, arguments, environment));
                saveGameLibrary();
                renderGameLibrary();
                setExecutionStatus("Pengaturan " + current.name + " tersimpan dan hanya berlaku untuk shortcut game ini.");
                return;
            }
        }
        setExecutionStatus("Shortcut game tidak ditemukan; pengaturan tidak disimpan.");
    }

    private boolean isValidGameEnvironmentText(String source) {
        HashSet<String> names = new HashSet<>();
        for (String line : parseLines(source)) {
            int separator = line.indexOf('=');
            if (separator <= 0) return false;
            String name = line.substring(0, separator).trim();
            if (!name.matches("[A-Za-z_][A-Za-z0-9_]*") ||
                    name.startsWith("LD_") ||
                    name.equals("WINEPREFIX") || name.equals("WINEARCH") ||
                    name.equals("WINEDEBUG") || name.equals("HOME") ||
                    name.equals("TMPDIR") || name.equals("PROOT_TMP_DIR") ||
                    name.equals("BOX64_NOBANNER") ||
                    name.equals("BOX64_LD_LIBRARY_PATH") || name.equals("BOX64_PATH") ||
                    name.equals("BOX64_RCFILE") || name.equals("DISPLAY") ||
                    !names.add(name)) {
                return false;
            }
        }
        return true;
    }

    private String[][] parseEnvironmentForGame(GameEntry game) {
        String[][] base = parseEnvironment();
        if (base == null || game == null || game.environment.trim().isEmpty()) return base;
        if (!isValidGameEnvironmentText(game.environment)) {
            setExecutionStatus("Environment khusus " + game.name + " tidak valid.");
            return null;
        }
        ArrayList<String> names = new ArrayList<>();
        ArrayList<String> values = new ArrayList<>();
        for (int index = 0; index < base[0].length; index++) {
            names.add(base[0][index]);
            values.add(base[1][index]);
        }
        for (String line : parseLines(game.environment)) {
            int separator = line.indexOf('=');
            String name = line.substring(0, separator).trim();
            String value = line.substring(separator + 1);
            int existing = names.indexOf(name);
            if (existing >= 0) {
                values.set(existing, value);
            } else {
                names.add(name);
                values.add(value);
            }
        }
        return new String[][] {names.toArray(new String[0]), values.toArray(new String[0])};
    }

    private int box64MaxCpuForGame(ContainerManager.Profile profile, GameEntry game) {
        if (game == null || "INHERIT".equals(game.box64Preset)) return profile.box64MaxCpu();
        switch (game.box64Preset) {
            case "STABILITY": return 2;
            case "PERFORMANCE": return 6;
            case "BALANCED":
            default: return 4;
        }
    }

    private int[] displaySizeForGame(ContainerManager.Profile profile, GameEntry game) {
        if (game == null || "INHERIT".equals(game.resolution)) {
            return new int[] {profile.width, profile.height};
        }
        switch (game.resolution) {
            case "AUTO": return new int[] {0, 0};
            case "1280x720": return new int[] {1280, 720};
            case "1024x768": return new int[] {1024, 768};
            case "960x540": return new int[] {960, 540};
            default: return new int[] {profile.width, profile.height};
        }
    }

    private void launchLibraryGame(GameEntry game, boolean startGame) {
        if (!isRuntimeInstalled()) {
            setExecutionStatus("Runtime Pack belum siap. Pasang Runtime Pack terlebih dahulu.");
            return;
        }
        ContainerManager.Profile profile = containerManager.getActive();
        String prefix = profile.prefixPath;
        File prefixDirectory = new File(prefix);
        if (!prefixDirectory.isDirectory() && !prefixDirectory.mkdirs()) {
            setExecutionStatus("Tidak bisa menyiapkan Wine prefix container aktif.");
            return;
        }
        prefixPath.setText(prefix);
        gamePath.setText(startGame ? game.executable : "");
        workingDirectory.setText(game.root);
        setExecutionStatus(startGame ? "Menyiapkan game..." : "Membuka desktop pada folder game...");
        launchSession(startGame, game);
    }

    private void launchDesktop() {
        if (!isRuntimeInstalled()) {
            setExecutionStatus("Runtime Pack belum siap. Pasang Runtime Pack terlebih dahulu.");
            return;
        }
        ContainerManager.Profile profile = containerManager.getActive();
        String prefix = profile.prefixPath;
        File prefixDirectory = new File(prefix);
        if (!prefixDirectory.isDirectory() && !prefixDirectory.mkdirs()) {
            setExecutionStatus("Tidak bisa menyiapkan Wine prefix container aktif.");
            return;
        }
        prefixPath.setText(prefix);
        gamePath.setText("");
        workingDirectory.setText(Environment.getExternalStorageDirectory().getAbsolutePath());
        setExecutionStatus("Membuka desktop Windows...");
        launchSession(false);
    }

    private void chooseRuntimePack() {
        if (runtimePackInProgress) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQUEST_RUNTIME_PACK);
        } catch (RuntimeException error) {
            packStatusView.setText("Pemilih ZIP tidak tersedia.");
        }
    }

    private String displayName(Uri uri) {
        try (Cursor cursor = getContentResolver().query(
                uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (index >= 0) return cursor.getString(index);
            }
        } catch (Exception ignored) {
            // Fall back to the last URI segment for providers without display-name support.
        }
        String segment = uri.getLastPathSegment();
        return segment == null ? "selected file" : segment;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            if (requestCode == REQUEST_DRIVE_FOLDER) pendingDriveLetter = "";
            return;
        }

        Uri selected = data.getData();
        if (requestCode == REQUEST_RUNTIME_PACK) {
            selectedRuntimePackUri = selected;
            selectedRuntimePackName = displayName(selected);
            packFileView.setText("ZIP: " + selectedRuntimePackName);
            updatePackSelectionState();
        } else if (requestCode == REQUEST_GAME_FOLDER) {
            try {
                getContentResolver().takePersistableUriPermission(selected,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION);
                scanGameFolder(selected);
            } catch (SecurityException error) {
                gameLibraryStatus.setText("Izin membaca folder tidak berhasil disimpan.");
            }
        } else if (requestCode == REQUEST_DRIVE_FOLDER) {
            String requestedLetter = pendingDriveLetter;
            pendingDriveLetter = "";
            try {
                getContentResolver().takePersistableUriPermission(selected,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION);
                String documentId = DocumentsContract.getTreeDocumentId(selected);
                String hostPath = primaryStoragePath(documentId);
                if (hostPath == null) {
                    setExecutionStatus("Drive Mapping saat ini mendukung folder pada penyimpanan internal utama. Folder provider/cloud/USB belum didukung.");
                    return;
                }
                File folder = new File(hostPath).getCanonicalFile();
                if (!folder.isDirectory() || !folder.canRead() || !folder.canExecute()) {
                    setExecutionStatus("Folder tidak dapat dibaca PRoot. Pilih folder lokal yang bisa diakses aplikasi.");
                    return;
                }
                ContainerManager.Profile active = containerManager.getActive();
                if (containerManager.addDriveMapping(active.id, requestedLetter,
                        folder.getAbsolutePath())) {
                    updateContainerStatus();
                    setExecutionStatus("Folder berhasil dipetakan sebagai " + requestedLetter + ": pada " + active.name + ".");
                } else {
                    setExecutionStatus("Mapping gagal. Pastikan huruf drive belum dipakai dan jumlah mapping belum mencapai 16.");
                }
            } catch (Exception error) {
                setExecutionStatus("Drive Mapping gagal: " +
                        (error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage()));
            }
        }
    }

    private void updatePackSelectionState() {
        boolean ready = selectedRuntimePackUri != null;
        installRuntimeButton.setEnabled(ready && !runtimePackInProgress);
        packStatusView.setText(ready
                ? "ZIP siap. Tekan Pasang Runtime Pack."
                : "Pilih ZIP artefak NEX dari GitHub Actions.");
    }

    private void installRuntimePack() {
        if (processHandle != 0L) {
            packStatusView.setText("Hentikan proses game sebelum mengganti runtime.");
            return;
        }
        if (runtimePackInProgress || selectedRuntimePackUri == null) return;

        final Uri source = selectedRuntimePackUri;
        runtimePackInProgress = true;
        runtimePackCancelRequested = false;
        setPackInstalling(true);
        packStatusView.setText("Menyiapkan pemasangan...");

        runtimePackExecutor.execute(() -> {
            try {
                RuntimePackManager.InstalledPack pack = RuntimePackManager.installArtifactZip(
                        getApplicationContext(), source,
                        new RuntimePackManager.InstallProgressListener() {
                            @Override
                            public void onProgress(String stage, long completedBytes, long totalBytes) {
                                runOnUiThread(() -> {
                                    if (isFinishing() || !runtimePackInProgress) return;
                                    if (totalBytes > 0L) {
                                        int percent = (int) Math.min(100L,
                                                (completedBytes * 100L) / totalBytes);
                                        packProgressBar.setIndeterminate(false);
                                        packProgressBar.setProgress(percent);
                                        packStatusView.setText(stage + "  •  " + percent + "%");
                                    } else {
                                        packProgressBar.setIndeterminate(true);
                                        packStatusView.setText(stage + "  •  " +
                                                formatMegabytes(completedBytes));
                                    }
                                });
                            }

                            @Override
                            public boolean isCancelled() {
                                return runtimePackCancelRequested ||
                                        Thread.currentThread().isInterrupted();
                            }
                        });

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
                    updateRuntimeInstalledView();
                    packStatusView.setText("Runtime Pack " + pack.version +
                            " berhasil dipasang. " + pack.fileCount + " objek diverifikasi.");
                    updateLaunchControls();
                });
            } catch (InterruptedIOException error) {
                runOnUiThread(() -> {
                    if (!isFinishing()) packStatusView.setText("Pemasangan dibatalkan.");
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (!isFinishing()) {
                        packStatusView.setText("Pemasangan gagal: " + error.getMessage());
                    }
                });
            } finally {
                runtimePackInProgress = false;
                runtimePackCancelRequested = false;
                runOnUiThread(() -> {
                    if (isFinishing()) return;
                    setPackInstalling(false);
                    updateLaunchControls();
                });
            }
        });
    }

    private String formatMegabytes(long bytes) {
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    private void setPackInstalling(boolean installing) {
        choosePackButton.setEnabled(!installing);
        installRuntimeButton.setEnabled(!installing && selectedRuntimePackUri != null);
        cancelPackButton.setVisibility(installing ? View.VISIBLE : View.GONE);
        cancelPackButton.setEnabled(installing);
        packProgressBar.setVisibility(installing ? View.VISIBLE : View.GONE);
        packProgressBar.setIndeterminate(installing);
        if (!installing) packProgressBar.setProgress(0);
        updateLaunchControls();
    }

    private void initializeNex() {
        try {
            runtimeHandle = NexBridge.createRuntime();
            if (runtimeHandle == 0L) {
                statusView.setText("NEX native runtime gagal dibuat.");
                return;
            }

            boolean initialized = NexBridge.initializeRuntime(
                    runtimeHandle, 1, 2, true, true);
            if (!initialized) {
                statusView.setText("Inisialisasi NEX gagal.");
                return;
            }

            boolean started = NexBridge.startRuntime(runtimeHandle);
            statusView.setText(
                    "NEX runtime: " + (started ? "siap" : "tidak aktif") + "\n" +
                    "Vulkan: " + NexBridge.graphicsSummary()
            );
        } catch (UnsatisfiedLinkError error) {
            statusView.setText("Library native NEX tidak bisa dimuat: " + error.getMessage());
        } catch (RuntimeException error) {
            statusView.setText("Kesalahan NEX: " + error.getMessage());
        }
    }

    private void restoreUserSettings() {
        syncResolutionSpinner();
        SharedPreferences prefs = getSharedPreferences(PREFS_SETTINGS, MODE_PRIVATE);
        gameArguments.setText(prefs.getString("game_arguments", ""));
        environmentOverrides.setText(prefs.getString("environment_overrides", ""));
    }

    private void persistUserSettings() {
        if (gameArguments == null || environmentOverrides == null) return;
        getSharedPreferences(PREFS_SETTINGS, MODE_PRIVATE).edit()
                .putString("game_arguments", gameArguments.getText().toString())
                .putString("environment_overrides", environmentOverrides.getText().toString())
                .apply();
    }

    private int[] selectedDisplaySize() {
        ContainerManager.Profile profile = containerManager.getActive();
        return new int[] {profile.width, profile.height};
    }

    private String[] parseLines(EditText field) {
        return parseLines(field.getText().toString());
    }

    private String[] parseLines(String value) {
        if (value == null || value.trim().isEmpty()) return new String[0];
        String[] lines = value.split("\\r?\\n");
        ArrayList<String> values = new ArrayList<>();
        for (String line : lines) {
            String entry = line.trim();
            if (!entry.isEmpty()) values.add(entry);
        }
        return values.toArray(new String[0]);
    }

    private String[][] parseEnvironment() {
        ArrayList<String> names = new ArrayList<>();
        ArrayList<String> values = new ArrayList<>();
        for (String line : parseLines(environmentOverrides)) {
            int separator = line.indexOf('=');
            if (separator <= 0) {
                statusView.setText("Environment tidak valid: " + line);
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

    private void setExecutionStatus(String message) {
        if (statusView != null) statusView.setText(message);
        if (launchStatusView != null) launchStatusView.setText(message);
    }

    private void launchGame() {
        launchSession(true);
    }

    private void launchSession(boolean startGame) {
        launchSession(startGame, null);
    }

    private void launchSession(boolean startGame, GameEntry game) {
        if (runtimePackInProgress) {
            setExecutionStatus("Pemasangan Runtime Pack masih berlangsung.");
            return;
        }
        String prefix = prefixPath.getText().toString().trim();
        String executable = game != null && startGame
                ? game.executable : gamePath.getText().toString().trim();
        String workdir = game != null ? game.root : workingDirectory.getText().toString().trim();
        String runtimeProblem = runtimeReadinessIssue();
        if (runtimeProblem != null) {
            setExecutionStatus("Runtime Pack belum siap: " + runtimeProblem);
            return;
        }
        if (prefix.isEmpty() || workdir.isEmpty() ||
                (startGame && executable.isEmpty())) {
            setExecutionStatus(startGame
                    ? "File game atau folder kerja belum dipilih."
                    : "Folder kerja desktop belum dipilih.");
            return;
        }
        File prefixDirectory = new File(prefix);
        if (!prefixDirectory.exists() && !prefixDirectory.mkdirs()) {
            setExecutionStatus("Tidak bisa membuat folder Wine prefix.");
            return;
        }
        String box64Guest = guestPathFromRootfs(
                rootfsPath.getText().toString().trim(),
                box64Path.getText().toString().trim());
        String wineGuest = guestPathFromRootfs(
                rootfsPath.getText().toString().trim(),
                winePath.getText().toString().trim());
        if (box64Guest == null || wineGuest == null) {
            setExecutionStatus("Path Box64/Wine tidak cocok dengan Runtime Pack.");
            return;
        }
        String[][] environment = parseEnvironmentForGame(game);
        if (environment == null) return;

        ContainerManager.Profile activeProfile = containerManager.getActive();
        String[] driveHostPaths = new String[activeProfile.driveMappings.size()];
        String[] driveLetters = new String[activeProfile.driveMappings.size()];
        for (int index = 0; index < activeProfile.driveMappings.size(); index++) {
            ContainerManager.DriveMapping mapping = activeProfile.driveMappings.get(index);
            File mappedFolder = new File(mapping.path);
            if (!mappedFolder.isDirectory() || !mappedFolder.canRead() || !mappedFolder.canExecute()) {
                setExecutionStatus("Folder mapping " + mapping.letter + ": tidak tersedia atau izinnya telah dicabut.");
                return;
            }
            driveHostPaths[index] = mapping.path;
            driveLetters[index] = mapping.letter;
        }
        Intent intent = new Intent(this, NexDesktopActivity.class);
        intent.putExtra(NexDesktopActivity.EXTRA_BOX64_MAXCPU,
                box64MaxCpuForGame(activeProfile, game));
        intent.putExtra(NexDesktopActivity.EXTRA_PROOT, prootPath.getText().toString().trim());
        intent.putExtra(NexDesktopActivity.EXTRA_ROOTFS, rootfsPath.getText().toString().trim());
        intent.putExtra(NexDesktopActivity.EXTRA_BOX64, box64Guest);
        intent.putExtra(NexDesktopActivity.EXTRA_WINE, wineGuest);
        intent.putExtra(NexDesktopActivity.EXTRA_PREFIX, prefix);
        intent.putExtra(NexDesktopActivity.EXTRA_EXECUTABLE, executable);
        intent.putExtra(NexDesktopActivity.EXTRA_START_GAME, startGame);
        int[] displaySize = displaySizeForGame(activeProfile, game);
        intent.putExtra(NexDesktopActivity.EXTRA_DISPLAY_WIDTH, displaySize[0]);
        intent.putExtra(NexDesktopActivity.EXTRA_DISPLAY_HEIGHT, displaySize[1]);
        intent.putExtra(NexDesktopActivity.EXTRA_WORKDIR, workdir);
        String[] selectedArguments = game != null && !game.arguments.trim().isEmpty()
                ? parseLines(game.arguments) : parseLines(gameArguments);
        intent.putExtra(NexDesktopActivity.EXTRA_ARGUMENTS, selectedArguments);
        intent.putExtra(NexDesktopActivity.EXTRA_ENV_NAMES, environment[0]);
        intent.putExtra(NexDesktopActivity.EXTRA_ENV_VALUES, environment[1]);
        intent.putExtra(NexDesktopActivity.EXTRA_DRIVE_HOST_PATHS, driveHostPaths);
        intent.putExtra(NexDesktopActivity.EXTRA_DRIVE_LETTERS, driveLetters);
        intent.putExtra(NexDesktopActivity.EXTRA_PREFIX_ARCH, 1);
        persistUserSettings();
        setExecutionStatus(startGame
                ? "Menyiapkan desktop dan game..."
                : "Membuka desktop saja...");
        try {
            startActivity(intent);
        } catch (RuntimeException error) {
            setExecutionStatus("Tidak bisa membuka Desktop NEX: " + error.getMessage());
        }
    }

    private String launchErrorName(int code) {
        switch (code) {
            case 1: return "jalur file tidak valid";
            case 2: return "PRoot tidak dapat dieksekusi";
            case 3: return "rootfs tidak ditemukan";
            case 4: return "Box64 tidak ditemukan";
            case 5: return "Wine tidak ditemukan";
            case 6: return "Wine prefix tidak ditemukan";
            case 7: return "file EXE tidak ditemukan";
            case 8: return "folder kerja game tidak ditemukan";
            case 9: return "environment peluncuran tidak valid";
            case 10: return "proses PRoot gagal dibuat";
            case 11: return "direktori sementara PRoot tidak dapat dibuat/ditulis";
            case 12: return "loader ARM64 glibc di dalam rootfs tidak ditemukan";
            default: return "kesalahan peluncuran tidak dikenal";
        }
    }

    private String guestPathFromRootfs(String rootfs, String hostFile) {
        try {
            String canonicalRoot = new File(rootfs).getCanonicalPath();
            String canonicalFile = new File(hostFile).getCanonicalPath();
            String prefix = canonicalRoot + File.separator;
            if (!canonicalFile.startsWith(prefix)) return null;
            return "/" + canonicalFile.substring(prefix.length())
                    .replace(File.separatorChar, '/');
        } catch (java.io.IOException error) {
            return null;
        }
    }

    private void updateLaunchControls() {
        boolean runtimeReady = runtimeReadinessIssue() == null;
        if (launchButton != null) {
            launchButton.setEnabled(runtimeReady && processHandle == 0L &&
                    !runtimePackInProgress);
        }
        if (desktopButton != null) {
            desktopButton.setEnabled(runtimeReady && processHandle == 0L &&
                    !runtimePackInProgress);
        }
        if (pollButton != null) pollButton.setEnabled(processHandle != 0L);
        if (stopButton != null) stopButton.setEnabled(processHandle != 0L);
    }

    private void checkProcess() {
        if (processHandle == 0L) {
            mainHandler.removeCallbacks(processPollRunnable);
            setExecutionStatus("Tidak ada proses game yang berjalan.");
            return;
        }

        NexBridge.ProcessStatus result = NexBridge.pollProcess(processHandle);
        if (result.running()) {
            setExecutionStatus("PRoot aktif. Proses Wine/game masih berjalan.");
            mainHandler.removeCallbacks(processPollRunnable);
            mainHandler.postDelayed(processPollRunnable, 1500L);
        } else if (result.completed()) {
            mainHandler.removeCallbacks(processPollRunnable);
            setExecutionStatus("Proses berhenti. Exit code: " + result.exitCode +
                    " • Signal: " + result.terminationSignal +
                    ". Periksa kompatibilitas game bila tidak muncul.");
            releaseProcessHandle();
            updateLaunchControls();
        } else {
            setExecutionStatus("Pemeriksaan proses gagal. errno: " + result.systemError);
            mainHandler.removeCallbacks(processPollRunnable);
        }
    }

    private void stopProcess() {
        if (processHandle == 0L) {
            setExecutionStatus("Tidak ada proses game yang berjalan.");
            return;
        }

        mainHandler.removeCallbacks(processPollRunnable);
        boolean requested = NexBridge.terminateProcess(processHandle);
        NexBridge.ProcessStatus result = NexBridge.waitForProcess(processHandle, 1000L);
        if (result.completed()) {
            setExecutionStatus("Proses dihentikan. Exit code: " + result.exitCode +
                    " • Signal: " + result.terminationSignal);
            releaseProcessHandle();
            updateLaunchControls();
        } else {
            setExecutionStatus("Permintaan berhenti: " + requested +
                    ". Status akan diperiksa kembali.");
        }
    }

    private void releaseProcessHandle() {
        mainHandler.removeCallbacks(processPollRunnable);
        if (processHandle != 0L) {
            NexBridge.destroyProcess(processHandle);
            processHandle = 0L;
        }
        updateLaunchControls();
    }

    @Override
    protected void onPause() {
        persistUserSettings();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacks(processPollRunnable);
        runtimePackCancelRequested = true;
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
