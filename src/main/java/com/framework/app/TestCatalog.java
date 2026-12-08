package com.framework.app;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Reads TestNG test classes in src/test/java and lists every @Test method with its tags (TestNG "groups").
 * Also builds a TestNG suite file that runs only the selected tags / methods, and can add tags to
 * methods that have none ("auto-tag").
 *
 * Tag convention used by the generator:
 *   groups = {"login", "smoke", "positive", "TC_LOGIN_001"}
 *            feature   type      kind        manual test case id
 */
public final class TestCatalog {

    public record TestCase(String id, String className, String file, String method, String description,
                           List<String> tags, boolean enabled) {
    }

    /** @Test or @Test(...) followed (possibly after other annotations) by a public void method. */
    private static final Pattern METHOD = Pattern.compile(
            "@Test\\b(\\s*\\((?:[^()\"]|\"(?:\\\\.|[^\"\\\\])*\")*\\))?"
            + "(\\s*(?:@\\w+(?:\\s*\\([^)]*\\))?\\s*)*)"
            + "public\\s+void\\s+(\\w+)\\s*\\(");
    private static final Pattern CLASS_LEVEL = Pattern.compile(
            "@Test\\s*\\(((?:[^()\"]|\"(?:\\\\.|[^\"\\\\])*\")*)\\)\\s*(?:@\\w+(?:\\([^)]*\\))?\\s*)*public\\s+(?:final\\s+)?class");
    private static final Pattern GROUPS = Pattern.compile("groups\\s*=\\s*(\\{[^}]*\\}|\"[^\"]*\")");
    private static final Pattern QUOTED = Pattern.compile("\"((?:\\\\.|[^\"\\\\])*)\"");
    private static final Pattern DESCRIPTION = Pattern.compile("description\\s*=\\s*\"((?:\\\\.|[^\"\\\\])*)\"");
    private static final Pattern DISABLED = Pattern.compile("enabled\\s*=\\s*false");
    private static final Pattern PACKAGE = Pattern.compile("^\\s*package\\s+([\\w.]+)\\s*;", Pattern.MULTILINE);
    private static final Pattern CLASS_NAME = Pattern.compile("public\\s+(?:final\\s+)?class\\s+(\\w+)");
    private static final Pattern LISTENER = Pattern.compile("<listener\\s+class-name\\s*=\\s*\"([^\"]+)\"");

    public static final String SELECTION_SUITE = "target/qa-studio-selection.xml";

    private TestCatalog() {
    }

    // ------------------------------------------------------------------ scan

    public static List<TestCase> scan(String projectPath) throws Exception {
        Path root = Paths.get(projectPath, "src", "test", "java");
        List<TestCase> out = new ArrayList<>();
        if (!Files.exists(root)) {
            return out;
        }
        List<Path> files;
        try (Stream<Path> s = Files.walk(root)) {
            files = s.filter(p -> p.toString().endsWith(".java")).sorted().toList();
        }
        for (Path f : files) {
            String src = Files.readString(f, StandardCharsets.UTF_8);
            if (!src.contains("@Test")) continue;
            Matcher cn = CLASS_NAME.matcher(src);
            if (!cn.find()) continue;
            Matcher pk = PACKAGE.matcher(src);
            String fqcn = (pk.find() ? pk.group(1) + "." : "") + cn.group(1);
            String rel = Paths.get(projectPath).relativize(f).toString().replace("\\", "/");

            List<String> classTags = new ArrayList<>();
            Matcher cl = CLASS_LEVEL.matcher(src);
            if (cl.find()) classTags.addAll(groupsOf(cl.group(1)));

            Matcher m = METHOD.matcher(src);
            while (m.find()) {
                String args = m.group(1) == null ? "" : m.group(1);
                Set<String> tags = new LinkedHashSet<>(classTags);
                tags.addAll(groupsOf(args));
                Matcher d = DESCRIPTION.matcher(args);
                String desc = d.find() ? d.group(1).replace("\\\"", "\"") : "";
                String method = m.group(3);
                out.add(new TestCase(fqcn + "#" + method, fqcn, rel, method, desc,
                        new ArrayList<>(tags), !DISABLED.matcher(args).find()));
            }
        }
        return out;
    }

    /** tag -> number of tests carrying it, sorted by name. */
    public static Map<String, Integer> tagCounts(List<TestCase> tests) {
        Map<String, Integer> counts = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (TestCase t : tests) {
            for (String tag : t.tags()) counts.merge(tag, 1, Integer::sum);
        }
        return counts;
    }

    private static List<String> groupsOf(String annotationArgs) {
        List<String> tags = new ArrayList<>();
        Matcher g = GROUPS.matcher(annotationArgs == null ? "" : annotationArgs);
        if (g.find()) {
            Matcher q = QUOTED.matcher(g.group(1));
            while (q.find()) {
                String t = q.group(1).trim();
                if (!t.isEmpty()) tags.add(t);
            }
        }
        return tags;
    }

    // ------------------------------------------------------------------ selection suite

    /**
     * Writes target/qa-studio-selection.xml that runs every test matching ANY selected tag
     * or explicitly selected test id ("pkg.Class#method"). Returns the selected tests.
     */
    public static List<TestCase> writeSelectionSuite(String projectPath, List<String> tags, List<String> testIds) throws Exception {
        List<TestCase> all = scan(projectPath);
        Set<String> tagSet = new LinkedHashSet<>();
        if (tags != null) tags.forEach(t -> tagSet.add(t.toLowerCase()));
        Set<String> ids = testIds == null ? Set.of() : new LinkedHashSet<>(testIds);

        List<TestCase> selected = new ArrayList<>();
        for (TestCase t : all) {
            if (!t.enabled()) continue;
            boolean byTag = t.tags().stream().anyMatch(x -> tagSet.contains(x.toLowerCase()));
            if (byTag || ids.contains(t.id())) selected.add(t);
        }
        if (selected.isEmpty()) {
            throw new IllegalStateException("No enabled tests match the selected tags/tests.");
        }

        // Keep the listeners registered in the project's testng.xml (Extent report, screenshots)
        List<String> listeners = new ArrayList<>();
        Path testng = Paths.get(projectPath, "testng.xml");
        if (Files.exists(testng)) {
            Matcher l = LISTENER.matcher(Files.readString(testng));
            while (l.find()) listeners.add(l.group(1));
        }
        if (listeners.isEmpty()) listeners.add("listeners.ExtentTestListener");

        Map<String, List<String>> byClass = new LinkedHashMap<>();
        for (TestCase t : selected) byClass.computeIfAbsent(t.className(), k -> new ArrayList<>()).add(t.method());

        StringBuilder xml = new StringBuilder();
        xml.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
           .append("<!DOCTYPE suite SYSTEM \"https://testng.org/testng-1.0.dtd\">\n")
           .append("<!-- Generated by QA Agentic Studio for a selective run. Do not edit. -->\n")
           .append("<suite name=\"Selected Tests\">\n  <listeners>\n");
        for (String l : listeners) xml.append("    <listener class-name=\"").append(esc(l)).append("\"/>\n");
        xml.append("  </listeners>\n  <test name=\"Selected Tests\">\n    <classes>\n");
        for (Map.Entry<String, List<String>> e : byClass.entrySet()) {
            xml.append("      <class name=\"").append(esc(e.getKey())).append("\">\n        <methods>\n");
            for (String m : e.getValue()) xml.append("          <include name=\"").append(esc(m)).append("\"/>\n");
            xml.append("        </methods>\n      </class>\n");
        }
        xml.append("    </classes>\n  </test>\n</suite>\n");

        Path out = Paths.get(projectPath, SELECTION_SUITE);
        Files.createDirectories(out.getParent());
        Files.writeString(out, xml.toString(), StandardCharsets.UTF_8);
        return selected;
    }

    /**
     * Makes the project's pom read the suite file from a property, so a run can pass
     * -DsuiteXml=target/qa-studio-selection.xml. Upgrades older poms once. Returns false if it cannot.
     */
    public static boolean ensureSuiteProperty(String projectPath) throws Exception {
        Path pom = Paths.get(projectPath, "pom.xml");
        String s = Files.readString(pom, StandardCharsets.UTF_8);
        if (s.contains("${suiteXml}")) return true;

        Pattern fixed = Pattern.compile("<suiteXmlFile>\\s*testng\\.xml\\s*</suiteXmlFile>");
        if (!fixed.matcher(s).find() || !s.contains("<properties>")) return false;

        s = fixed.matcher(s).replaceFirst("<suiteXmlFile>\\${suiteXml}</suiteXmlFile>");
        s = s.replaceFirst("<properties>",
                "<properties>\n\t\t<!-- default suite; QA Agentic Studio passes -DsuiteXml=... for selective runs -->\n\t\t<suiteXml>testng.xml</suiteXml>");
        Files.writeString(pom, s, StandardCharsets.UTF_8);
        return true;
    }

    // ------------------------------------------------------------------ auto-tag

    /**
     * Adds groups = {"<feature>", "regression"} to every @Test method that has no groups yet.
     * Feature tag comes from the class name (LoginTests -> "login", CartPageTest -> "cart").
     * Returns file -> number of methods tagged.
     */
    public static Map<String, Integer> autoTag(String projectPath) throws Exception {
        Map<String, Integer> changed = new LinkedHashMap<>();
        Path root = Paths.get(projectPath, "src", "test", "java");
        if (!Files.exists(root)) return changed;
        List<Path> files;
        try (Stream<Path> s = Files.walk(root)) {
            files = s.filter(p -> p.toString().endsWith(".java")).toList();
        }
        for (Path f : files) {
            String src = Files.readString(f, StandardCharsets.UTF_8);
            if (!src.contains("@Test")) continue;
            Matcher cn = CLASS_NAME.matcher(src);
            if (!cn.find()) continue;
            Matcher cl = CLASS_LEVEL.matcher(src);
            if (cl.find() && !groupsOf(cl.group(1)).isEmpty()) continue; // class-level tags already apply

            String feature = cn.group(1).replaceAll("(?i)(Page)?Tests?$", "").replaceAll("([a-z])([A-Z])", "$1_$2").toLowerCase();
            if (feature.isBlank()) feature = "general";
            String groups = "groups = {\"" + feature + "\", \"regression\"}";

            StringBuilder sb = new StringBuilder(src);
            List<int[]> edits = new ArrayList<>();       // [start, end] of the "@Test(...)" part
            Matcher m = METHOD.matcher(src);
            while (m.find()) {
                String args = m.group(1) == null ? "" : m.group(1);
                if (GROUPS.matcher(args).find()) continue;
                int start = m.start();
                int end = m.group(1) == null ? m.start() + "@Test".length() : m.end(1);
                edits.add(new int[]{start, end});
            }
            if (edits.isEmpty()) continue;
            for (int i = edits.size() - 1; i >= 0; i--) {
                int[] e = edits.get(i);
                String annotation = src.substring(e[0], e[1]);
                String replacement;
                int paren = annotation.indexOf('(');
                if (paren < 0) {
                    replacement = "@Test(" + groups + ")";
                } else {
                    String inner = annotation.substring(paren + 1, annotation.lastIndexOf(')')).trim();
                    replacement = "@Test(" + groups + (inner.isEmpty() ? "" : ", " + inner) + ")";
                }
                sb.replace(e[0], e[1], replacement);
            }
            Files.writeString(f, sb.toString(), StandardCharsets.UTF_8);
            changed.put(Paths.get(projectPath).relativize(f).toString().replace("\\", "/"), edits.size());
        }
        return changed;
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;");
    }
}
