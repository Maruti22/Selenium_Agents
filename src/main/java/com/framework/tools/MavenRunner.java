package com.framework.tools;

import com.framework.app.AppSettings;

import java.io.File;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Runs Maven for generated test projects on any machine.
 *
 * Maven is resolved in this order:
 *   1. MAVEN_HOME / M2_HOME environment variable
 *   2. 'mvn' on the PATH
 *   3. a private copy downloaded once into %USERPROFILE%\.qa-agentic-studio\maven
 * JAVA_HOME for Maven is set to the JDK that runs this app (a JDK, not a JRE, is required to compile).
 */
public final class MavenRunner {

    private static final String MAVEN_VERSION = "3.9.9";
    private static final String MAVEN_URL = "https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/"
            + MAVEN_VERSION + "/apache-maven-" + MAVEN_VERSION + "-bin.zip";

    private static final boolean IS_WINDOWS = System.getProperty("os.name").toLowerCase().contains("win");
    private static volatile String resolvedMaven;

    private MavenRunner() {
    }

    public record Result(int exitCode, String output) {
    }

    /** Runs e.g. run(projectPath, 30, "test-compile") and returns exit code + combined output. */
    public static Result run(String projectPath, long timeoutMinutes, String... goals) throws Exception {
        if (!Files.exists(Paths.get(projectPath, "pom.xml"))) {
            throw new IllegalStateException("No pom.xml in " + projectPath + ". Select or create a project first.");
        }
        List<String> cmd = new ArrayList<>();
        String mvn = mavenExecutable();
        if (IS_WINDOWS) {
            cmd.add("cmd.exe");
            cmd.add("/c");
        }
        cmd.add(mvn);
        cmd.add("-B");                 // batch mode: no colours / prompts
        cmd.addAll(List.of(goals));

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(new File(projectPath));
        pb.redirectErrorStream(true);
        String jdk = jdkHome();
        if (jdk != null) {
            pb.environment().put("JAVA_HOME", jdk);
        }

        Path log = Files.createTempFile("qa-studio-mvn-", ".log");
        pb.redirectOutput(log.toFile());
        try {
            Process p = pb.start();
            if (!p.waitFor(timeoutMinutes, TimeUnit.MINUTES)) {
                p.destroyForcibly();
                return new Result(-1, Files.readString(log) + "\n[Maven timed out after " + timeoutMinutes + " min]");
            }
            return new Result(p.exitValue(), Files.readString(log, StandardCharsets.UTF_8));
        } finally {
            Files.deleteIfExists(log);
        }
    }

    /** Short description for the UI / diagnostics. */
    public static String describe() {
        try {
            return "Maven: " + mavenExecutable() + " | JDK: " + (jdkHome() == null ? "NOT FOUND (install JDK 17+)" : jdkHome());
        } catch (Exception e) {
            return "Maven: not available (" + e.getMessage() + ")";
        }
    }

    // ------------------------------------------------------------------ resolution

    private static synchronized String mavenExecutable() throws Exception {
        if (resolvedMaven != null) {
            return resolvedMaven;
        }
        String bin = IS_WINDOWS ? "mvn.cmd" : "mvn";

        for (String env : List.of("MAVEN_HOME", "M2_HOME")) {
            String home = System.getenv(env);
            if (home != null && Files.exists(Paths.get(home, "bin", bin))) {
                return resolvedMaven = Paths.get(home, "bin", bin).toString();
            }
        }
        if (worksOnPath(bin)) {
            return resolvedMaven = bin;
        }
        Path privateMaven = AppSettings.home().resolve("maven").resolve("apache-maven-" + MAVEN_VERSION);
        Path privateBin = privateMaven.resolve("bin").resolve(bin);
        if (!Files.exists(privateBin)) {
            downloadMaven(privateMaven.getParent());
        }
        if (!IS_WINDOWS) {
            privateBin.toFile().setExecutable(true);
        }
        return resolvedMaven = privateBin.toString();
    }

    private static boolean worksOnPath(String bin) {
        try {
            ProcessBuilder pb = IS_WINDOWS
                    ? new ProcessBuilder("cmd.exe", "/c", bin, "-v")
                    : new ProcessBuilder(bin, "-v");
            pb.redirectErrorStream(true);
            String jdk = jdkHome();
            if (jdk != null) pb.environment().put("JAVA_HOME", jdk);
            Process p = pb.start();
            p.getInputStream().readAllBytes();
            return p.waitFor(30, TimeUnit.SECONDS) && p.exitValue() == 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static void downloadMaven(Path targetDir) throws Exception {
        AgentActivityLog.log("Maven not found on this machine. Downloading Maven " + MAVEN_VERSION + " (one time, ~9 MB)...");
        Files.createDirectories(targetDir);
        Path zip = Files.createTempFile("apache-maven-", ".zip");
        try {
            HttpClient http = HttpClient.newBuilder()
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .connectTimeout(Duration.ofSeconds(20))
                    .build();
            HttpResponse<Path> res = http.send(
                    HttpRequest.newBuilder(URI.create(MAVEN_URL)).timeout(Duration.ofMinutes(5)).GET().build(),
                    HttpResponse.BodyHandlers.ofFile(zip));
            if (res.statusCode() != 200) {
                throw new IllegalStateException("Maven download failed (HTTP " + res.statusCode() + "). "
                        + "Install Maven manually or set MAVEN_HOME.");
            }
            try (InputStream in = Files.newInputStream(zip); ZipInputStream zin = new ZipInputStream(in)) {
                ZipEntry e;
                while ((e = zin.getNextEntry()) != null) {
                    Path out = targetDir.resolve(e.getName()).normalize();
                    if (!out.startsWith(targetDir)) continue; // zip-slip guard
                    if (e.isDirectory()) {
                        Files.createDirectories(out);
                    } else {
                        Files.createDirectories(out.getParent());
                        Files.copy(zin, out, StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
            AgentActivityLog.log("Maven " + MAVEN_VERSION + " installed in " + targetDir);
        } finally {
            Files.deleteIfExists(zip);
        }
    }

    /** The JDK running this app, if it can compile (has javac). */
    private static String jdkHome() {
        Path home = Paths.get(System.getProperty("java.home"));
        String javac = IS_WINDOWS ? "javac.exe" : "javac";
        if (Files.exists(home.resolve("bin").resolve(javac))) {
            return home.toString();
        }
        String env = System.getenv("JAVA_HOME");
        if (env != null && Files.exists(Paths.get(env, "bin", javac))) {
            return env;
        }
        return null;
    }
}
