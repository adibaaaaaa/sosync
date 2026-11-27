package sosync.service;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Settings come from environment variables first, then sosync.properties next to the app.
 * See sosync.example.properties for every option.
 */
public class Config {

    private final Properties file = new Properties();

    public Config(Path propertiesFile) {
        if (Files.exists(propertiesFile)) {
            try (Reader r = Files.newBufferedReader(propertiesFile, StandardCharsets.UTF_8)) {
                file.load(r);
                System.out.println("[config] loaded " + propertiesFile.toAbsolutePath());
            } catch (IOException e) {
                System.err.println("[config] could not read " + propertiesFile + ": " + e.getMessage());
            }
        }
    }

    public String get(String key, String def) {
        String env = System.getenv(key);
        if (env != null && !env.isBlank()) return env.trim();
        String v = file.getProperty(key);
        return v == null || v.isBlank() ? def : v.trim();
    }

    public int getInt(String key, int def) {
        try { return Integer.parseInt(get(key, String.valueOf(def))); }
        catch (NumberFormatException e) { return def; }
    }

    public boolean getBool(String key, boolean def) {
        return Boolean.parseBoolean(get(key, String.valueOf(def)));
    }
}
