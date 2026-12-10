package com.suisuisui.nex;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Winlator-style container profiles.
 *
 * Runtime binaries/rootfs are shared by the app. Each profile owns an independent
 * Wine prefix and execution configuration. Removing a profile never deletes its prefix.
 */
public final class ContainerManager {
    private static final String PREFS = "nex_containers_v1";
    private static final String KEY_PROFILES = "profiles";
    private static final String KEY_ACTIVE = "active_id";

    public static final class Profile {
        public final String id;
        public final String name;
        public final String prefixPath;
        public final String box64Preset;
        public final String graphicsDriver;
        public final String dxWrapper;
        public final String audioDriver;
        public final int width;
        public final int height;
        public final String environment;

        private Profile(JSONObject value) {
            id = value.optString("id", "");
            name = value.optString("name", "Container");
            prefixPath = value.optString("prefix", "");
            box64Preset = value.optString("box64", "BALANCED");
            graphicsDriver = value.optString("graphics", "AUTO");
            dxWrapper = value.optString("dx", "AUTO");
            audioDriver = value.optString("audio", "PULSE");
            int storedWidth = value.optInt("width", 1280);
            int storedHeight = value.optInt("height", 720);
            if ((storedWidth == 0 && storedHeight == 0) ||
                    (storedWidth == 1280 && storedHeight == 720) ||
                    (storedWidth == 1024 && storedHeight == 768) ||
                    (storedWidth == 960 && storedHeight == 540)) {
                width = storedWidth;
                height = storedHeight;
            } else {
                width = 1280;
                height = 720;
            }
            environment = value.optString("environment", "");
        }

        public int box64MaxCpu() {
            switch (box64Preset) {
                case "STABILITY": return 2;
                case "PERFORMANCE": return 6;
                case "BALANCED":
                default: return 4;
            }
        }

        JSONObject toJson() throws JSONException {
            JSONObject value = new JSONObject();
            value.put("id", id);
            value.put("name", name);
            value.put("prefix", prefixPath);
            value.put("box64", box64Preset);
            value.put("graphics", graphicsDriver);
            value.put("dx", dxWrapper);
            value.put("audio", audioDriver);
            value.put("width", width);
            value.put("height", height);
            value.put("environment", environment);
            return value;
        }
    }

    private final Context context;
    private final SharedPreferences preferences;

    public ContainerManager(Context context) {
        this.context = context.getApplicationContext();
        this.preferences = this.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        ensureDefault();
    }

    private synchronized JSONArray readProfiles() {
        try {
            return new JSONArray(preferences.getString(KEY_PROFILES, "[]"));
        } catch (JSONException error) {
            return new JSONArray();
        }
    }

    private synchronized void writeProfiles(JSONArray values) {
        preferences.edit().putString(KEY_PROFILES, values.toString()).apply();
    }

    private void ensureDefault() {
        if (!list().isEmpty()) return;
        create("Default");
    }

    public synchronized List<Profile> list() {
        JSONArray values = readProfiles();
        ArrayList<Profile> result = new ArrayList<>();
        for (int i = 0; i < values.length(); i++) {
            JSONObject item = values.optJSONObject(i);
            if (item == null) continue;
            Profile profile = new Profile(item);
            if (!profile.id.isEmpty() && !profile.prefixPath.isEmpty()) result.add(profile);
        }
        return Collections.unmodifiableList(result);
    }

    public synchronized Profile getActive() {
        String activeId = preferences.getString(KEY_ACTIVE, "");
        for (Profile profile : list()) {
            if (profile.id.equals(activeId)) return profile;
        }
        List<Profile> profiles = list();
        if (profiles.isEmpty()) {
            ensureDefault();
            profiles = list();
        }
        Profile fallback = profiles.get(0);
        setActive(fallback.id);
        return fallback;
    }

    public synchronized Profile create(String requestedName) {
        String name = requestedName == null ? "" : requestedName.trim();
        if (name.isEmpty()) name = "Container " + (list().size() + 1);
        if (name.length() > 40) name = name.substring(0, 40);
        String id = "ctr-" + Long.toString(System.currentTimeMillis(), 36) +
                "-" + Integer.toHexString(name.toLowerCase(Locale.ROOT).hashCode());
        File prefix = new File(context.getFilesDir(), "containers/" + id + "/prefix");
        if (!prefix.exists() && !prefix.mkdirs()) return null;
        JSONObject item = new JSONObject();
        try {
            item.put("id", id);
            item.put("name", name);
            item.put("prefix", prefix.getAbsolutePath());
            item.put("box64", "BALANCED");
            item.put("graphics", "AUTO");
            item.put("dx", "AUTO");
            item.put("audio", "PULSE");
            item.put("width", 1280);
            item.put("height", 720);
            item.put("environment", "");
            JSONArray values = readProfiles();
            values.put(item);
            writeProfiles(values);
            setActive(id);
            return new Profile(item);
        } catch (JSONException error) {
            return null;
        }
    }

    public synchronized boolean updateSettings(
            String id, String requestedName, String box64Preset,
            int width, int height) {
        String name = requestedName == null ? "" : requestedName.trim();
        if (name.isEmpty() || name.length() > 40) return false;
        if (!"STABILITY".equals(box64Preset) &&
                !"BALANCED".equals(box64Preset) &&
                !"PERFORMANCE".equals(box64Preset)) return false;
        boolean validResolution =
                (width == 0 && height == 0) ||
                (width == 1280 && height == 720) ||
                (width == 1024 && height == 768) ||
                (width == 960 && height == 540);
        if (!validResolution) return false;

        JSONArray values = readProfiles();
        for (int i = 0; i < values.length(); i++) {
            JSONObject item = values.optJSONObject(i);
            if (item == null || !id.equals(item.optString("id", ""))) continue;
            try {
                item.put("name", name);
                item.put("box64", box64Preset);
                item.put("width", width);
                item.put("height", height);
                writeProfiles(values);
                return true;
            } catch (JSONException error) {
                return false;
            }
        }
        return false;
    }

    public synchronized boolean setActive(String id) {
        if (id == null) return false;
        for (Profile profile : list()) {
            if (profile.id.equals(id)) {
                preferences.edit().putString(KEY_ACTIVE, id).apply();
                return true;
            }
        }
        return false;
    }

    /** Delete metadata only. Prefix data is intentionally retained for safe recovery. */
    public synchronized boolean remove(String id) {
        List<Profile> current = list();
        if (current.size() <= 1 || id == null) return false;
        JSONArray kept = new JSONArray();
        boolean removed = false;
        for (Profile profile : current) {
            if (profile.id.equals(id)) {
                removed = true;
                continue;
            }
            try { kept.put(profile.toJson()); } catch (JSONException ignored) { }
        }
        if (!removed) return false;
        writeProfiles(kept);
        if (id.equals(preferences.getString(KEY_ACTIVE, ""))) {
            setActive(list().get(0).id);
        }
        return true;
    }
}
