package com.framework.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Per-user settings for the standalone app, stored in the user's own profile:
 *   %USERPROFILE%\.qa-agentic-studio\settings.json   (override folder with QA_STUDIO_HOME)
 *
 * Holds the active project, recently used projects and the last LLM selection.
 * API keys are kept per provider in the same file (readable only from this Windows account);
 * users who prefer not to store keys can use GEMINI_API_KEY / OPENAI_API_KEY environment variables instead.
 */
@Service
public class AppSettings {

    private static final int MAX_RECENT = 10;
    private final ObjectMapper json = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private final Path file;
    private Map<String, Object> data;

    public AppSettings() {
        this.file = home().resolve("settings.json");
        this.data = load();
    }

    /** App data folder, e.g. C:\Users\<user>\.qa-agentic-studio */
    public static Path home() {
        String override = System.getenv("QA_STUDIO_HOME");
        Path dir = override != null && !override.isBlank()
                ? Paths.get(override.trim())
                : Paths.get(System.getProperty("user.home"), ".qa-agentic-studio");
        try {
            Files.createDirectories(dir);
        } catch (Exception ignored) {
            // reported later when something is written
        }
        return dir;
    }

    // ------------------------------------------------------------------ projects

    public synchronized String getActiveProject() {
        Object p = data.get("activeProject");
        return p == null ? "" : p.toString();
    }

    @SuppressWarnings("unchecked")
    public synchronized List<String> getRecentProjects() {
        Object r = data.get("recentProjects");
        return r instanceof List<?> l ? new ArrayList<>((List<String>) l) : new ArrayList<>();
    }

    public synchronized void setActiveProject(String path) {
        String normalized = Paths.get(path).toAbsolutePath().normalize().toString();
        data.put("activeProject", normalized);
        List<String> recent = getRecentProjects();
        recent.removeIf(p -> p.equalsIgnoreCase(normalized));
        recent.add(0, normalized);
        while (recent.size() > MAX_RECENT) recent.remove(recent.size() - 1);
        data.put("recentProjects", recent);
        save();
    }

    // ------------------------------------------------------------------ LLM

    @SuppressWarnings("unchecked")
    public synchronized Map<String, Object> getLlm() {
        Object l = data.get("llm");
        return l instanceof Map<?, ?> m ? new LinkedHashMap<>((Map<String, Object>) m) : new LinkedHashMap<>();
    }

    /** Saves provider/model/baseUrl/temperature and the key for that provider. */
    @SuppressWarnings("unchecked")
    public synchronized void saveLlm(String provider, String modelName, String apiKey, String baseUrl, double temperature,
                                     boolean ragEnabled, String embeddingSource, boolean claudeReadAccess) {
        Map<String, Object> llm = getLlm();
        llm.put("ragEnabled", ragEnabled);
        llm.put("embeddingSource", embeddingSource);
        llm.put("claudeReadAccess", claudeReadAccess);
        llm.put("provider", provider);
        llm.put("modelName", modelName);
        llm.put("baseUrl", baseUrl);
        llm.put("temperature", temperature);
        Map<String, Object> keys = llm.get("apiKeys") instanceof Map<?, ?> k
                ? new LinkedHashMap<>((Map<String, Object>) k) : new LinkedHashMap<>();
        if (apiKey != null && !apiKey.isBlank()) {
            keys.put(provider, apiKey);
        }
        llm.put("apiKeys", keys);
        data.put("llm", llm);
        save();
    }

    /** Stored key for a provider, or "" */
    @SuppressWarnings("unchecked")
    public synchronized String getApiKey(String provider) {
        Object k = getLlm().get("apiKeys");
        if (k instanceof Map<?, ?> m && m.get(provider) != null) {
            return m.get(provider).toString();
        }
        return "";
    }

    // ------------------------------------------------------------------ review

    /** Show new files (not only changes to existing ones) in the review/edit dialog before saving. */
    public synchronized boolean isReviewNewFiles() {
        return Boolean.parseBoolean(String.valueOf(data.getOrDefault("reviewNewFiles", "false")));
    }

    public synchronized void setReviewNewFiles(boolean value) {
        data.put("reviewNewFiles", value);
        save();
    }

    // ------------------------------------------------------------------ persistence

    @SuppressWarnings("unchecked")
    private Map<String, Object> load() {
        try {
            if (Files.exists(file)) {
                return new LinkedHashMap<>(json.readValue(file.toFile(), Map.class));
            }
        } catch (Exception e) {
            System.err.println("[SETTINGS] Could not read " + file + ", starting fresh: " + e.getMessage());
        }
        return new LinkedHashMap<>();
    }

    private void save() {
        try {
            Files.createDirectories(file.getParent());
            json.writeValue(file.toFile(), data);
        } catch (Exception e) {
            System.err.println("[SETTINGS] Could not save " + file + ": " + e.getMessage());
        }
    }
}
