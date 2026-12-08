package com.framework.web;

import com.framework.app.AppSettings;
import com.framework.app.ProjectScaffolder;
import com.framework.app.ReportArchive;
import com.framework.app.TestCatalog;
import com.framework.interfaces.LocatorHealerAgent;
import com.framework.interfaces.QaChatAgent;
import com.framework.rag.FrameworkRagService;
import com.framework.tools.AgentActivityLog;
import com.framework.tools.PipelineStatus;
import com.framework.tools.FileApprovalManager;
import com.framework.tools.FrameworkFileTools;
import com.framework.tools.MavenCompileTool;
import com.framework.tools.MavenRunner;
import com.framework.tools.PlaywrightDomTool;
import com.framework.workflow.AutomationPipelineOrchestrator;
import com.framework.workflow.AutomationPipelineOrchestrator.AutomationFrameworkWorkflow;

import dev.langchain4j.memory.ChatMemory;
import dev.langchain4j.memory.chat.MessageWindowChatMemory;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.service.AiServices;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

@RestController
@RequestMapping("/api")
public class FrameworkController {

    private final LlmProviderFactory llm;
    private final AppSettings settings;

    // Chat copilot is rebuilt whenever the active LLM config (or project) changes.
    // Chat history lives here so it survives a model switch.
    private final Map<Object, ChatMemory> chatMemories = new ConcurrentHashMap<>();
    private final Set<String> busyChats = ConcurrentHashMap.newKeySet();
    private QaChatAgent chatAgent;
    private String chatAgentKey;

    public FrameworkController(LlmProviderFactory llm, AppSettings settings) {
        this.llm = llm;
        this.settings = settings;

        // Restore this user's last LLM choice; stored keys are used when switching provider
        llm.setKeyLookup(settings::getApiKey);
        FileApprovalManager.setReviewNewFiles(settings.isReviewNewFiles());
        Map<String, Object> saved = new HashMap<>(settings.getLlm());
        saved.remove("apiKeys");
        if (!saved.isEmpty()) {
            saved.put("apiKey", settings.getApiKey(String.valueOf(saved.getOrDefault("provider", "GEMINI")).toUpperCase()));
            llm.applyConfig(saved);
        }
        // No model is built at startup: the first request builds it from the UI settings
        // (or env vars), so the app starts even before an API key is entered.
    }

    // ------------------------------------------------------------------ LLM settings

    @GetMapping("/llm/config")
    public Map<String, Object> getLlmConfig() {
        return llm.getCurrentConfig();
    }

    @PostMapping("/llm/config")
    public Map<String, Object> updateLlmConfig(@RequestBody Map<String, Object> req) {
        llm.applyConfig(req);
        llm.getChatModel(settings.getActiveProject()); // build now so a bad key / model fails here, not mid-pipeline
        persistLlm();
        return Map.of("status", "UPDATED", "config", llm.getCurrentConfig());
    }

    /** Live list of models available from the chosen provider (Gemini / OpenAI / Ollama / Claude Code). */
    @PostMapping("/llm/models")
    public Map<String, Object> listModels(@RequestBody(required = false) Map<String, Object> req) {
        return llm.listAvailableModels(req == null ? Map.of() : req);
    }

    // ------------------------------------------------------------------ 1. Pipeline

    @PostMapping("/pipeline/run")
    public Map<String, Object> runPipeline(@RequestBody Map<String, Object> req) {
        String projectPath = project(req.get("projectPath"));
        String appUrl = str(req, "appUrl", "");
        String username = str(req, "username", "NONE");
        String password = str(req, "password", "NONE");
        String targetUrls = str(req, "targetUrls", "NONE");
        String userStory = str(req, "userStory", "");

        ChatModel activeModel = model(req, projectPath);
        PipelineStatus.start();   // refuses a second run while one is in progress
        try {
            AgentActivityLog.log("Pipeline started with " + llm.describe());
            FrameworkRagService rag = llm.newRagService(projectPath);

            AutomationFrameworkWorkflow workflow =
                    AutomationPipelineOrchestrator.buildWorkflow(activeModel, projectPath, rag);

            // Argument order must match AutomationFrameworkWorkflow.runPipeline
            String summary = workflow.runPipeline(
                    userStory, projectPath, appUrl, username, password, targetUrls, "PENDING");

            // Stage 6 also covers re-indexing, so new pages / locators are available to the next run and the chat copilot
            PipelineStatus.enter(6);
            rag.indexProjectArtifacts(projectPath);
            PipelineStatus.finish(true, null);
            AgentActivityLog.log("Pipeline finished.");

            return Map.of("status", "COMPLETED", "llm", llm.describe() + " | " + rag.getStatus(), "summary", String.valueOf(summary));
        } catch (RuntimeException e) {
            PipelineStatus.finish(false, e.getMessage());
            throw e;
        }
    }

    /** Live stage states for the "Agent Execution Stages" panel, plus whether this chat session is busy. */
    @GetMapping("/status")
    public Map<String, Object> status(@RequestParam(required = false) String sessionId) {
        return Map.of(
                "pipeline", PipelineStatus.snapshot(),
                "chatBusy", sessionId != null && busyChats.contains(sessionId));
    }

    // ------------------------------------------------------------------ 2. Self-healing

    @PostMapping("/pipeline/heal")
    public Map<String, Object> healLocators(@RequestBody Map<String, Object> req) {
        String projectPath = project(req.get("projectPath"));
        String pageName = str(req, "pageName", "LoginPage");
        String appUrl = str(req, "appUrl", "");

        ChatModel activeModel = model(req, projectPath);
        LocatorHealerAgent healer = AutomationPipelineOrchestrator.buildHealerAgent(activeModel);
        String report = healer.healRepositoryLocators(projectPath, pageName, appUrl);
        return Map.of("status", "HEALED", "llm", llm.describe(), "report", String.valueOf(report));
    }

    // ------------------------------------------------------------------ 3. Chat copilot

    @PostMapping("/chat")
    public Map<String, String> chatWithAgents(@RequestBody Map<String, Object> req) {
        String sessionId = str(req, "sessionId", "default-session");
        String projectPath = project(req.get("projectPath"));
        String message = str(req, "message", "");

        // One message at a time per chat session: the copilot must finish before it accepts the next one
        if (!busyChats.add(sessionId)) {
            throw new IllegalStateException("The copilot is still working on your previous message. Please wait for its reply.");
        }
        try {
            AgentActivityLog.log("Copilot received: " + (message.length() > 80 ? message.substring(0, 80) + "..." : message));
            ChatModel activeModel = model(req, projectPath);
            String reply = getChatAgent(activeModel, projectPath).chat(sessionId, projectPath, message);
            AgentActivityLog.log("Copilot replied.");
            return Map.of("reply", String.valueOf(reply), "llm", llm.describe());
        } finally {
            busyChats.remove(sessionId);
        }
    }

    private synchronized QaChatAgent getChatAgent(ChatModel activeModel, String projectPath) {
        String key = llm.getVersion() + "|" + projectPath + "|" + System.identityHashCode(activeModel);
        if (chatAgent == null || !key.equals(chatAgentKey)) {
            FrameworkRagService rag = llm.newRagService(projectPath);
            rag.indexProjectArtifacts(projectPath);

            chatAgent = AiServices.builder(QaChatAgent.class)
                    .chatModel(activeModel)
                    .chatMemoryProvider(id -> chatMemories.computeIfAbsent(id, k -> MessageWindowChatMemory.withMaxMessages(20)))
                    .tools(new FrameworkFileTools(), new PlaywrightDomTool(), new MavenCompileTool())
                    .contentRetriever(rag.createContentRetriever())
                    .build();
            chatAgentKey = key;
            System.out.println("[CHAT] Copilot rebuilt with " + llm.describe());
        }
        return chatAgent;
    }

    // ------------------------------------------------------------------ 4-5. Files

    @GetMapping("/files")
    public List<String> listArtifacts(@RequestParam(required = false) String projectPath) throws IOException {
        List<String> folders = List.of("manual-tests", "src/test/resources", "src/main/java/pages", "src/test/java/tests");
        List<String> files = new ArrayList<>();
        Path root = Paths.get(project(projectPath));

        for (String folder : folders) {
            Path dir = root.resolve(folder);
            if (Files.exists(dir)) {
                try (Stream<Path> stream = Files.walk(dir)) {
                    stream.filter(Files::isRegularFile)
                          .map(p -> root.relativize(p).toString().replace("\\", "/"))
                          .forEach(files::add);
                }
            }
        }
        return files;
    }

    @GetMapping("/files/content")
    public Map<String, String> readArtifact(
            @RequestParam(required = false) String projectPath,
            @RequestParam String relativePath) throws IOException {
        Path root = Paths.get(project(projectPath)).toAbsolutePath().normalize();
        Path file = root.resolve(relativePath).normalize();
        if (!file.startsWith(root)) {
            throw new IllegalStateException("Only files inside the active project can be opened.");
        }
        return Map.of("path", relativePath, "content", Files.exists(file) ? Files.readString(file) : "File not found.");
    }

    // ------------------------------------------------------------------ 6-7. Test run & report

    @PostMapping("/tests/run")
    public Map<String, Object> runTestSuite(@RequestBody Map<String, Object> req) throws Exception {
        String projectPath = project(req.get("projectPath"));
        List<String> tags = strings(req.get("tags"));
        List<String> tests = strings(req.get("tests"));

        MavenRunner.Result r;
        String selection;
        if (tags.isEmpty() && tests.isEmpty()) {
            selection = "All tests";
            AgentActivityLog.log("Running all tests (testng.xml) in " + projectPath);
            r = MavenRunner.run(projectPath, 60, "test");
        } else {
            if (!TestCatalog.ensureSuiteProperty(projectPath)) {
                throw new IllegalStateException("pom.xml does not reference testng.xml in maven-surefire-plugin, "
                        + "so a selective run is not possible. Add <suiteXmlFile>${suiteXml}</suiteXmlFile> and "
                        + "<suiteXml>testng.xml</suiteXml> under <properties>.");
            }
            List<TestCatalog.TestCase> selected = TestCatalog.writeSelectionSuite(projectPath, tags, tests);
            selection = (tags.isEmpty() ? "" : "Tags: " + String.join(", ", tags) + " | ")
                    + (tests.isEmpty() ? "" : tests.size() + " picked test(s) | ")
                    + selected.size() + " test(s) run";
            AgentActivityLog.log("Running " + selected.size() + " selected test(s): " + selection);
            r = MavenRunner.run(projectPath, 60, "test", "-DsuiteXml=" + TestCatalog.SELECTION_SUITE);
        }
        AgentActivityLog.log("mvn test finished with exit code " + r.exitCode());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("exitCode", r.exitCode());
        result.put("output", r.output());
        result.put("selection", selection);
        Map<String, Object> archived = ReportArchive.archive(projectPath, r.exitCode(), r.output(), selection);
        if (archived != null) {
            result.put("report", archived);
            AgentActivityLog.log("Report saved: reports/" + archived.get("name"));
        }
        return result;
    }

    @GetMapping(value = "/report", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<Resource> viewExtentReport(@RequestParam(required = false) String projectPath,
                                                     @RequestParam(required = false) String name) {
        Path report = ReportArchive.resolve(project(projectPath), name);
        if (!Files.exists(report)) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok(new FileSystemResource(report));
    }

    // ------------------------------------------------------------------ Projects (per user)

    @GetMapping("/projects")
    public Map<String, Object> projects() {
        String active = settings.getActiveProject();
        List<Map<String, Object>> recent = new ArrayList<>();
        for (String p : settings.getRecentProjects()) {
            recent.add(Map.of("path", p, "valid", ProjectScaffolder.isProject(p)));
        }
        return Map.of(
                "active", active,
                "activeValid", ProjectScaffolder.isProject(active),
                "recent", recent,
                "defaultParent", Paths.get(System.getProperty("user.home"), "QA-Projects").toString(),
                "environment", MavenRunner.describe());
    }

    @PostMapping("/projects/create")
    public Map<String, Object> createProject(@RequestBody Map<String, Object> req) throws Exception {
        Path created = ProjectScaffolder.create(
                str(req, "parentFolder", ""), str(req, "name", ""), str(req, "appUrl", ""));
        settings.setActiveProject(created.toString());
        AgentActivityLog.log("Created project " + created);
        return Map.of("status", "CREATED", "active", settings.getActiveProject());
    }

    @PostMapping("/projects/open")
    public Map<String, Object> openProject(@RequestBody Map<String, Object> req) {
        String path = str(req, "path", "");
        if (!ProjectScaffolder.isProject(path)) {
            throw new IllegalStateException("No pom.xml found in '" + path + "'. Pick a project folder or create a new project.");
        }
        settings.setActiveProject(path);
        return Map.of("status", "OPENED", "active", settings.getActiveProject());
    }

    /** Requested project if given (and remembered as active), otherwise this user's active project. */
    private String project(Object requested) {
        String path = requested == null ? "" : requested.toString().trim();
        if (!path.isBlank()) {
            if (!ProjectScaffolder.isProject(path)) {
                throw new IllegalStateException("No pom.xml found in '" + path + "'. Create or open a project in the Projects tab.");
            }
            if (!path.equalsIgnoreCase(settings.getActiveProject())) {
                settings.setActiveProject(path);
            }
            return settings.getActiveProject();
        }
        String active = settings.getActiveProject();
        if (!ProjectScaffolder.isProject(active)) {
            throw new IllegalStateException("No project selected. Create or open one in the Projects tab first.");
        }
        return active;
    }

    /** Applies the UI's llmConfig, remembers it for this user, returns the shared model. */
    private ChatModel model(Map<String, Object> req, String projectPath) {
        ChatModel m = llm.buildFromRequest(req, projectPath);
        persistLlm();
        return m;
    }

    private void persistLlm() {
        var c = llm.getConfig();
        settings.saveLlm(c.provider(), c.modelName(), c.apiKey(), c.baseUrl(), c.temperature(), c.ragEnabled(),
                c.embeddingSource(), c.claudeReadAccess());
    }

    // ------------------------------------------------------------------ Live activity feed

    @GetMapping("/activity")
    public Map<String, Object> activity(@RequestParam(defaultValue = "0") long after) {
        return Map.of("entries", AgentActivityLog.since(after), "lastSeq", AgentActivityLog.lastSeq());
    }

    // ------------------------------------------------------------------ Approvals

    @GetMapping("/approvals")
    public List<FileApprovalManager.PendingChange> getPendingApprovals() {
        return FileApprovalManager.getAllPending();
    }

    /**
     * Approve / reject a pending file change. Optional JSON body {"content": "..."} saves the user's
     * edited version instead of the agent's proposal.
     */
    @PostMapping("/approvals/{id}")
    public Map<String, Object> resolveApproval(@PathVariable String id, @RequestParam boolean approve,
                                               @RequestBody(required = false) Map<String, Object> body) {
        String edited = body == null || body.get("content") == null ? null : body.get("content").toString();
        FileApprovalManager.PendingChange pending = FileApprovalManager.getPending(id);
        if (approve && edited != null && pending != null) {
            if (edited.isBlank()) {
                throw new IllegalStateException("The edited file is empty. Restore the proposal or reject the change.");
            }
            if (FrameworkFileTools.isXml(pending.relativeFilePath())) {
                String problem = FrameworkFileTools.xmlProblem(edited);
                if (problem != null) {
                    throw new IllegalStateException("Your edit is not well-formed XML: " + problem);
                }
            }
        }
        boolean found = FileApprovalManager.resolve(id, approve, edited);
        return Map.of("resolved", found, "approved", approve);
    }

    // ------------------------------------------------------------------ Test catalog & tags

    /** All @Test methods with their tags (TestNG groups), plus tag counts, for the Test Runner selection. */
    @GetMapping("/tests/catalog")
    public Map<String, Object> testCatalog(@RequestParam(required = false) String projectPath) throws Exception {
        List<TestCatalog.TestCase> tests = TestCatalog.scan(project(projectPath));
        List<Map<String, Object>> tags = new ArrayList<>();
        TestCatalog.tagCounts(tests).forEach((tag, count) -> tags.add(Map.of("tag", tag, "count", count)));
        long untagged = tests.stream().filter(t -> t.tags().isEmpty()).count();
        return Map.of("tests", tests, "tags", tags, "untagged", untagged);
    }

    /** Adds {"<feature>", "regression"} tags to every @Test method that has none. */
    @PostMapping("/tests/auto-tag")
    public Map<String, Object> autoTag(@RequestBody(required = false) Map<String, Object> req) throws Exception {
        String projectPath = project(req == null ? null : req.get("projectPath"));
        Map<String, Integer> changed = TestCatalog.autoTag(projectPath);
        int total = changed.values().stream().mapToInt(Integer::intValue).sum();
        AgentActivityLog.log("Auto-tagged " + total + " test method(s) in " + changed.size() + " file(s)");
        return Map.of("tagged", total, "files", changed);
    }

    /** Opens the project's reports folder in Windows Explorer / Finder. */
    @PostMapping("/reports/open-folder")
    public Map<String, Object> openReportsFolder(@RequestBody(required = false) Map<String, Object> req) throws Exception {
        Path dir = ReportArchive.reportsDir(project(req == null ? null : req.get("projectPath")));
        Files.createDirectories(dir);
        if (System.getProperty("os.name").toLowerCase().contains("win")) {
            new ProcessBuilder("explorer.exe", dir.toAbsolutePath().toString()).start();
        } else if (java.awt.Desktop.isDesktopSupported()) {
            java.awt.Desktop.getDesktop().open(dir.toFile());
        }
        return Map.of("opened", dir.toAbsolutePath().toString());
    }

    private static List<String> strings(Object value) {
        List<String> out = new ArrayList<>();
        if (value instanceof Collection<?> c) {
            for (Object o : c) if (o != null && !o.toString().isBlank()) out.add(o.toString().trim());
        }
        return out;
    }

    @GetMapping("/review-settings")
    public Map<String, Object> reviewSettings() {
        return Map.of("reviewNewFiles", FileApprovalManager.isReviewNewFiles());
    }

    @PostMapping("/review-settings")
    public Map<String, Object> updateReviewSettings(@RequestBody Map<String, Object> req) {
        boolean value = Boolean.parseBoolean(String.valueOf(req.getOrDefault("reviewNewFiles", "false")));
        FileApprovalManager.setReviewNewFiles(value);
        settings.setReviewNewFiles(value);
        return Map.of("reviewNewFiles", value);
    }

    // ------------------------------------------------------------------ Extent report history & download

    @GetMapping("/reports")
    public Map<String, Object> reportHistory(@RequestParam(required = false) String projectPath) {
        String project = project(projectPath);
        return Map.of(
                "latestExists", Files.exists(ReportArchive.latestReport(project)),
                "history", ReportArchive.history(project));
    }

    /** Downloads a report as an .html file. name = archived report name, or empty for the latest run. */
    @GetMapping("/reports/download")
    public ResponseEntity<Resource> downloadReport(@RequestParam(required = false) String projectPath,
                                                   @RequestParam(required = false) String name) {
        String project = project(projectPath);
        Path report = ReportArchive.resolve(project, name);
        if (!Files.exists(report)) {
            return ResponseEntity.notFound().build();
        }
        String fileName = ReportArchive.downloadName(project, name);
        return ResponseEntity.ok()
                .header("Content-Disposition", "attachment; filename=\"" + fileName + "\"")
                .contentType(MediaType.TEXT_HTML)
                .body(new FileSystemResource(report));
    }

    // ------------------------------------------------------------------ Errors -> readable JSON for the UI

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, Object>> handleConfigError(IllegalStateException e) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Map.of("status", "ERROR", "error", String.valueOf(e.getMessage())));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleError(Exception e) {
        e.printStackTrace();
        AgentActivityLog.log("ERROR: " + e.getClass().getSimpleName() + ": " + e.getMessage());
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Map.of("status", "ERROR", "error", e.getClass().getSimpleName() + ": " + e.getMessage()));
    }

    private static String str(Map<String, Object> req, String key, String fallback) {
        Object v = req == null ? null : req.get(key);
        return v == null || v.toString().isBlank() ? fallback : v.toString().trim();
    }
}
