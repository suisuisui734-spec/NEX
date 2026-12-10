package com.suisuisui.nex;

import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.system.ErrnoException;
import android.system.Os;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Installs a NEX Runtime Pack into app-private storage.
 *
 * The caller must supply the archive SHA-256 obtained independently from a trusted release
 * channel. Checksums embedded in an untrusted archive only detect accidental corruption.
 */
public final class RuntimePackManager {
    private static final String FORMAT = "nex-runtime-pack";
    private static final int FORMAT_VERSION = 2;
    private static final long MAX_ARCHIVE_BYTES = 2L * 1024L * 1024L * 1024L;
    private static final long MAX_FILE_BYTES = 1024L * 1024L * 1024L;
    private static final long MAX_EXPANDED_BYTES = 3L * 1024L * 1024L * 1024L;
    private static final int MAX_MANIFEST_BYTES = 8 * 1024 * 1024;
    private static final Pattern SHA256 = Pattern.compile("^[0-9a-fA-F]{64}$");
    private static final Pattern PACK_ID = Pattern.compile("^[a-z0-9][a-z0-9._-]{1,63}$");
    private static final Pattern VERSION = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9.+_-]{0,63}$");

    private RuntimePackManager() {}


    /**
     * Checks the complete on-disk layout required by the current NEX
     * Android -> PRoot -> glibc -> Box64 -> Wine 11 runtime.
     *
     * @return null when the runtime layout is usable, otherwise a user-readable
     *         reason explaining the first missing or inaccessible component.
     */
    public static String validateInstalledRuntime(
            File proot, File rootfs, File box64, File wine) {
        if (!isUsableExecutable(proot)) {
            return "Executable PRoot hilang atau tidak bisa dieksekusi.";
        }
        if (rootfs == null || !rootfs.isDirectory() || !rootfs.canRead()) {
            return "Direktori Linux/glibc rootfs hilang atau tidak bisa dibaca.";
        }

        final File canonicalRoot;
        final File canonicalBox64;
        final File canonicalWine;
        try {
            canonicalRoot = rootfs.getCanonicalFile();
            canonicalBox64 = box64 == null ? null : box64.getCanonicalFile();
            canonicalWine = wine == null ? null : wine.getCanonicalFile();
        } catch (IOException error) {
            return "Path runtime tidak dapat diresolusikan: " + error.getMessage();
        }
        String rootPrefix = canonicalRoot.getPath() + File.separator;
        if (canonicalBox64 == null ||
                !canonicalBox64.getPath().startsWith(rootPrefix) ||
                !isUsableExecutable(canonicalBox64)) {
            return "Box64 harus berupa executable yang valid di dalam Linux rootfs.";
        }
        if (canonicalWine == null ||
                !canonicalWine.getPath().startsWith(rootPrefix) ||
                !isUsableExecutable(canonicalWine)) {
            return "Wine harus berupa executable x86_64 yang valid di dalam Linux rootfs.";
        }

        if (!isUsableExecutable(new File(canonicalRoot, "lib/ld-linux-aarch64.so.1"))) {
            return "Loader glibc ARM64 tidak ditemukan: /lib/ld-linux-aarch64.so.1.";
        }
        if (!isUsableExecutable(new File(canonicalRoot, "lib64/ld-linux-x86-64.so.2"))) {
            return "Loader glibc x86_64 untuk Wine tidak ditemukan: /lib64/ld-linux-x86-64.so.2.";
        }
        if (!isUsableFile(new File(canonicalRoot, "etc/box64.box64rc"))) {
            return "Konfigurasi Box64 /etc/box64.box64rc tidak ditemukan.";
        }

        File guestTmp = new File(canonicalRoot, "tmp");
        if (!guestTmp.isDirectory() || !guestTmp.canRead() ||
                !guestTmp.canWrite() || !guestTmp.canExecute()) {
            return "Direktori rootfs /tmp harus dapat dibaca, ditulis, dan ditelusuri.";
        }
        for (String directory : new String[] {"dev", "proc", "sys", "mnt"}) {
            if (!new File(canonicalRoot, directory).isDirectory()) {
                return "Direktori guest /" + directory + " belum tersedia.";
            }
        }

        File box64Libraries = new File(
                canonicalRoot, "usr/lib/box64-x86_64-linux-gnu");
        if (!hasReadableChildren(box64Libraries)) {
            return "Library pendukung Box64 x86_64 tidak ditemukan atau kosong.";
        }
        File wineUnixLibraries = new File(
                canonicalRoot, "opt/wine/lib/wine/x86_64-unix");
        if (!hasReadableChildren(wineUnixLibraries)) {
            return "Library Unix Wine x86_64 tidak ditemukan atau kosong.";
        }

        String[] requiredPeModules = {
                "ntdll.dll", "kernel32.dll", "user32.dll",
                "shell32.dll", "ucrtbase.dll", "start.exe"
        };
        for (String architecture : new String[] {"i386", "x86_64"}) {
            File peDirectory = new File(
                    canonicalRoot, "opt/wine/lib/wine/" + architecture + "-windows");
            for (String module : requiredPeModules) {
                if (!isUsableFile(new File(peDirectory, module))) {
                    return "Modul Wine WoW64 " + architecture + "/" + module +
                            " tidak ditemukan atau kosong.";
                }
            }
        }
        return null;
    }

    private static boolean isUsableExecutable(File file) {
        return isUsableFile(file) && file.canExecute();
    }

    private static boolean isUsableFile(File file) {
        return file != null && file.isFile() && file.canRead() && file.length() > 0L;
    }

    private static boolean hasReadableChildren(File directory) {
        if (directory == null || !directory.isDirectory() || !directory.canRead()) {
            return false;
        }
        File[] children = directory.listFiles();
        if (children == null || children.length == 0) return false;
        for (File child : children) {
            if (child.isFile() && child.canRead() && child.length() > 0L) return true;
        }
        return false;
    }

    public interface InstallProgressListener {
        void onProgress(String stage, long completedBytes, long totalBytes);
        boolean isCancelled();
    }

    private static void checkCancelled(InstallProgressListener listener)
            throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted() ||
                (listener != null && listener.isCancelled())) {
            throw new InterruptedIOException("Runtime pack installation cancelled.");
        }
    }

    private static void reportProgress(InstallProgressListener listener, String stage,
                                       long completedBytes, long totalBytes) {
        if (listener != null) listener.onProgress(stage, completedBytes, totalBytes);
    }

    public static final class InstalledPack {
        public final String packId;
        public final String version;
        public final File directory;
        public final File prootExecutable;
        public final File rootfsDirectory;
        public final File box64Executable;
        public final File wineExecutable;
        public final int fileCount;

        private InstalledPack(String packId, String version, File directory,
                              File prootExecutable, File rootfsDirectory,
                              File box64Executable, File wineExecutable, int fileCount) {
            this.packId = packId;
            this.version = version;
            this.directory = directory;
            this.prootExecutable = prootExecutable;
            this.rootfsDirectory = rootfsDirectory;
            this.box64Executable = box64Executable;
            this.wineExecutable = wineExecutable;
            this.fileCount = fileCount;
        }
    }

    private static final class PackFile {
        final String path;
        final long size;
        final String sha256;
        final boolean executable;
        final String componentId;
        final String type;
        final String linkTarget;
        final int mode;

        PackFile(String path, long size, String sha256, boolean executable,
                 String componentId, String type, String linkTarget, int mode) {
            this.path = path;
            this.size = size;
            this.sha256 = sha256;
            this.executable = executable;
            this.componentId = componentId;
            this.type = type;
            this.linkTarget = linkTarget;
            this.mode = mode;
        }
    }

    private static final class Component {
        final String id;
        final String entrypoint;
        final List<PackFile> files;

        Component(String id, String entrypoint, List<PackFile> files) {
            this.id = id;
            this.entrypoint = entrypoint;
            this.files = files;
        }
    }

    private static final class Pack {
        final String id;
        final String version;
        final List<PackFile> files;
        final Map<String, Component> components;

        Pack(String id, String version, List<PackFile> files,
             Map<String, Component> components) {
            this.id = id;
            this.version = version;
            this.files = files;
            this.components = components;
        }
    }

    public static InstalledPack install(Context context, Uri archiveUri,
                                         String trustedArchiveSha256)
            throws IOException, JSONException {
        return install(context, archiveUri, trustedArchiveSha256, null);
    }

    public static InstalledPack install(Context context, Uri archiveUri,
                                         String trustedArchiveSha256,
                                         InstallProgressListener progress)
            throws IOException, JSONException {
        checkCancelled(progress);
        if (context == null || archiveUri == null) {
            throw new IllegalArgumentException("Runtime pack source is missing.");
        }
        if (trustedArchiveSha256 == null ||
                !SHA256.matcher(trustedArchiveSha256.trim()).matches()) {
            throw new SecurityException("A valid Runtime Pack SHA-256 is required.");
        }
        File cachedArchive = File.createTempFile("nex-runtime-pack-", ".zip",
                context.getCacheDir());
        try {
            String actualArchiveHash = copyUriAndHash(context, archiveUri, cachedArchive, progress);
            if (!constantTimeEquals(actualArchiveHash,
                    trustedArchiveSha256.trim().toLowerCase(Locale.ROOT))) {
                throw new SecurityException("Runtime Pack SHA-256 does not match.");
            }
            return installCachedArchive(context, cachedArchive, progress);
        } finally {
            if (cachedArchive.exists()) cachedArchive.delete();
        }
    }

    /**
     * Imports the one ZIP downloaded from the official NEX GitHub Actions artifact.
     * It contains exactly one .nexpak and the matching .sha256 sidecar.
     */
    public static InstalledPack installArtifactZip(Context context, Uri artifactUri,
                                                    InstallProgressListener progress)
            throws IOException, JSONException {
        checkCancelled(progress);
        if (context == null || artifactUri == null) {
            throw new IllegalArgumentException("NEX artifact ZIP is missing.");
        }
        File artifact = File.createTempFile("nex-artifact-", ".zip", context.getCacheDir());
        File runtimePack = File.createTempFile("nex-runtime-pack-", ".nexpak",
                context.getCacheDir());
        try {
            copyUriAndHash(context, artifactUri, artifact, progress);
            String expectedDigest;
            try (ZipFile zip = new ZipFile(artifact)) {
                Map<String, ZipEntry> entries = enumerateAndValidateEntries(zip);
                ZipEntry packageEntry = null;
                for (Map.Entry<String, ZipEntry> item : entries.entrySet()) {
                    if (!item.getValue().isDirectory() &&
                            item.getKey().toLowerCase(Locale.ROOT).endsWith(".nexpak")) {
                        if (packageEntry != null) {
                            throw new IOException("Artifact ZIP contains multiple Runtime Packs.");
                        }
                        packageEntry = item.getValue();
                    }
                }
                if (packageEntry == null) {
                    throw new IOException("No .nexpak file found in the selected artifact ZIP.");
                }
                ZipEntry checksumEntry = entries.get(packageEntry.getName() + ".sha256");
                if (checksumEntry == null || checksumEntry.isDirectory() ||
                        checksumEntry.getSize() < 0L || checksumEntry.getSize() > 4096L) {
                    throw new IOException("Matching .sha256 sidecar is missing from the artifact ZIP.");
                }
                String checksumText;
                try (InputStream input = zip.getInputStream(checksumEntry)) {
                    checksumText = readUtf8Limited(input, 4096);
                }
                String digest = null;
                for (String token : checksumText.trim().split("\\s+")) {
                    if (SHA256.matcher(token).matches()) {
                        digest = token.toLowerCase(Locale.ROOT);
                        break;
                    }
                }
                if (digest == null) {
                    throw new IOException("Artifact checksum sidecar is invalid.");
                }
                expectedDigest = digest;

                MessageDigest packageDigest = MessageDigest.getInstance("SHA-256");
                long copied = 0L;
                long lastReported = 0L;
                reportProgress(progress, "Extracting Runtime Pack from artifact ZIP", 0L, -1L);
                try (InputStream input = zip.getInputStream(packageEntry);
                     FileOutputStream output = new FileOutputStream(runtimePack, false)) {
                    byte[] buffer = new byte[64 * 1024];
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        checkCancelled(progress);
                        copied += count;
                        if (copied > MAX_ARCHIVE_BYTES) {
                            throw new IOException("Runtime Pack exceeds the 2 GiB safety limit.");
                        }
                        packageDigest.update(buffer, 0, count);
                        output.write(buffer, 0, count);
                        if (copied - lastReported >= 4L * 1024L * 1024L) {
                            reportProgress(progress, "Extracting Runtime Pack from artifact ZIP",
                                    copied, -1L);
                            lastReported = copied;
                        }
                    }
                    output.getFD().sync();
                }
                if (!constantTimeEquals(toHex(packageDigest.digest()), expectedDigest)) {
                    throw new SecurityException("Runtime Pack does not match its .sha256 sidecar.");
                }
                reportProgress(progress, "Runtime Pack checksum verified", copied, copied);
            } catch (NoSuchAlgorithmException error) {
                throw new IOException("SHA-256 is unavailable on this Android device.", error);
            }
            // Delete the wrapper ZIP before extracting the large root filesystem.
            if (artifact.exists()) artifact.delete();
            return installCachedArchive(context, runtimePack, progress);
        } finally {
            if (artifact.exists()) artifact.delete();
            if (runtimePack.exists()) runtimePack.delete();
        }
    }

    private static InstalledPack installCachedArchive(Context context, File cachedArchive,
                                                        InstallProgressListener progress)
            throws IOException, JSONException {
        File staging = null;
        try (ZipFile zip = new ZipFile(cachedArchive)) {
            Map<String, ZipEntry> entries = enumerateAndValidateEntries(zip);
            ZipEntry manifestEntry = entries.get("manifest.json");
            if (manifestEntry == null || manifestEntry.isDirectory() ||
                    manifestEntry.getSize() < 0 ||
                    manifestEntry.getSize() > MAX_MANIFEST_BYTES) {
                throw new IOException("Runtime pack manifest is missing or too large.");
            }
            JSONObject manifest;
            try (InputStream input = zip.getInputStream(manifestEntry)) {
                manifest = new JSONObject(readUtf8Limited(input, MAX_MANIFEST_BYTES));
            }
            Pack pack = parseManifest(manifest);
            validateArchiveContents(entries, pack);

            File runtimeRoot = new File(context.getFilesDir(), "nex-runtime-packs");
            if (!runtimeRoot.exists() && !runtimeRoot.mkdirs()) {
                throw new IOException("Cannot create private runtime directory.");
            }
            File target = new File(runtimeRoot, pack.id + "-" + pack.version);
            if (target.exists()) {
                throw new IOException("This runtime pack version is already installed.");
            }
            staging = File.createTempFile("nex-install-", ".tmp", runtimeRoot);
            if (!staging.delete() || !staging.mkdir()) {
                throw new IOException("Cannot create runtime installation staging directory.");
            }
            checkCancelled(progress);
            extractAndVerify(zip, entries, pack, staging, progress);
            checkCancelled(progress);

            Component proot = pack.components.get("proot");
            Component box64 = pack.components.get("box64");
            Component wine = pack.components.get("wine");
            File prootFile = checkedChild(staging, proot.entrypoint);
            File rootfsDirectory = checkedChild(staging, "rootfs");
            File box64File = checkedChild(staging, box64.entrypoint);
            File wineFile = checkedChild(staging, wine.entrypoint);
            if (!rootfsDirectory.isDirectory()) {
                throw new IOException("Runtime pack has no extracted glibc rootfs directory.");
            }
            requireElfMachine(prootFile, 183, "PRoot must be an AArch64 Android executable.");
            requireElfMachine(box64File, 183,
                    "Box64 must be an AArch64 Linux/glibc executable inside the rootfs.");
            requireElfMachine(wineFile, 62,
                    "Wine entrypoint must be an x86_64 guest ELF for Box64.");

            String runtimeProblem = validateInstalledRuntime(
                    prootFile, rootfsDirectory, box64File, wineFile);
            if (runtimeProblem != null) {
                throw new IOException("Runtime Pack layout validation failed: " +
                        runtimeProblem);
            }

            checkCancelled(progress);
            if (!staging.renameTo(target)) {
                throw new IOException("Atomic runtime pack installation could not be completed.");
            }
            staging = null;
            return new InstalledPack(pack.id, pack.version, target,
                    checkedChild(target, proot.entrypoint),
                    checkedChild(target, "rootfs"),
                    checkedChild(target, box64.entrypoint),
                    checkedChild(target, wine.entrypoint), pack.files.size());
        } catch (NoSuchAlgorithmException error) {
            throw new IOException("SHA-256 is unavailable on this Android device.", error);
        } finally {
            if (staging != null) deleteRecursively(staging);
        }
    }

    private static String copyUriAndHash(Context context, Uri uri, File destination,
                                         InstallProgressListener progress)
            throws IOException {
        reportProgress(progress, "Copying archive and calculating SHA-256", 0L, -1L);
        final MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException error) {
            throw new IOException("SHA-256 is unavailable on this Android device.", error);
        }
        long total = 0L;
        long lastReported = 0L;
        try (InputStream input = context.getContentResolver().openInputStream(uri);
             FileOutputStream output = new FileOutputStream(destination, false)) {
            if (input == null) throw new IOException("Cannot open selected runtime pack.");
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                checkCancelled(progress);
                total += count;
                if (total > MAX_ARCHIVE_BYTES) {
                    throw new IOException("Runtime pack archive exceeds the 2 GiB safety limit.");
                }
                digest.update(buffer, 0, count);
                output.write(buffer, 0, count);
                if (total - lastReported >= 4L * 1024L * 1024L) {
                    reportProgress(progress, "Copying archive and calculating SHA-256", total, -1L);
                    lastReported = total;
                }
            }
            output.getFD().sync();
        }
        checkCancelled(progress);
        reportProgress(progress, "Archive SHA-256 calculated", total, total);
        return toHex(digest.digest());
    }

    private static Map<String, ZipEntry> enumerateAndValidateEntries(ZipFile zip)
            throws IOException {
        Map<String, ZipEntry> entries = new HashMap<>();
        Set<String> normalizedNames = new HashSet<>();
        Enumeration<? extends ZipEntry> enumeration = zip.entries();
        while (enumeration.hasMoreElements()) {
            ZipEntry entry = enumeration.nextElement();
            String name = entry.getName();
            String normalized = entry.isDirectory() && name.endsWith("/")
                    ? name.substring(0, name.length() - 1) : name;
            validateRelativePath(normalized);
            if (!normalizedNames.add(normalized)) {
                throw new IOException("Runtime pack contains colliding file/directory entries.");
            }
            if (entries.put(name, entry) != null) {
                throw new IOException("Runtime pack contains duplicate ZIP entries.");
            }
        }
        return entries;
    }

    private static Pack parseManifest(JSONObject manifest) throws JSONException, IOException {
        if (!FORMAT.equals(manifest.getString("format")) ||
                manifest.getInt("format_version") != FORMAT_VERSION) {
            throw new IOException("Unsupported NEX runtime pack format.");
        }

        String packId = manifest.getString("pack_id");
        String version = manifest.getString("version");
        if (!PACK_ID.matcher(packId).matches() || !VERSION.matcher(version).matches()) {
            throw new IOException("Runtime pack identity or version is invalid.");
        }

        JSONObject target = manifest.getJSONObject("target");
        if (!"android".equals(target.getString("os")) ||
                !"arm64-v8a".equals(target.getString("abi")) ||
                !"bionic".equals(target.getString("host_libc")) ||
                !"glibc".equals(target.getString("runtime_libc"))) {
            throw new IOException(
                    "Runtime pack must use Android/Bionic PRoot with a separate glibc Linux rootfs.");
        }
        int minApi = target.getInt("min_api");
        if (minApi < 26 || minApi > Build.VERSION.SDK_INT) {
            throw new IOException("Runtime pack requires an unsupported Android API level.");
        }
        if (target.has("max_api") && target.getInt("max_api") < Build.VERSION.SDK_INT) {
            throw new IOException("Runtime pack does not support this Android API level.");
        }

        JSONArray componentsJson = manifest.getJSONArray("components");
        Map<String, Component> components = new HashMap<>();
        List<PackFile> allFiles = new ArrayList<>();
        Set<String> allowedIds = new HashSet<>();
        allowedIds.add("proot");
        allowedIds.add("rootfs");
        allowedIds.add("box64");
        allowedIds.add("wine");
        Set<String> paths = new HashSet<>();
        long totalBytes = 0L;

        for (int i = 0; i < componentsJson.length(); i++) {
            JSONObject componentJson = componentsJson.getJSONObject(i);
            String id = componentJson.getString("id");
            if (!allowedIds.contains(id) || components.containsKey(id)) {
                throw new IOException("Unsupported or duplicate runtime component: " + id);
            }
            String expectedKind;
            String expectedExecution;
            switch (id) {
                case "proot":
                    expectedKind = "proot-android";
                    expectedExecution = "android-native";
                    if (!"arm64-v8a".equals(componentJson.optString("host_abi")) ||
                            !"bionic".equals(componentJson.optString("libc"))) {
                        throw new IOException("PRoot must target Android ARM64/Bionic.");
                    }
                    break;
                case "rootfs":
                    expectedKind = "linux-glibc-rootfs";
                    expectedExecution = "rootfs-data";
                    break;
                case "box64":
                    expectedKind = "box64";
                    expectedExecution = "proot-host";
                    if (!"aarch64-linux-gnu".equals(componentJson.optString("host_abi")) ||
                            !"glibc".equals(componentJson.optString("libc"))) {
                        throw new IOException("Box64 must be an AArch64 glibc binary inside PRoot.");
                    }
                    break;
                case "wine":
                    expectedKind = "wine-wow64";
                    expectedExecution = "box64-guest";
                    if (!"x86_64-linux-gnu".equals(componentJson.optString("guest_abi"))) {
                        throw new IOException("Wine must declare the x86_64 Linux guest ABI.");
                    }
                    break;
                default:
                    throw new IOException("Unsupported runtime component: " + id);
            }
            if (!expectedKind.equals(componentJson.getString("kind")) ||
                    !expectedExecution.equals(componentJson.getString("execution"))) {
                throw new IOException("Invalid runtime component execution metadata: " + id);
            }
            if ("rootfs".equals(id) &&
                    !"nex-fs-objects-v1".equals(componentJson.optString("filesystem_format"))) {
                throw new IOException("Linux rootfs must use the metadata-preserving filesystem format.");
            }
            String componentVersion = componentJson.getString("version");
            if (!VERSION.matcher(componentVersion).matches() ||
                    !componentJson.has("required") ||
                    !(componentJson.get("required") instanceof Boolean)) {
                throw new IOException("Invalid runtime component metadata: " + id);
            }

            JSONArray filesJson = componentJson.getJSONArray("files");
            if (filesJson.length() == 0 &&
                    !("box64".equals(id) || "wine".equals(id))) {
                throw new IOException("Runtime component has no files: " + id);
            }
            if (("box64".equals(id) || "wine".equals(id)) && filesJson.length() != 0) {
                throw new IOException("Box64 and Wine metadata must reference files owned by rootfs.");
            }
            List<PackFile> componentFiles = new ArrayList<>();
            for (int j = 0; j < filesJson.length(); j++) {
                JSONObject fileJson = filesJson.getJSONObject(j);
                String path = validateRelativePath(fileJson.getString("path"));
                if ("rootfs".equals(id) && !path.startsWith("rootfs/")) {
                    throw new IOException("Linux rootfs files must live under rootfs/.");
                }
                if ("proot".equals(id) && path.startsWith("rootfs/")) {
                    throw new IOException("PRoot host files must stay outside rootfs/.");
                }
                if ("manifest.json".equals(path) || !paths.add(path)) {
                    throw new IOException("Duplicate or reserved runtime pack path: " + path);
                }
                long size = fileJson.getLong("size_bytes");
                String checksum = fileJson.getString("sha256").toLowerCase(Locale.ROOT);
                String type = fileJson.getString("type");
                int mode = fileJson.getInt("mode");
                String linkTarget = fileJson.has("link_target")
                        ? fileJson.getString("link_target") : null;
                boolean executable = fileJson.getBoolean("executable");
                if (size < 0L || size > MAX_FILE_BYTES || !SHA256.matcher(checksum).matches() ||
                        mode < 0 || mode > 0777 ||
                        !("regular".equals(type) || "directory".equals(type) ||
                          "symlink".equals(type) || "hardlink".equals(type)) ||
                        ("directory".equals(type) && (size != 0L || executable)) ||
                        (!"directory".equals(type) && size == 0L && !"regular".equals(type)) ||
                        (!"regular".equals(type) && executable)) {
                    throw new IOException("Invalid runtime filesystem object: " + path);
                }
                if ("symlink".equals(type) || "hardlink".equals(type)) {
                    if (linkTarget == null || linkTarget.isEmpty() ||
                            linkTarget.indexOf('\0') >= 0 ||
                            linkTarget.getBytes(StandardCharsets.UTF_8).length > 4096 ||
                            size != linkTarget.getBytes(StandardCharsets.UTF_8).length) {
                        throw new IOException("Invalid filesystem link target: " + path);
                    }
                    if ("symlink".equals(type) && "rootfs".equals(id)) {
                        validateRootfsSymlinkTarget(path, linkTarget);
                    }
                    if ("hardlink".equals(type)) {
                        validateRelativePath(linkTarget);
                        if (!linkTarget.startsWith("rootfs/")) {
                            throw new IOException("Hardlinks must target another object inside rootfs/.");
                        }
                    }
                } else if (linkTarget != null) {
                    throw new IOException("Non-link object declares link_target: " + path);
                }
                if ("regular".equals(type) && executable != ((mode & 0111) != 0)) {
                    throw new IOException("Executable metadata does not match mode bits: " + path);
                }
                totalBytes += size;
                if (totalBytes > MAX_EXPANDED_BYTES) {
                    throw new IOException("Runtime pack exceeds the 3 GiB expanded-size limit.");
                }
                PackFile file = new PackFile(path, size, checksum, executable, id,
                        type, linkTarget, mode);
                componentFiles.add(file);
                allFiles.add(file);
            }

            String entrypoint = "";
            if ("rootfs".equals(id)) {
                if (componentJson.has("entrypoint")) {
                    throw new IOException("The rootfs data component must not define an entrypoint.");
                }
            } else {
                entrypoint = validateRelativePath(componentJson.getString("entrypoint"));
                if ("proot".equals(id)) {
                    boolean entrypointExecutable = false;
                    for (PackFile file : componentFiles) {
                        if (file.path.equals(entrypoint) && file.executable &&
                                "regular".equals(file.type)) {
                            entrypointExecutable = true;
                            break;
                        }
                    }
                    if (!entrypointExecutable) {
                        throw new IOException("PRoot entrypoint must be executable in its component.");
                    }
                } else if (!entrypoint.startsWith("rootfs/")) {
                    throw new IOException("Linux Box64 and Wine entrypoints must live inside rootfs/.");
                }
            }
            components.put(id, new Component(id, entrypoint, componentFiles));
        }

        if (components.get("proot") == null || components.get("rootfs") == null ||
                components.get("box64") == null || components.get("wine") == null ||
                !isRequired(manifest, "proot") || !isRequired(manifest, "rootfs") ||
                !isRequired(manifest, "box64") || !isRequired(manifest, "wine")) {
            throw new IOException("A runtime pack must require PRoot, rootfs, Box64 and Wine.");
        }
        for (String id : new String[] {"box64", "wine"}) {
            String entrypoint = components.get(id).entrypoint;
            boolean foundExecutable = false;
            for (PackFile file : allFiles) {
                if (file.path.equals(entrypoint) && file.executable &&
                        "regular".equals(file.type)) {
                    foundExecutable = true;
                    break;
                }
            }
            if (!foundExecutable) {
                throw new IOException(id + " entrypoint must be an executable file in the rootfs component.");
            }
        }
        for (PackFile file : allFiles) {
            if (!"hardlink".equals(file.type)) continue;
            PackFile targetFile = null;
            for (PackFile candidate : allFiles) {
                if (candidate.path.equals(file.linkTarget)) {
                    targetFile = candidate;
                    break;
                }
            }
            if (targetFile == null || !"rootfs".equals(targetFile.componentId) ||
                    !"regular".equals(targetFile.type) || targetFile.mode != file.mode) {
                throw new IOException("Hardlink target must be a declared rootfs regular file: " +
                        file.path);
            }
        }
        return new Pack(packId, version, allFiles, components);
    }

    private static boolean isRequired(JSONObject manifest, String id) throws JSONException {
        JSONArray components = manifest.getJSONArray("components");
        for (int i = 0; i < components.length(); i++) {
            JSONObject component = components.getJSONObject(i);
            if (id.equals(component.getString("id"))) return component.getBoolean("required");
        }
        return false;
    }

    private static void validateArchiveContents(Map<String, ZipEntry> entries, Pack pack)
            throws IOException {
        Set<String> declared = new HashSet<>();
        for (PackFile file : pack.files) declared.add(file.path);
        for (Map.Entry<String, ZipEntry> item : entries.entrySet()) {
            String name = item.getKey();
            ZipEntry entry = item.getValue();
            if (entry.isDirectory()) {
                String normalized = name.substring(0, name.length() - 1);
                if (!declared.contains(normalized)) {
                    throw new IOException("Undeclared directory in runtime pack: " + name);
                }
            } else if (!"manifest.json".equals(name) && !declared.contains(name)) {
                throw new IOException("Undeclared file in runtime pack: " + name);
            }
        }
        for (PackFile file : pack.files) {
            String archiveName = "directory".equals(file.type) ? file.path + "/" : file.path;
            ZipEntry entry = entries.get(archiveName);
            if (entry == null || entry.getSize() != file.size ||
                    entry.isDirectory() != "directory".equals(file.type)) {
                throw new IOException("Runtime pack object is missing or has the wrong type/size: " +
                        file.path);
            }
        }
    }

    private static void extractAndVerify(ZipFile zip, Map<String, ZipEntry> entries,
                                         Pack pack, File staging,
                                         InstallProgressListener progress)
            throws IOException, NoSuchAlgorithmException {
        long totalBytes = 0L;
        for (PackFile file : pack.files) totalBytes += file.size;
        long completedBytes = 0L;
        long lastReportedBytes = 0L;
        int completedObjects = 0;
        int lastReportedObjects = 0;
        List<PackFile> hardlinks = new ArrayList<>();
        List<PackFile> directories = new ArrayList<>();

        File rootfs = new File(staging, "rootfs");
        if (!rootfs.exists() && !rootfs.mkdirs()) {
            throw new IOException("Cannot create Linux rootfs destination.");
        }

        reportProgress(progress, "Extracting and verifying runtime files", 0L, totalBytes);
        for (PackFile file : pack.files) {
            checkCancelled(progress);
            File destination = safeDestination(staging, file.path);
            ensureSafeParent(staging, destination);
            String archiveName = "directory".equals(file.type) ? file.path + "/" : file.path;
            ZipEntry entry = entries.get(archiveName);
            if (entry == null) throw new IOException("Missing package object: " + file.path);

            if ("directory".equals(file.type)) {
                if (Files.isSymbolicLink(destination.toPath())) {
                    throw new IOException("Directory path collides with a symlink: " + file.path);
                }
                if (!destination.exists() && !destination.mkdir()) {
                    throw new IOException("Cannot create rootfs directory: " + file.path);
                }
                if (!destination.isDirectory()) {
                    throw new IOException("Rootfs directory path is occupied by a non-directory.");
                }
                verifyPayload(zip, entry, file);
                directories.add(file);
                completedObjects++;
                if (completedObjects - lastReportedObjects >= 256 ||
                        completedObjects == pack.files.size()) {
                    reportProgress(progress, "Extracting and verifying runtime files",
                            completedBytes, totalBytes);
                    lastReportedObjects = completedObjects;
                }
                continue;
            }

            if ("symlink".equals(file.type) || "hardlink".equals(file.type)) {
                byte[] payload;
                try (InputStream input = zip.getInputStream(entry)) {
                    payload = readLimitedBytes(input, 4096);
                }
                verifyBytes(payload, file);
                String target = new String(payload, StandardCharsets.UTF_8);
                if (!target.equals(file.linkTarget) || target.isEmpty() ||
                        target.indexOf('\0') >= 0) {
                    throw new IOException("Filesystem link metadata mismatch: " + file.path);
                }
                if (Files.exists(destination.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Duplicate filesystem destination: " + file.path);
                }
                if ("symlink".equals(file.type)) {
                    try {
                        Os.symlink(target, destination.getAbsolutePath());
                    } catch (ErrnoException error) {
                        throw new IOException("Cannot restore rootfs symlink: " + file.path, error);
                    }
                } else {
                    hardlinks.add(file);
                }
                completedBytes += file.size;
                completedObjects++;
                if (completedBytes - lastReportedBytes >= 4L * 1024L * 1024L ||
                        completedObjects - lastReportedObjects >= 256 ||
                        completedObjects == pack.files.size()) {
                    reportProgress(progress, "Extracting and verifying runtime files",
                            completedBytes, totalBytes);
                    lastReportedBytes = completedBytes;
                    lastReportedObjects = completedObjects;
                }
                continue;
            }

            if (!"regular".equals(file.type)) {
                throw new IOException("Unsupported rootfs object type: " + file.type);
            }
            if (Files.exists(destination.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Duplicate filesystem destination: " + file.path);
            }
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long copied = 0L;
            try (InputStream input = zip.getInputStream(entry);
                 FileOutputStream output = new FileOutputStream(destination, false)) {
                byte[] buffer = new byte[64 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    checkCancelled(progress);
                    copied += count;
                    if (copied > file.size) {
                        throw new IOException("Runtime object expanded beyond its declared size.");
                    }
                    digest.update(buffer, 0, count);
                    output.write(buffer, 0, count);
                    completedBytes += count;
                    if (completedBytes - lastReportedBytes >= 4L * 1024L * 1024L) {
                        reportProgress(progress, "Extracting and verifying runtime files",
                                completedBytes, totalBytes);
                        lastReportedBytes = completedBytes;
                    }
                }
                output.getFD().sync();
            }
            if (copied != file.size ||
                    !constantTimeEquals(toHex(digest.digest()), file.sha256)) {
                throw new IOException("Runtime object checksum verification failed: " + file.path);
            }
            chmod(destination, file.mode);
            completedObjects++;
            if (completedObjects - lastReportedObjects >= 256 ||
                    completedObjects == pack.files.size()) {
                reportProgress(progress, "Extracting and verifying runtime files",
                        completedBytes, totalBytes);
                lastReportedObjects = completedObjects;
            }
        }

        for (PackFile file : hardlinks) {
            checkCancelled(progress);
            File destination = safeDestination(staging, file.path);
            File source = safeDestination(staging, file.linkTarget);
            ensureSafeParent(staging, destination);
            ensureSafeParent(staging, source);
            if (!Files.isRegularFile(source.toPath(), LinkOption.NOFOLLOW_LINKS) ||
                    Files.isSymbolicLink(source.toPath()) ||
                    Files.exists(destination.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Hardlink target is missing or unsafe: " + file.path);
            }

            // A hardlink record's size/hash describe its ZIP payload (the target path),
            // not the contents of the target file. The target regular-file record owns
            // the real content size/hash used to verify a copy fallback.
            PackFile targetMetadata = null;
            for (PackFile candidate : pack.files) {
                if (candidate.path.equals(file.linkTarget)) {
                    targetMetadata = candidate;
                    break;
                }
            }
            if (targetMetadata == null || !"regular".equals(targetMetadata.type) ||
                    !"rootfs".equals(targetMetadata.componentId) ||
                    targetMetadata.mode != file.mode) {
                throw new IOException("Hardlink target metadata is missing or invalid: " + file.path);
            }

            try {
                Os.link(source.getAbsolutePath(), destination.getAbsolutePath());
            } catch (ErrnoException linkError) {
                // Hardlinks are an optimization only. If the Android filesystem rejects
                // link(2), materialize an independent copy and verify it against the
                // target regular file's metadata, not the short hardlink-path payload.
                MessageDigest digest;
                try {
                    digest = MessageDigest.getInstance("SHA-256");
                } catch (NoSuchAlgorithmException unavailable) {
                    throw new IOException("SHA-256 is unavailable while restoring a rootfs hardlink.",
                            unavailable);
                }
                long copied = 0L;
                try (InputStream input = new FileInputStream(source);
                     FileOutputStream output = new FileOutputStream(destination, false)) {
                    byte[] buffer = new byte[64 * 1024];
                    int count;
                    while ((count = input.read(buffer)) != -1) {
                        checkCancelled(progress);
                        copied += count;
                        if (copied > targetMetadata.size) {
                            throw new IOException("Hardlink fallback copy exceeded target file size: "
                                    + file.path);
                        }
                        digest.update(buffer, 0, count);
                        output.write(buffer, 0, count);
                    }
                    output.getFD().sync();
                } catch (IOException copyError) {
                    destination.delete();
                    throw copyError;
                }
                if (copied != targetMetadata.size ||
                        !constantTimeEquals(toHex(digest.digest()), targetMetadata.sha256)) {
                    destination.delete();
                    throw new IOException("Hardlink fallback copy failed target-file verification: "
                            + file.path, linkError);
                }
                chmod(destination, targetMetadata.mode);
            }
        }

        directories.sort((left, right) ->
                Integer.compare(right.path.split("/").length, left.path.split("/").length));
        for (PackFile file : directories) {
            checkCancelled(progress);
            chmod(safeDestination(staging, file.path), file.mode);
        }
        reportProgress(progress, "Runtime files verified and permissions restored",
                totalBytes, totalBytes);
    }

    private static File safeDestination(File staging, String relativePath) throws IOException {
        validateRelativePath(relativePath);
        Path root = staging.getAbsoluteFile().toPath().normalize();
        Path child = root.resolve(relativePath).normalize();
        if (!child.startsWith(root) || child.equals(root)) {
            throw new IOException("Runtime pack path escapes its install directory.");
        }
        return child.toFile();
    }

    private static void ensureSafeParent(File staging, File destination) throws IOException {
        Path root = staging.getAbsoluteFile().toPath().normalize();
        Path parent = destination.getAbsoluteFile().toPath().normalize().getParent();
        if (parent == null || !parent.startsWith(root)) {
            throw new IOException("Runtime object parent escapes the install directory.");
        }
        Path current = root;
        for (Path segment : root.relativize(parent)) {
            current = current.resolve(segment);
            if (Files.isSymbolicLink(current)) {
                throw new IOException("Archive attempts to extract through a symbolic-link parent.");
            }
            if (Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.isDirectory(current, LinkOption.NOFOLLOW_LINKS)) {
                    throw new IOException("Runtime object parent is not a directory.");
                }
            } else {
                Files.createDirectory(current);
            }
        }
    }

    private static void verifyPayload(ZipFile zip, ZipEntry entry, PackFile file)
            throws IOException, NoSuchAlgorithmException {
        byte[] payload;
        try (InputStream input = zip.getInputStream(entry)) {
            payload = readLimitedBytes(input, 1);
        }
        verifyBytes(payload, file);
    }

    private static void verifyBytes(byte[] payload, PackFile file)
            throws IOException, NoSuchAlgorithmException {
        if (payload.length != file.size ||
                !constantTimeEquals(toHex(MessageDigest.getInstance("SHA-256").digest(payload)),
                        file.sha256)) {
            throw new IOException("Runtime object checksum verification failed: " + file.path);
        }
    }

    private static byte[] readLimitedBytes(InputStream input, int maxBytes) throws IOException {
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[1024];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (output.size() + count > maxBytes) {
                throw new IOException("Filesystem link payload exceeds the safety limit.");
            }
            output.write(buffer, 0, count);
        }
        return output.toByteArray();
    }

    private static void chmod(File file, int mode) throws IOException {
        try {
            Os.chmod(file.getAbsolutePath(), mode & 0777);
        } catch (ErrnoException error) {
            throw new IOException("Cannot restore Linux permission bits: " + file.getPath(), error);
        }
    }

    private static void requireElfMachine(File file, int expectedMachine, String message)
            throws IOException {
        byte[] header = new byte[20];
        try (FileInputStream input = new FileInputStream(file)) {
            int offset = 0;
            while (offset < header.length) {
                int count = input.read(header, offset, header.length - offset);
                if (count < 0) break;
                offset += count;
            }
        }
        int machine = header[18] & 0xff | ((header[19] & 0xff) << 8);
        if (header[0] != 0x7f || header[1] != 'E' || header[2] != 'L' ||
                header[3] != 'F' || header[4] != 2 || header[5] != 1 ||
                machine != expectedMachine) {
            throw new IOException(message);
        }
    }

    private static void validateRootfsSymlinkTarget(String objectPath, String target)
            throws IOException {
        if (!objectPath.startsWith("rootfs/")) {
            throw new IOException("Rootfs symlink has an invalid object path.");
        }
        String guestPath = objectPath.substring("rootfs/".length());
        int separator = guestPath.lastIndexOf('/');
        String parent = target.startsWith("/") || separator < 0
                ? "" : guestPath.substring(0, separator + 1);
        String candidate = target.startsWith("/") ? target.substring(1) : parent + target;
        int depth = 0;
        for (String segment : candidate.split("/", -1)) {
            if (segment.isEmpty() || ".".equals(segment)) continue;
            if ("..".equals(segment)) {
                if (depth == 0) {
                    throw new IOException("Rootfs symlink escapes the guest filesystem.");
                }
                depth--;
            } else {
                depth++;
            }
        }
    }

    private static String validateRelativePath(String path) throws IOException {
        if (path == null || path.isEmpty() || path.startsWith("/") ||
                path.indexOf('\\') >= 0 ||
                path.indexOf('\0') >= 0 || !path.equals(path.trim())) {
            throw new IOException("Unsafe runtime pack path.");
        }
        boolean guestRootfsPath = path.startsWith("rootfs/");
        String[] segments = path.split("/", -1);
        for (String segment : segments) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                throw new IOException("Unsafe runtime pack path.");
            }
            // Linux guest package names may contain ':' (for example :arm64),
            // but host paths and Windows drive-qualified segments are never valid.
            if (segment.matches("^[A-Za-z]:.*$") ||
                    (!guestRootfsPath && segment.indexOf(':') >= 0)) {
                throw new IOException("Unsafe runtime pack path.");
            }
        }
        return path;
    }

    private static File checkedChild(File root, String relativePath) throws IOException {
        File child = new File(root, relativePath);
        String prefix = root.getCanonicalPath() + File.separator;
        if (!child.getCanonicalPath().startsWith(prefix)) {
            throw new IOException("Runtime pack path escapes its destination.");
        }
        return child;
    }

    private static String readUtf8Limited(InputStream input, int maxBytes) throws IOException {
        java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        int total = 0;
        while ((count = input.read(buffer)) != -1) {
            total += count;
            if (total > maxBytes) throw new IOException("Runtime pack manifest is too large.");
            output.write(buffer, 0, count);
        }
        return new String(output.toByteArray(), StandardCharsets.UTF_8);
    }

    private static String toHex(byte[] bytes) {
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) builder.append(String.format(Locale.ROOT, "%02x", value & 0xff));
        return builder.toString();
    }

    private static boolean constantTimeEquals(String left, String right) {
        return MessageDigest.isEqual(left.getBytes(StandardCharsets.US_ASCII),
                right.getBytes(StandardCharsets.US_ASCII));
    }

    private static void deleteRecursively(File file) {
        if (file == null || (!file.exists() && !Files.isSymbolicLink(file.toPath()))) return;
        if (!Files.isSymbolicLink(file.toPath()) && file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) deleteRecursively(child);
            }
        }
        file.delete();
    }
}
