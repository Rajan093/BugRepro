package io.bugrepro.store;

import com.fasterxml.jackson.core.type.TypeReference;
import io.bugrepro.util.Json;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * API keys and the custom provider URL, saved in a JSON file inside the data volume so they survive restarts.
 * Keys are never logged and never returned unmasked.
 */
public final class SettingsStore {

    private final Path file;
    private final Map<String, String> values = new LinkedHashMap<>();

    public SettingsStore(Path dataDir) {
        this.file = dataDir.resolve("settings.json");
        load();
    }

    private synchronized void load() {
        try {
            if (Files.exists(file)) {
                values.putAll(Json.MAPPER.readValue(Files.readString(file), new TypeReference<Map<String, String>>() {}));
            }
        } catch (Exception ignored) {
            // start empty
        }
    }

    private synchronized void save() {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, Json.write(values));
            try {
                Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
            } catch (Exception ignored) {
                // not a POSIX file system
            }
        } catch (Exception e) {
            throw new IllegalStateException("could not save settings: " + e.getMessage());
        }
    }

    /** Stored key, else the matching environment variable (e.g. DEEPSEEK_API_KEY). */
    public synchronized String key(String provider) {
        String v = values.get("key." + provider);
        if (v != null && !v.isBlank()) return v;
        String env = System.getenv(provider.toUpperCase() + "_API_KEY");
        return env == null || env.isBlank() ? null : env;
    }

    public synchronized void setKey(String provider, String key) {
        values.put("key." + provider, key);
        save();
    }

    public synchronized void removeKey(String provider) {
        values.remove("key." + provider);
        save();
    }

    public synchronized String get(String name) { return values.get(name); }

    public synchronized void set(String name, String value) {
        if (value == null || value.isBlank()) values.remove(name);
        else values.put(name, value);
        save();
    }

    public static String mask(String key) {
        if (key == null || key.isBlank()) return null;
        return key.length() <= 8 ? "••••" : key.substring(0, 3) + "••••" + key.substring(key.length() - 4);
    }
}
