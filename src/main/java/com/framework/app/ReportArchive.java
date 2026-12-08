package com.framework.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Keeps the Extent report of every test run, filed by date, so past runs can be viewed or downloaded any time:
 *   <project>/reports/2026-12-01/ExtentReport_14-05-12.html
 *   <project>/reports/history.json   (date, time, selection, exit code, passed/failed/skipped per run)
 * Stored outside target/ so 'mvn clean' never deletes them.
 */
public final class ReportArchive {

    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("HH-mm-ss");
    private static final DateTimeFormatter SHOW_TIME = DateTimeFormatter.ofPattern("HH:mm:ss");
    /** "2026-12-01/ExtentReport_14-05-12.html" (dated) or "ExtentReport_2026-11-30_14-05-12.html" (older flat files). */
    private static final Pattern NAME = Pattern.compile("(\\d{4}-\\d{2}-\\d{2}/)?ExtentReport_[0-9_-]+\\.html");
    private static final Pattern COUNTS = Pattern.compile(
            "Tests run:\\s*(\\d+),\\s*Failures:\\s*(\\d+),\\s*Errors:\\s*(\\d+),\\s*Skipped:\\s*(\\d+)");

    private ReportArchive() {
    }

    public static Path latestReport(String projectPath) {
        return Paths.get(projectPath, "target", "extent-reports", "ExtentReport.html");
    }

    public static Path reportsDir(String projectPath) {
        return Paths.get(projectPath, "reports");
    }

    /**
     * Copies the latest report into reports/<date>/ and records the run.
     * @param selection what was run, e.g. "All tests" or "Tags: smoke, login | 2 tests"
     * @return the history entry, or null if the run produced no report
     */
    public static synchronized Map<String, Object> archive(String projectPath, int exitCode, String mavenOutput,
                                                           String selection) throws Exception {
        Path latest = latestReport(projectPath);
        if (!Files.exists(latest)) {
            return null;
        }
        LocalDateTime now = LocalDateTime.now();
        String day = now.format(DAY);
        String name = day + "/ExtentReport_" + now.format(FILE_TIME) + ".html";
        Path target = reportsDir(projectPath).resolve(name);
        Files.createDirectories(target.getParent());
        Files.copy(latest, target, StandardCopyOption.REPLACE_EXISTING);

        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("name", name);
        entry.put("date", day);
        entry.put("time", now.format(SHOW_TIME));
        entry.put("selection", selection == null || selection.isBlank() ? "All tests" : selection);
        entry.put("exitCode", exitCode);
        // Surefire prints a line per class and a total; the last match is the total
        Matcher m = COUNTS.matcher(mavenOutput == null ? "" : mavenOutput);
        String[] last = null;
        while (m.find()) last = new String[]{m.group(1), m.group(2), m.group(3), m.group(4)};
        if (last != null) {
            int run = Integer.parseInt(last[0]), fail = Integer.parseInt(last[1]),
                err = Integer.parseInt(last[2]), skip = Integer.parseInt(last[3]);
            entry.put("total", run);
            entry.put("passed", run - fail - err - skip);
            entry.put("failed", fail + err);
            entry.put("skipped", skip);
        }

        List<Map<String, Object>> history = history(projectPath);
        history.add(0, entry);
        JSON.writeValue(reportsDir(projectPath).resolve("history.json").toFile(), history);
        return entry;
    }

    /** Runs, newest first; only entries whose report file still exists. Older entries get a "date" if missing. */
    @SuppressWarnings("unchecked")
    public static synchronized List<Map<String, Object>> history(String projectPath) {
        Path file = reportsDir(projectPath).resolve("history.json");
        List<Map<String, Object>> out = new ArrayList<>();
        try {
            if (Files.exists(file)) {
                for (Object o : JSON.readValue(file.toFile(), List.class)) {
                    Map<String, Object> e = (Map<String, Object>) o;
                    String name = String.valueOf(e.get("name"));
                    if (!Files.exists(reportsDir(projectPath).resolve(name))) continue;
                    if (e.get("date") == null) {
                        // older flat entries: "ExtentReport_2026-11-30_14-05-12.html", time "2026-11-30 14:05:12"
                        String t = String.valueOf(e.getOrDefault("time", ""));
                        e.put("date", t.length() >= 10 ? t.substring(0, 10) : "older");
                        if (t.length() > 11) e.put("time", t.substring(11));
                    }
                    e.putIfAbsent("selection", "All tests");
                    out.add(e);
                }
            }
        } catch (Exception e) {
            System.err.println("[REPORTS] Could not read history: " + e.getMessage());
        }
        return out;
    }

    /** Resolves an archived report by name, or the latest run when name is blank. Rejects anything else. */
    public static Path resolve(String projectPath, String name) {
        if (name == null || name.isBlank() || "latest".equalsIgnoreCase(name)) {
            return latestReport(projectPath);
        }
        String n = name.replace("\\", "/");
        if (!NAME.matcher(n).matches()) {
            throw new IllegalStateException("Unknown report: " + name);
        }
        return reportsDir(projectPath).resolve(n);
    }

    /** File name to offer when downloading, e.g. "ExtentReport_2026-12-01_14-05-12.html". */
    public static String downloadName(String projectPath, String name) {
        if (name == null || name.isBlank() || "latest".equalsIgnoreCase(name)) {
            return "ExtentReport_" + Paths.get(projectPath).getFileName() + "_latest.html";
        }
        String n = name.replace("\\", "/");
        int slash = n.indexOf('/');
        return slash > 0 ? "ExtentReport_" + n.substring(0, slash) + "_" + n.substring(n.lastIndexOf('_') + 1) : n;
    }
}
