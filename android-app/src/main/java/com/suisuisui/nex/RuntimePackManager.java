package com.suisuisui.nex;

import android.content.Context;
import android.net.Uri;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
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
    private static final int FORMAT_VERSION = 1;
    private static final long MAX_ARCHIVE_BYTES = 2L * 1024L * 1024L * 1024L;
    private static final long MAX_FILE_BYTES = 1024L * 1024L * 1024L;
    private static final long MAX_EXPANDED_BYTES = 3L * 1024L * 1024L * 1024L;
    private static final int MAX_MANIFEST_BYTES = 256 * 1024;
    private static final Pattern SHA256 = Pattern.compile("^[0-9a-fA-F]{64}$");
    private static final Pattern PACK_ID = Pattern.compile("^[a-z0-9][a-z0-9._-]{1,63}$");
    private static final Pattern VERSION = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9.+_-]{0,63}$");

    private RuntimePackManager() {}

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

        PackFile(String path, long size, String sha256, boolean executable, String componentId) {
            this.path = path;
            this.size = size;
            this.sha256 = sha256;
            this.executable = executable;
            this.componentId = componentId;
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
        if (context == null || archiveUri == null) {
            throw new IllegalArgumentException("Runtime pack source is missing.");
        }
        if (trustedArchiveSha256 == null ||
                !SHA256.matcher(trustedArchiveSha256.trim()).matches()) {
            throw new SecurityException(
                    "Enter the 64-character SHA-256 published separately with the trusted release.");
        }

        File cachedArchive = File.createTempFile("nex-runtime-pack-", ".zip",
                context.getCacheDir());
        File staging = null;
        try {
            String actualArchiveHash = copyUriAndHash(context, archiveUri, cachedArchive);
            if (!constantTimeEquals(actualArchiveHash,
                    trustedArchiveSha256.trim().toLowerCase(Locale.ROOT))) {
                throw new SecurityException(
                        "Archive SHA-256 does not match the trusted release digest.");
            }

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
                String rootPath = runtimeRoot.getCanonicalPath() + File.separator;
                File target = new File(runtimeRoot, pack.id + "-" + pack.version);
                if (target.exists()) {
                    throw new IOException("This runtime pack version is already installed.");
                }

                staging = File.createTempFile("nex-install-", ".tmp", runtimeRoot);
                if (!staging.delete() || !staging.mkdir()) {
                    throw new IOException("Cannot create runtime installation staging directory.");
                }
                extractAndVerify(zip, entries, pack, staging, rootPath);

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

                if (!staging.renameTo(target)) {
                    throw new IOException("Atomic runtime pack installation could not be completed.");
                }
                staging = null;
                return new InstalledPack(
                        pack.id, pack.version, target,
                        checkedChild(target, proot.entrypoint),
                        checkedChild(target, "rootfs"),
                        checkedChild(target, box64.entrypoint),
                        checkedChild(target, wine.entrypoint),
                        pack.files.size());
            }
        } catch (NoSuchAlgorithmException error) {
            throw new IOException("SHA-256 is unavailable on this Android device.", error);
        } finally {
            if (staging != null) deleteRecursively(staging);
            if (cachedArchive.exists()) cachedArchive.delete();
        }
    }

    private static String copyUriAndHash(Context context, Uri uri, File destination)
            throws IOException, NoSuchAlgorithmException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        long total = 0L;
        try (InputStream input = context.getContentResolver().openInputStream(uri);
             FileOutputStream output = new FileOutputStream(destination, false)) {
            if (input == null) throw new IOException("Cannot open selected runtime pack.");
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                total += count;
                if (total > MAX_ARCHIVE_BYTES) {
                    throw new IOException("Runtime pack archive exceeds the 2 GiB safety limit.");
                }
                digest.update(buffer, 0, count);
                output.write(buffer, 0, count);
            }
            output.getFD().sync();
        }
        return toHex(digest.digest());
    }

    private static Map<String, ZipEntry> enumerateAndValidateEntries(ZipFile zip)
            throws IOException {
        Map<String, ZipEntry> entries = new HashMap<>();
        Enumeration<? extends ZipEntry> enumeration = zip.entries();
        while (enumeration.hasMoreElements()) {
            ZipEntry entry = enumeration.nextElement();
            String name = entry.getName();
            String normalized = entry.isDirectory() && name.endsWith("/")
                    ? name.substring(0, name.length() - 1) : name;
            validateRelativePath(normalized);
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
                if (size <= 0L || size > MAX_FILE_BYTES || !SHA256.matcher(checksum).matches() ||
                        !(fileJson.opt("executable") instanceof Boolean)) {
                    throw new IOException("Invalid runtime file record: " + path);
                }
                totalBytes += size;
                if (totalBytes > MAX_EXPANDED_BYTES) {
                    throw new IOException("Runtime pack exceeds the 3 GiB expanded-size limit.");
                }
                PackFile file = new PackFile(path, size, checksum,
                        fileJson.getBoolean("executable"), id);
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
                        if (file.path.equals(entrypoint) && file.executable) {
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
                if (file.path.equals(entrypoint) && file.executable) {
                    foundExecutable = true;
                    break;
                }
            }
            if (!foundExecutable) {
                throw new IOException(id + " entrypoint must be an executable file in the rootfs component.");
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
                String directory = name.substring(0, name.length() - 1) + "/";
                boolean used = false;
                for (String path : declared) {
                    if (path.startsWith(directory)) {
                        used = true;
                        break;
                    }
                }
                if (!used) throw new IOException("Undeclared directory in runtime pack: " + name);
            } else if (!"manifest.json".equals(name) && !declared.contains(name)) {
                throw new IOException("Undeclared file in runtime pack: " + name);
            }
        }
        for (PackFile file : pack.files) {
            ZipEntry entry = entries.get(file.path);
            if (entry == null || entry.isDirectory() || entry.getSize() != file.size) {
                throw new IOException("Runtime pack file is missing or has the wrong size: " +
                        file.path);
            }
        }
    }

    private static void extractAndVerify(ZipFile zip, Map<String, ZipEntry> entries,
                                         Pack pack, File staging, String runtimeRootPrefix)
            throws IOException, NoSuchAlgorithmException {
        String stagingPrefix = staging.getCanonicalPath() + File.separator;
        for (PackFile file : pack.files) {
            File destination = checkedChild(staging, file.path);
            String destinationPath = destination.getCanonicalPath();
            if (!destinationPath.startsWith(stagingPrefix) ||
                    !destinationPath.startsWith(runtimeRootPrefix)) {
                throw new IOException("Runtime pack path escaped the private install directory.");
            }
            File parent = destination.getParentFile();
            if (!parent.exists() && !parent.mkdirs()) {
                throw new IOException("Cannot create runtime component directory.");
            }
            ZipEntry entry = entries.get(file.path);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            long copied = 0L;
            try (InputStream input = zip.getInputStream(entry);
                 FileOutputStream output = new FileOutputStream(destination, false)) {
                byte[] buffer = new byte[64 * 1024];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    copied += count;
                    if (copied > file.size) {
                        throw new IOException("Runtime file expanded beyond its declared size.");
                    }
                    digest.update(buffer, 0, count);
                    output.write(buffer, 0, count);
                }
                output.getFD().sync();
            }
            if (copied != file.size || !constantTimeEquals(toHex(digest.digest()), file.sha256)) {
                throw new IOException("Runtime file checksum verification failed: " + file.path);
            }
            if (file.executable && !destination.setExecutable(true, false)) {
                throw new IOException("Cannot set executable permission: " + file.path);
            }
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

    private static String validateRelativePath(String path) throws IOException {
        if (path == null || path.isEmpty() || path.startsWith("/") ||
                path.indexOf('\\') >= 0 || path.indexOf(':') >= 0 ||
                path.indexOf('\0') >= 0 || !path.equals(path.trim())) {
            throw new IOException("Unsafe runtime pack path.");
        }
        String[] segments = path.split("/", -1);
        for (String segment : segments) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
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
        if (file == null || !file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children != null) {
                for (File child : children) deleteRecursively(child);
            }
        }
        file.delete();
    }
}
