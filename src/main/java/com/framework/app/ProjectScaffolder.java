package com.framework.app;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;

/**
 * Creates a new, ready-to-run Selenium + TestNG + ExtentReports Maven project from the
 * template bundled in the JAR (src/main/resources/project-template). The agents then
 * generate manual tests, locators, Page Objects and TestNG classes into it.
 */
public final class ProjectScaffolder {

    private static final String TEMPLATE_ROOT = "project-template/";

    /** Template files: resource path -> path inside the new project. */
    private static final Map<String, String> FILES = Map.ofEntries(
            Map.entry("pom.xml", "pom.xml"),
            Map.entry("testng.xml", "testng.xml"),
            Map.entry("README.md", "README.md"),
            Map.entry("gitignore.txt", ".gitignore"),
            Map.entry("manual-tests/.gitkeep", "manual-tests/.gitkeep"),
            Map.entry("src/main/java/utils/LocatorReader.java", "src/main/java/utils/LocatorReader.java"),
            Map.entry("src/test/java/base/BaseTest.java", "src/test/java/base/BaseTest.java"),
            Map.entry("src/test/java/listeners/ExtentTestListener.java", "src/test/java/listeners/ExtentTestListener.java"),
            Map.entry("src/test/java/reporting/ExtentManager.java", "src/test/java/reporting/ExtentManager.java"),
            Map.entry("src/test/resources/repository.xml", "src/test/resources/repository.xml")
    );

    /** Folders created empty so the agents and the file explorer find them. */
    private static final List<String> FOLDERS = List.of(
            "src/main/java/pages", "src/test/java/tests", "manual-tests");

    private ProjectScaffolder() {
    }

    /**
     * @param parentFolder folder that will contain the project, e.g. C:\QA
     * @param projectName  display name, e.g. "Swag Labs"
     * @param appUrl       application under test (optional, written to README)
     * @return absolute path of the created project
     */
    public static Path create(String parentFolder, String projectName, String appUrl) throws Exception {
        if (parentFolder == null || parentFolder.isBlank()) {
            throw new IllegalStateException("Choose the folder where the project should be created.");
        }
        if (projectName == null || projectName.isBlank()) {
            throw new IllegalStateException("Enter a project name.");
        }
        String folderName = projectName.trim().replaceAll("[^A-Za-z0-9._-]+", "-").replaceAll("^-+|-+$", "");
        String artifactId = folderName.toLowerCase();
        Path project = Paths.get(parentFolder.trim(), folderName).toAbsolutePath().normalize();

        if (Files.exists(project.resolve("pom.xml"))) {
            throw new IllegalStateException("A project already exists at " + project + ". Use 'Open existing project' instead.");
        }
        Files.createDirectories(project);

        for (Map.Entry<String, String> f : FILES.entrySet()) {
            String content = readTemplate(f.getKey())
                    .replace("${projectName}", projectName.trim())
                    .replace("${artifactId}", artifactId.isBlank() ? "qa-tests" : artifactId)
                    .replace("${appUrl}", appUrl == null || appUrl.isBlank() ? "(not set)" : appUrl.trim());
            Path target = project.resolve(f.getValue());
            Files.createDirectories(target.getParent());
            Files.writeString(target, content, StandardCharsets.UTF_8);
        }
        for (String dir : FOLDERS) {
            Files.createDirectories(project.resolve(dir));
        }
        return project;
    }

    /** True if the folder looks like a project this tool can work with. */
    public static boolean isProject(String path) {
        return path != null && !path.isBlank() && Files.exists(Paths.get(path, "pom.xml"));
    }

    private static String readTemplate(String name) throws Exception {
        try (InputStream in = ProjectScaffolder.class.getClassLoader().getResourceAsStream(TEMPLATE_ROOT + name)) {
            if (in == null) {
                throw new IllegalStateException("Template file missing from the application: " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
