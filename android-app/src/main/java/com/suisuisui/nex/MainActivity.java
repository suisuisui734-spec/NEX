package com.suisuisui.nex;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.provider.DocumentsContract;
import android.os.Environment;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int REQUEST_RUNTIME_PACK = 4102;
    private static final int REQUEST_RUNTIME_CHECKSUM = 4103;
    private static final int REQUEST_GAME_FOLDER = 4104;
    private static final int REQUEST_STORAGE_PERMISSION = 4105;
    private static final String PREFS_RUNTIME = "nex_runtime_pack";

    private static final int COLOR_BACKGROUND = Color.rgb(10, 15, 21);
    private static final int COLOR_CARD = Color.rgb(20, 28, 38);
    private static final int COLOR_CARD_ALT = Color.rgb(25, 35, 46);
    private static final int COLOR_TEXT = Color.rgb(239, 244, 249);
    private static final int COLOR_MUTED = Color.rgb(153, 167, 181);
    private static final int COLOR_ACCENT = Color.rgb(40, 190, 160);
    private static final int COLOR_BORDER = Color.rgb(43, 57, 70);

    private long runtimeHandle = 0L;
    private long processHandle = 0L;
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

    private Uri selectedRuntimePackUri;
    private String selectedRuntimePackName = "";
    private String selectedRuntimeDigest = "";

    private TextView runtimeInstalledView;
    private TextView gameLibraryStatus;
    private Button addGameButton;
    private Button playLibraryGameButton;
    private String selectedGameExe = "";
    private String selectedGameRoot = "";
    private String selectedGameName = "";
    private TextView packFileView;
    private TextView checksumFileView;
    private TextView packStatusView;
    private TextView statusView;

    private Button choosePackButton;
    private Button chooseChecksumButton;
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
        TextView subtitle = text("Windows runtime  •  Android ARM64", 14, COLOR_MUTED, false);
        content.addView(subtitle);
        addGap(content, 20);

        LinearLayout runtimeCard = card(content);
        runtimeCard.addView(text("RUNTIME PACK", 11, COLOR_ACCENT, true));
        addGap(runtimeCard, 5);
        runtimeCard.addView(text("Pasang Wine 11 + Box64", 20, COLOR_TEXT, true));
        addGap(runtimeCard, 5);
        runtimeCard.addView(text(
                "Pilih dua file dari ZIP artefak Runtime Pack yang sudah diekstrak.",
                13, COLOR_MUTED, false));
        addGap(runtimeCard, 14);

        runtimeInstalledView = text("RUNTIME BELUM DIPASANG", 12, COLOR_MUTED, true);
        runtimeCard.addView(runtimeInstalledView);
        addGap(runtimeCard, 12);

        LinearLayout fileRow = new LinearLayout(this);
        fileRow.setOrientation(LinearLayout.HORIZONTAL);
        runtimeCard.addView(fileRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        choosePackButton = button("Pilih .nexpak", false);
        LinearLayout.LayoutParams leftParams = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        leftParams.rightMargin = dp(5);
        fileRow.addView(choosePackButton, leftParams);

        chooseChecksumButton = button("Pilih .sha256", false);
        LinearLayout.LayoutParams rightParams = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        rightParams.leftMargin = dp(5);
        fileRow.addView(chooseChecksumButton, rightParams);

        addGap(runtimeCard, 10);
        packFileView = text("Paket: belum dipilih", 12, COLOR_MUTED, false);
        runtimeCard.addView(packFileView);
        addGap(runtimeCard, 5);
        checksumFileView = text("Checksum: belum dipilih", 12, COLOR_MUTED, false);
        runtimeCard.addView(checksumFileView);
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
                "Unduh ZIP artefak dari GitHub Actions, ekstrak, lalu pilih kedua file di atas.",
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
        chooseChecksumButton.setOnClickListener(view -> chooseRuntimeChecksum());
        installRuntimeButton.setOnClickListener(view -> installRuntimePack());

        // Runtime paths are internal installation details, not fields users need to fill in.
        prootPath = hiddenPathField();
        rootfsPath = hiddenPathField();
        box64Path = hiddenPathField();
        winePath = hiddenPathField();
        restoreInstalledRuntimePaths();
        updateRuntimeInstalledView();

        LinearLayout libraryCard = card(content);
        libraryCard.addView(text("GAME LIBRARY", 11, COLOR_ACCENT, true));
        addGap(libraryCard, 5);
        libraryCard.addView(text("Game Windows", 21, COLOR_TEXT, true));
        addGap(libraryCard, 8);
        gameLibraryStatus = text("Belum ada game. Tambahkan folder game untuk memindai file EXE.", 13, COLOR_MUTED, false);
        libraryCard.addView(gameLibraryStatus);
        addGap(libraryCard, 12);
        addGameButton = addFullButton(libraryCard, "+ Tambahkan folder game", false);
        addGap(libraryCard, 8);
        playLibraryGameButton = addFullButton(libraryCard, "PLAY", true);
        playLibraryGameButton.setEnabled(false);
        addGameButton.setOnClickListener(view -> chooseGameFolder());
        playLibraryGameButton.setOnClickListener(view -> {
            if (selectedGameExe.isEmpty()) return;
            prefixPath.setText(createGamePrefixPath(selectedGameName));
            gamePath.setText(selectedGameExe);
            workingDirectory.setText(new File(selectedGameExe).getParent());
            launchGame();
        });
        restoreSelectedGame();

        advancedToggle = button("Pengaturan lanjutan  +", false);
        LinearLayout.LayoutParams advancedToggleParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        advancedToggleParams.bottomMargin = dp(8);
        content.addView(advancedToggle, advancedToggleParams);

        advancedContainer = verticalLayout();
        advancedContainer.setVisibility(View.GONE);
        content.addView(advancedContainer);

        LinearLayout executionCard = card(advancedContainer);
        executionCard.addView(text("KONFIGURASI PELUNCURAN", 11, COLOR_ACCENT, true));
        addFieldLabel(executionCard, "Wine prefix yang sudah ada");
        prefixPath = addPathField(executionCard, "/path/ke/prefix");
        addFieldLabel(executionCard, "File game Windows (.exe)");
        gamePath = addPathField(executionCard, "/path/ke/game.exe");
        addFieldLabel(executionCard, "Folder kerja game");
        workingDirectory = addPathField(executionCard, "/path/ke/folder-game");
        addFieldLabel(executionCard, "Arsitektur prefix");
        prefixArchitecture = new Spinner(this);
        prefixArchitecture.setAdapter(new ArrayAdapter<>(
                this, android.R.layout.simple_spinner_dropdown_item,
                new String[] {"Win32", "Win64"}));
        prefixArchitecture.setSelection(1);
        executionCard.addView(prefixArchitecture);
        addFieldLabel(executionCard, "Argumen game (satu per baris)");
        gameArguments = new EditText(this);
        gameArguments.setTextSize(14);
        gameArguments.setTextColor(COLOR_TEXT);
        gameArguments.setHintTextColor(COLOR_MUTED);
        gameArguments.setMinLines(2);
        gameArguments.setMaxLines(4);
        gameArguments.setHint("-windowed");
        executionCard.addView(gameArguments);
        addFieldLabel(executionCard, "Environment tambahan (KEY=VALUE)");
        environmentOverrides = new EditText(this);
        environmentOverrides.setTextSize(14);
        environmentOverrides.setTextColor(COLOR_TEXT);
        environmentOverrides.setHintTextColor(COLOR_MUTED);
        environmentOverrides.setMinLines(2);
        environmentOverrides.setMaxLines(4);
        environmentOverrides.setHint("DXVK_ASYNC=1");
        executionCard.addView(environmentOverrides);
        addGap(executionCard, 12);

        launchButton = addFullButton(executionCard, "Jalankan melalui PRoot", true);
        pollButton = addFullButton(executionCard, "Periksa proses", false);
        stopButton = addFullButton(executionCard, "Hentikan proses", false);
        pollButton.setEnabled(false);
        stopButton.setEnabled(false);

        statusView = text("Memulai NEX...", 12, COLOR_MUTED, false);
        LinearLayout.LayoutParams runtimeStatusParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        runtimeStatusParams.topMargin = dp(12);
        executionCard.addView(statusView, runtimeStatusParams);

        advancedToggle.setOnClickListener(view -> {
            boolean show = advancedContainer.getVisibility() != View.VISIBLE;
            advancedContainer.setVisibility(show ? View.VISIBLE : View.GONE);
            advancedToggle.setText(show ? "Tutup pengaturan lanjutan  −" :
                    "Pengaturan lanjutan  +");
        });

        launchButton.setOnClickListener(view -> launchGame());
        pollButton.setOnClickListener(view -> checkProcess());
        stopButton.setOnClickListener(view -> stopProcess());

        updateLaunchControls();
        initializeNex();
    }

    private void updateRuntimeInstalledView() {
        boolean installed = isExecutableFile(prootPath.getText().toString()) &&
                new File(rootfsPath.getText().toString()).isDirectory() &&
                isExecutableFile(box64Path.getText().toString()) &&
                isExecutableFile(winePath.getText().toString());
        runtimeInstalledView.setText(installed
                ? "RUNTIME TERPASANG  •  PRoot + Box64 + Wine"
                : "RUNTIME BELUM DIPASANG");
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
        gameLibraryStatus.setText("Memindai folder game...");
        addGameButton.setEnabled(false);
        runtimePackExecutor.execute(() -> {
            String foundExe = "";
            String foundName = "";
            String rootPath = "";
            String failure = null;
            try {
                String rootDocumentId = DocumentsContract.getTreeDocumentId(treeUri);
                rootPath = primaryStoragePath(rootDocumentId);
                if (rootPath == null) {
                    throw new java.io.IOException("Pilih folder di penyimpanan internal utama, bukan penyedia cloud/SD pihak ketiga.");
                }
                ArrayDeque<String> pending = new ArrayDeque<>();
                HashSet<String> visited = new HashSet<>();
                pending.add(rootDocumentId);
                int inspected = 0;
                while (!pending.isEmpty() && inspected < 20000 && visited.size() < 512) {
                    String parentId = pending.removeFirst();
                    if (!visited.add(parentId)) continue;
                    Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId);
                    String[] projection = new String[] {
                            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                            DocumentsContract.Document.COLUMN_MIME_TYPE
                    };
                    try (Cursor cursor = getContentResolver().query(
                            childrenUri, projection, null, null, null)) {
                        if (cursor == null) continue;
                        while (cursor.moveToNext() && inspected++ < 20000) {
                            String documentId = cursor.getString(0);
                            String name = cursor.getString(1);
                            String mime = cursor.getString(2);
                            if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                                if (visited.size() + pending.size() < 512) pending.add(documentId);
                            } else if (name != null && name.toLowerCase(Locale.ROOT).endsWith(".exe")) {
                                String path = primaryStoragePath(documentId);
                                if (path != null) {
                                    foundExe = path;
                                    foundName = name;
                                    break;
                                }
                            }
                        }
                    }
                    if (!foundExe.isEmpty()) break;
                }
                if (foundExe.isEmpty()) failure = "Tidak menemukan file .exe di folder tersebut.";
            } catch (Exception error) {
                failure = error.getMessage() == null ? "Folder tidak dapat dibaca." : error.getMessage();
            }
            final String exe = foundExe;
            final String name = foundName;
            final String root = rootPath;
            final String error = failure;
            runOnUiThread(() -> {
                addGameButton.setEnabled(true);
                if (error != null) {
                    gameLibraryStatus.setText(error);
                    return;
                }
                selectedGameExe = exe;
                selectedGameRoot = root;
                selectedGameName = name.replaceAll("(?i)\\.exe$", "");
                getSharedPreferences("nex_game_library", MODE_PRIVATE).edit()
                        .putString("exe", exe).putString("root", root)
                        .putString("name", selectedGameName)
                        .putString("tree", treeUri.toString()).apply();
                gameLibraryStatus.setText(selectedGameName + "\\n" + new File(exe).getParent());
                playLibraryGameButton.setEnabled(true);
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
        File prefix = new File(getFilesDir(), "prefixes/" + safe);
        if (!prefix.exists()) prefix.mkdirs();
        return prefix.getAbsolutePath();
    }

    private void restoreSelectedGame() {
        android.content.SharedPreferences prefs =
                getSharedPreferences("nex_game_library", MODE_PRIVATE);
        String exe = prefs.getString("exe", "");
        String root = prefs.getString("root", "");
        String name = prefs.getString("name", "");
        if (!exe.isEmpty() && new File(exe).isFile() && !root.isEmpty() &&
                new File(root).isDirectory()) {
            selectedGameExe = exe;
            selectedGameRoot = root;
            selectedGameName = name;
            gameLibraryStatus.setText(name + "\\n" + new File(exe).getParent());
            playLibraryGameButton.setEnabled(true);
        }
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
            packStatusView.setText("Pemilih berkas tidak tersedia: " + error.getMessage());
        }
    }

    private void chooseRuntimeChecksum() {
        if (runtimePackInProgress) return;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivityForResult(intent, REQUEST_RUNTIME_CHECKSUM);
        } catch (RuntimeException error) {
            packStatusView.setText("Pemilih checksum tidak tersedia: " + error.getMessage());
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

    private String readChecksumFile(Uri uri) throws Exception {
        try (InputStream input = getContentResolver().openInputStream(uri)) {
            if (input == null) throw new java.io.IOException("Tidak bisa membaca file checksum.");
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (output.size() + count > 4096) {
                    throw new java.io.IOException("File checksum terlalu besar.");
                }
                output.write(buffer, 0, count);
            }
            String value = new String(output.toByteArray(), StandardCharsets.UTF_8);
            for (String token : value.trim().split("\\s+")) {
                if (token.matches("(?i)[0-9a-f]{64}")) {
                    return token.toLowerCase(Locale.ROOT);
                }
            }
        }
        throw new java.io.IOException("Tidak menemukan SHA-256 64 karakter di file .sha256.");
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;

        Uri selected = data.getData();
        if (requestCode == REQUEST_RUNTIME_PACK) {
            selectedRuntimePackUri = selected;
            selectedRuntimePackName = displayName(selected);
            packFileView.setText("Paket: " + selectedRuntimePackName);
            updatePackSelectionState();
        } else if (requestCode == REQUEST_GAME_FOLDER) {
            getContentResolver().takePersistableUriPermission(selected,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION);
            scanGameFolder(selected);
        } else if (requestCode == REQUEST_RUNTIME_CHECKSUM) {
            try {
                selectedRuntimeDigest = readChecksumFile(selected);
                checksumFileView.setText("Checksum: " +
                        selectedRuntimeDigest.substring(0, 16) + "…");
                updatePackSelectionState();
            } catch (Exception error) {
                selectedRuntimeDigest = "";
                checksumFileView.setText("Checksum: tidak valid");
                packStatusView.setText(error.getMessage());
                updatePackSelectionState();
            }
        }
    }

    private void updatePackSelectionState() {
        boolean ready = selectedRuntimePackUri != null &&
                selectedRuntimeDigest.matches("(?i)[0-9a-f]{64}");
        installRuntimeButton.setEnabled(ready && !runtimePackInProgress);
        if (ready) {
            packStatusView.setText("Dua file siap. Tekan Pasang Runtime Pack.");
        } else {
            packStatusView.setText("Pilih file .nexpak dan file .sha256 dari artefak yang sama.");
        }
    }

    private void installRuntimePack() {
        if (processHandle != 0L) {
            packStatusView.setText("Hentikan proses game sebelum mengganti runtime.");
            return;
        }
        if (runtimePackInProgress || selectedRuntimePackUri == null ||
                !selectedRuntimeDigest.matches("(?i)[0-9a-f]{64}")) return;

        final Uri source = selectedRuntimePackUri;
        final String expectedDigest = selectedRuntimeDigest;
        runtimePackInProgress = true;
        runtimePackCancelRequested = false;
        setPackInstalling(true);
        packStatusView.setText("Menyiapkan pemasangan...");

        runtimePackExecutor.execute(() -> {
            try {
                RuntimePackManager.InstalledPack pack = RuntimePackManager.install(
                        getApplicationContext(), source, expectedDigest,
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
        chooseChecksumButton.setEnabled(!installing);
        installRuntimeButton.setEnabled(!installing &&
                selectedRuntimePackUri != null &&
                selectedRuntimeDigest.matches("(?i)[0-9a-f]{64}"));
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

    private String[] parseLines(EditText field) {
        String value = field.getText().toString();
        if (value.trim().isEmpty()) return new String[0];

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

    private void launchGame() {
        if (runtimePackInProgress || processHandle != 0L) {
            statusView.setText("Selesaikan proses yang sedang berjalan terlebih dahulu.");
            return;
        }
        String prefix = prefixPath.getText().toString().trim();
        String executable = gamePath.getText().toString().trim();
        String workdir = workingDirectory.getText().toString().trim();
        String[][] environment = parseEnvironment();
        if (environment == null) return;

        String box64Guest = guestPathFromRootfs(
                rootfsPath.getText().toString().trim(),
                box64Path.getText().toString().trim());
        String wineGuest = guestPathFromRootfs(
                rootfsPath.getText().toString().trim(),
                winePath.getText().toString().trim());
        if (box64Guest == null || wineGuest == null) {
            statusView.setText("Runtime PRoot/Box64/Wine belum siap.");
            return;
        }

        statusView.setText("Menjalankan PRoot → Box64 → Wine...");
        NexBridge.ProotLaunchResult launched = NexBridge.launchProot(
                prootPath.getText().toString().trim(),
                rootfsPath.getText().toString().trim(),
                box64Guest, wineGuest, prefix, executable, workdir,
                parseLines(gameArguments), environment[0], environment[1],
                prefixArchitecture.getSelectedItemPosition());
        if (!launched.success()) {
            statusView.setText("Peluncuran gagal. Error: " + launched.launchError +
                    ", errno: " + launched.systemError);
            return;
        }
        processHandle = launched.handle;
        statusView.setText("Proses PRoot dimulai. Periksa status setelah startup.");
        updateLaunchControls();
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
        if (launchButton == null || pollButton == null || stopButton == null) return;
        boolean runtimeReady = isExecutableFile(prootPath.getText().toString()) &&
                new File(rootfsPath.getText().toString()).isDirectory() &&
                isExecutableFile(box64Path.getText().toString()) &&
                isExecutableFile(winePath.getText().toString());
        launchButton.setEnabled(runtimeReady && processHandle == 0L &&
                !runtimePackInProgress);
        pollButton.setEnabled(processHandle != 0L);
        stopButton.setEnabled(processHandle != 0L);
    }

    private void checkProcess() {
        if (processHandle == 0L) {
            statusView.setText("Tidak ada proses NEX aktif.");
            return;
        }

        NexBridge.ProcessStatus result = NexBridge.pollProcess(processHandle);
        if (result.running()) {
            statusView.setText("Proses game masih berjalan.");
        } else if (result.completed()) {
            statusView.setText("Proses selesai. Exit code: " + result.exitCode +
                    " • Signal: " + result.terminationSignal);
            releaseProcessHandle();
            updateLaunchControls();
        } else {
            statusView.setText("Pemeriksaan proses gagal. errno: " + result.systemError);
        }
    }

    private void stopProcess() {
        if (processHandle == 0L) {
            statusView.setText("Tidak ada proses NEX aktif.");
            return;
        }

        boolean requested = NexBridge.terminateProcess(processHandle);
        NexBridge.ProcessStatus result = NexBridge.waitForProcess(processHandle, 1000L);
        if (result.completed()) {
            statusView.setText("Proses dihentikan. Exit code: " + result.exitCode +
                    " • Signal: " + result.terminationSignal);
            releaseProcessHandle();
            updateLaunchControls();
        } else {
            statusView.setText("Permintaan berhenti: " + requested +
                    ". Periksa status kembali.");
        }
    }

    private void releaseProcessHandle() {
        if (processHandle != 0L) {
            NexBridge.destroyProcess(processHandle);
            processHandle = 0L;
        }
        updateLaunchControls();
    }

    @Override
    protected void onDestroy() {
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
