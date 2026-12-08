package com.framework.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.framework.rag.FrameworkRagService;

import dev.langchain4j.model.chat.ChatModel;
import com.framework.tools.AgentActivityLog;
import dev.langchain4j.model.chat.listener.ChatModelErrorContext;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.listener.ChatModelRequestContext;
import dev.langchain4j.model.chat.listener.ChatModelResponseContext;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.embedding.onnx.allminilml6v2.AllMiniLmL6V2EmbeddingModel;
import dev.langchain4j.model.googleai.GeminiThinkingConfig;
import dev.langchain4j.model.googleai.GoogleAiEmbeddingModel;
import dev.langchain4j.model.googleai.GoogleAiGeminiChatModel;
import dev.langchain4j.model.ollama.OllamaChatModel;
import dev.langchain4j.model.ollama.OllamaEmbeddingModel;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiEmbeddingModel;

import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Single source of truth for the LLM used by EVERY agent in the framework
 * (pipeline agents, self-healer, chat copilot, compile fixer) and for the
 * matching embedding model used by RAG.
 *
 * The UI sends its live settings with every request ("llmConfig"); they are merged
 * into this factory and the ChatModel is rebuilt only when the settings change.
 *
 * Works as a Spring bean (@Service) and also standalone via "new LlmProviderFactory()"
 * for the CLI runners. Initial values come from environment variables:
 *   LLM_PROVIDER   GEMINI | OPENAI | OLLAMA | CLAUDE_CODE   (default GEMINI)
 *   LLM_MODEL      model name                                (default per provider)
 *   LLM_API_KEY    key; falls back to GEMINI_API_KEY / OPENAI_API_KEY per provider
 *   LLM_BASE_URL   Ollama URL, OpenAI-compatible URL or Claude Code proxy URL
 *   LLM_TEMPERATURE                                          (default 0.2)
 *   OLLAMA_NUM_CTX  Ollama context window in tokens (default 16384; Ollama's own default is too small for DOM prompts)
 *   LLM_EMBEDDINGS  LOCAL (built-in all-MiniLM-L6-v2, default) | PROVIDER (same as LLM) | OLLAMA
 *   LLM_CLAUDE_READ_ACCESS  true/false: let Claude Code read project files itself (default true)
 *   OLLAMA_EMBEDDING_MODEL  optional; defaults to nomic-embed-text (run: ollama pull nomic-embed-text)
 */
@Service
public class LlmProviderFactory {

    public static final String GEMINI = "GEMINI";
    public static final String OPENAI = "OPENAI";
    public static final String OLLAMA = "OLLAMA";
    public static final String CLAUDE_CODE = "CLAUDE_CODE";

    private static final String DEFAULT_OLLAMA_URL = "http://localhost:11434";
    private static final String DEFAULT_OPENAI_URL = "https://api.openai.com/v1";
    private static final String GEMINI_MODELS_URL = "https://generativelanguage.googleapis.com/v1beta/models?pageSize=1000";

    /** Immutable snapshot of the active configuration. */
    /** Where RAG embeddings come from. */
    public static final String EMB_LOCAL = "LOCAL";       // built-in all-MiniLM-L6-v2, runs inside the app
    public static final String EMB_PROVIDER = "PROVIDER"; // same provider as the chat LLM
    public static final String EMB_OLLAMA = "OLLAMA";     // local Ollama embedding model

    /** Immutable snapshot of the active configuration. */
    public record LlmConfig(String provider, String modelName, String apiKey, String baseUrl, double temperature,
                            boolean ragEnabled, String embeddingSource, boolean claudeReadAccess) {
        String fingerprint(String projectPath) {
            return provider + "|" + modelName + "|" + baseUrl + "|" + temperature + "|"
                    + Integer.toHexString(Objects.hashCode(apiKey)) + "|" + projectPath + "|" + claudeReadAccess;
        }
    }

    private static AllMiniLmL6V2EmbeddingModel localEmbeddingModel;
    /** Why the built-in model could not start (kept, because Java only reports the real cause once). */
    private static String localEmbeddingError;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final ObjectMapper json = new ObjectMapper();

    private LlmConfig config;
    private long version = 0;

    /** Optional source of saved API keys per provider (the standalone app's user settings). */
    private volatile java.util.function.Function<String, String> keyLookup = p -> "";

    public void setKeyLookup(java.util.function.Function<String, String> lookup) {
        this.keyLookup = lookup == null ? p -> "" : lookup;
    }

    /** Saved key for the provider, else its environment variable. */
    private String keyFor(String provider) {
        String saved = keyLookup.apply(provider);
        return saved != null && !saved.isBlank() ? saved : envKeyFor(provider);
    }

    private ChatModel cachedChatModel;
    private String cachedChatFingerprint;
    private EmbeddingModel cachedEmbeddingModel;
    private String cachedEmbeddingFingerprint;

    public LlmProviderFactory() {
        String provider = normalizeProvider(env("LLM_PROVIDER", GEMINI));
        String model = env("LLM_MODEL", defaultModel(provider));
        String key = env("LLM_API_KEY", "");
        if (key.isBlank()) key = envKeyFor(provider);
        String baseUrl = env("LLM_BASE_URL", OLLAMA.equals(provider) ? DEFAULT_OLLAMA_URL : "");
        double temp = parseDouble(env("LLM_TEMPERATURE", "0.2"), 0.2);
        boolean rag = !"false".equalsIgnoreCase(env("LLM_RAG_ENABLED", "true"));
        String emb = normalizeEmbeddingSource(env("LLM_EMBEDDINGS", EMB_LOCAL));
        boolean claudeRead = !"false".equalsIgnoreCase(env("LLM_CLAUDE_READ_ACCESS", "true"));
        this.config = new LlmConfig(provider, model, key, baseUrl, temp, rag, emb, claudeRead);
    }

    // ------------------------------------------------------------------ configuration

    /** Merges a config map coming from the UI (POST /api/llm/config or "llmConfig" on any request). */
    public synchronized LlmConfig applyConfig(Map<?, ?> cfg) {
        if (cfg == null || cfg.isEmpty()) {
            return config;
        }
        String provider = normalizeProvider(str(cfg.get("provider"), config.provider()));
        boolean providerChanged = !provider.equals(config.provider());

        String model = str(cfg.get("modelName"), "");
        if (model.isBlank()) model = providerChanged ? defaultModel(provider) : config.modelName();

        // Blank key from the UI means "keep the key I already gave you" (the UI never echoes keys back).
        String key = str(cfg.get("apiKey"), "");
        if (key.isBlank()) key = providerChanged ? keyFor(provider) : config.apiKey();

        // Base URL is taken as sent (blank is meaningful: e.g. Claude Code = local CLI).
        String baseUrl = cfg.containsKey("baseUrl") ? str(cfg.get("baseUrl"), "") : config.baseUrl();
        if (OLLAMA.equals(provider) && baseUrl.isBlank()) baseUrl = DEFAULT_OLLAMA_URL;

        double temp = cfg.get("temperature") != null
                ? parseDouble(cfg.get("temperature").toString(), config.temperature())
                : config.temperature();

        // RAG on/off is the user's choice (LLM Settings toggle); it only takes effect if the provider has embeddings
        boolean rag = cfg.get("ragEnabled") != null
                ? Boolean.parseBoolean(cfg.get("ragEnabled").toString())
                : config.ragEnabled();

        String emb = cfg.get("embeddingSource") != null
                ? normalizeEmbeddingSource(cfg.get("embeddingSource").toString())
                : config.embeddingSource();
        boolean claudeRead = cfg.get("claudeReadAccess") != null
                ? Boolean.parseBoolean(cfg.get("claudeReadAccess").toString())
                : config.claudeReadAccess();

        LlmConfig next = new LlmConfig(provider, model.trim(), key.trim(), baseUrl.trim(), temp, rag, emb, claudeRead);
        if (!next.equals(config)) {
            config = next;
            version++;
            System.out.println("[LLM CONFIG] " + describe());
        }
        return config;
    }

    /** Back-compat with the old controller signature. */
    public synchronized void updateConfig(String provider, String modelName, String apiKey, String baseUrl, double temperature) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("provider", provider);
        m.put("modelName", modelName);
        m.put("apiKey", apiKey);
        m.put("baseUrl", baseUrl);
        m.put("temperature", temperature);
        applyConfig(m);
    }

    public synchronized LlmConfig getConfig() {
        return config;
    }

    /** Increments whenever the active configuration changes; lets callers cache agents safely. */
    public synchronized long getVersion() {
        return version;
    }

    public synchronized Map<String, Object> getCurrentConfig() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("provider", config.provider());
        m.put("modelName", config.modelName());
        m.put("hasApiKey", !config.apiKey().isBlank());
        m.put("baseUrl", config.baseUrl());
        m.put("temperature", config.temperature());
        boolean ragSupported = embeddingModelName(config) != null;
        m.put("embeddingModel", embeddingModelName(config));
        m.put("ragSupported", ragSupported);              // provider can embed at all
        m.put("ragEnabled", config.ragEnabled());          // user's toggle
        m.put("ragActive", ragSupported && config.ragEnabled());
        m.put("embeddingSource", config.embeddingSource());
        m.put("localEmbeddingError", localEmbeddingError == null ? "" : localEmbeddingError);
        m.put("claudeReadAccess", config.claudeReadAccess());
        m.put("version", version);
        return m;
    }

    public synchronized String describe() {
        String emb = embeddingModelName(config);
        String rag = !config.ragEnabled() ? "off (turned off in LLM Settings)"
                : emb == null ? "off (not supported by provider)" : emb;
        return "Provider=" + config.provider() + " | Model=" + config.modelName()
                + " | BaseUrl=" + (config.baseUrl().isBlank() ? "(default)" : config.baseUrl())
                + " | RAG=" + rag
                + (CLAUDE_CODE.equals(config.provider())
                    ? " | Claude reads project: " + (config.claudeReadAccess() ? "yes (read-only)" : "no") : "");
    }

    /** Kept for compatibility; prefer getConfig().apiKey(). */
    public synchronized String getApiKey() {
        return config.apiKey();
    }

    // ------------------------------------------------------------------ chat model

    /** Applies the request's llmConfig (if any) and returns the shared ChatModel. */
    @SuppressWarnings("unchecked")
    public ChatModel buildFromRequest(Map<String, Object> reqBody, String projectPath) {
        Object raw = reqBody == null ? null : reqBody.get("llmConfig");
        if (raw instanceof Map<?, ?> cfg) {
            applyConfig(cfg);
        }
        return getChatModel(projectPath);
    }

    /** Returns the ChatModel for the active config, rebuilding it only when the config changed. */
    public synchronized ChatModel getChatModel(String projectPath) {
        String fp = config.fingerprint(projectPath);
        if (cachedChatModel == null || !fp.equals(cachedChatFingerprint)) {
            validate(config);
            cachedChatModel = createChatModel(config, projectPath);
            cachedChatFingerprint = fp;
            System.out.println("[LLM ACTIVE] " + describe());
        }
        return cachedChatModel;
    }

    public synchronized ChatModel buildActiveChatModel(String projectPath) {
        return getChatModel(projectPath);
    }

    private ChatModel createChatModel(LlmConfig c, String projectPath) {
        return switch (c.provider()) {
            case OLLAMA -> OllamaChatModel.builder()
                    .baseUrl(c.baseUrl().isBlank() ? DEFAULT_OLLAMA_URL : c.baseUrl())
                    .modelName(c.modelName())
                    .temperature(c.temperature())
                    .numCtx((int) parseDouble(env("OLLAMA_NUM_CTX", "16384"), 16384))
                    .timeout(Duration.ofMinutes(10))
                    .listeners(List.of(activityListener(c)))
                    .build();

            case OPENAI -> {
                var b = OpenAiChatModel.builder()
                        .apiKey(c.apiKey())
                        .modelName(c.modelName())
                        .temperature(c.temperature())
                        .timeout(Duration.ofSeconds(120))
                        .maxRetries(3)
                        .listeners(List.of(activityListener(c)));
                if (!c.baseUrl().isBlank()) b.baseUrl(c.baseUrl());
                yield b.build();
            }

            case CLAUDE_CODE -> {
                if (isHttp(c.baseUrl()) && !c.baseUrl().contains("11434")) {
                    yield OpenAiChatModel.builder()
                            .baseUrl(c.baseUrl())
                            .apiKey(c.apiKey().isBlank() ? "local-claude-code" : c.apiKey())
                            .modelName(c.modelName())
                            .temperature(c.temperature())
                            .timeout(Duration.ofMinutes(5))
                            .listeners(List.of(activityListener(c)))
                            .build();
                }
                // Local Claude Code CLI: uses your Claude login, no API key. Tools are bridged via a JSON protocol.
                yield new ClaudeCodeCliChatModel("claude", c.modelName(), projectPath, List.of(activityListener(c)),
                        c.claudeReadAccess());
            }

            default -> GoogleAiGeminiChatModel.builder()
                    .apiKey(c.apiKey())
                    .modelName(c.modelName())
                    .thinkingConfig(GeminiThinkingConfig.builder().thinkingLevel("LOW").build())
                    .returnThinking(true)
                    .sendThinking(true)
                    .temperature(c.temperature())
                    .timeout(Duration.ofSeconds(120))
                    .maxRetries(5)
                    .listeners(List.of(geminiFreeTierThrottle(), activityListener(c)))
                    .build();
        };
    }

    /** Reports every LLM call (start, duration, tool calls requested) to the live activity feed. */
    private static ChatModelListener activityListener(LlmConfig c) {
        String label = c.provider() + "/" + c.modelName();
        return new ChatModelListener() {
            @Override
            public void onRequest(ChatModelRequestContext ctx) {
                ctx.attributes().put("startNanos", System.nanoTime());
                com.framework.tools.PipelineStatus.onLlmRequest(ctx.chatRequest().messages());
                AgentActivityLog.log("LLM " + label + " thinking... (" + ctx.chatRequest().messages().size() + " messages in context)");
            }

            @Override
            public void onResponse(ChatModelResponseContext ctx) {
                var ai = ctx.chatResponse().aiMessage();
                String what = ai.hasToolExecutionRequests()
                        ? "requested tool(s): " + ai.toolExecutionRequests().stream()
                                .map(t -> t.name()).reduce((a, b) -> a + ", " + b).orElse("")
                        : "replied with text (" + (ai.text() == null ? 0 : ai.text().length()) + " chars)";
                AgentActivityLog.log("LLM " + label + " " + what + " after " + seconds(ctx.attributes().get("startNanos")) + "s");
            }

            @Override
            public void onError(ChatModelErrorContext ctx) {
                AgentActivityLog.log("LLM " + label + " ERROR: " + ctx.error().getMessage());
            }
        };
    }

    private static long seconds(Object startNanos) {
        return startNanos instanceof Long start ? (System.nanoTime() - start) / 1_000_000_000L : -1;
    }

    /** Keeps Gemini free tier under ~15 requests/minute. */
    private static ChatModelListener geminiFreeTierThrottle() {
        return new ChatModelListener() {
            @Override
            public void onRequest(ChatModelRequestContext ctx) {
                try {
                    Thread.sleep(4500);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
    }

    // ------------------------------------------------------------------ embeddings / RAG

    /**
     * Embedding model from the SAME provider as the chat model, or null when the provider
     * has no embedding API (Claude Code). Null means RAG is switched off for this run.
     */
    public synchronized EmbeddingModel getEmbeddingModel() {
        String name = embeddingModelName(config);
        if (name == null) {
            return null;
        }
        if (EMB_LOCAL.equals(config.embeddingSource())) {
            return localEmbeddings();
        }
        String fp = config.embeddingSource() + "|" + config.provider() + "|" + name + "|" + config.baseUrl()
                + "|" + Integer.toHexString(Objects.hashCode(config.apiKey()));
        if (cachedEmbeddingModel == null || !fp.equals(cachedEmbeddingFingerprint)) {
            if (EMB_OLLAMA.equals(config.embeddingSource())) {
                String url = OLLAMA.equals(config.provider()) && !config.baseUrl().isBlank() ? config.baseUrl() : DEFAULT_OLLAMA_URL;
                cachedEmbeddingModel = OllamaEmbeddingModel.builder()
                        .baseUrl(url)
                        .modelName(name)
                        .timeout(Duration.ofMinutes(2))
                        .build();
            } else {
                cachedEmbeddingModel = switch (config.provider()) {
                    case OLLAMA -> OllamaEmbeddingModel.builder()
                            .baseUrl(config.baseUrl().isBlank() ? DEFAULT_OLLAMA_URL : config.baseUrl())
                            .modelName(name)
                            .timeout(Duration.ofMinutes(2))
                            .build();
                    case OPENAI -> {
                        var b = OpenAiEmbeddingModel.builder().apiKey(config.apiKey()).modelName(name);
                        if (!config.baseUrl().isBlank()) b.baseUrl(config.baseUrl());
                        yield b.build();
                    }
                    default -> GoogleAiEmbeddingModel.builder()
                            .apiKey(config.apiKey())
                            .modelName(name)
                            .build();
                };
            }
            cachedEmbeddingFingerprint = fp;
        }
        return cachedEmbeddingModel;
    }

    /**
     * Built-in embedding model (all-MiniLM-L6-v2, ~25 MB, ONNX). No API key, no network, no extra LLM calls.
     * Returns null (RAG is then skipped) if the native ONNX runtime cannot start on this machine.
     */
    private static synchronized EmbeddingModel localEmbeddings() {
        if (localEmbeddingModel != null) {
            return localEmbeddingModel;
        }
        if (localEmbeddingError != null) {
            return null; // already failed once; don't retry on every request
        }
        try {
            AgentActivityLog.log("Loading built-in embedding model all-MiniLM-L6-v2 (first use only)...");
            localEmbeddingModel = new AllMiniLmL6V2EmbeddingModel();
            AgentActivityLog.log("Built-in embedding model ready.");
            return localEmbeddingModel;
        } catch (Throwable t) { // ExceptionInInitializerError / UnsatisfiedLinkError / NoClassDefFoundError
            localEmbeddingError = rootCause(t);
            System.err.println("[RAG] Built-in embedding model failed to start:");
            t.printStackTrace();
            AgentActivityLog.log("Built-in embeddings unavailable: " + localEmbeddingError);
            return null;
        }
    }

    /** Readable root cause plus a fix hint for the common Windows case. */
    private static String rootCause(Throwable t) {
        Throwable c = t;
        while (c.getCause() != null && c.getCause() != c) c = c.getCause();
        String msg = c.getClass().getSimpleName() + ": " + c.getMessage();
        String lower = String.valueOf(msg).toLowerCase();
        if (lower.contains("onnxruntime") || lower.contains(".dll") || lower.contains("unsatisfiedlink")
                || lower.contains("dynamic link library")) {
            msg += " -> install the Microsoft Visual C++ Redistributable (x64): https://aka.ms/vs/17/release/vc_redist.x64.exe"
                    + " and restart the app, or choose another RAG embeddings option.";
        } else if (lower.contains("tokenizer") || lower.contains("djl")) {
            msg += " -> the tokenizer's native library could not be loaded; check internet/proxy on first run or choose another RAG embeddings option.";
        }
        return msg;
    }

    public static synchronized String getLocalEmbeddingError() {
        return localEmbeddingError;
    }

    /** Builds a RAG service bound to the selected embedding model (each model gets its own index file). */
    public synchronized FrameworkRagService newRagService(String projectPath) {
        if (!config.ragEnabled()) {
            return new FrameworkRagService(projectPath, null, "disabled", "turned off in LLM Settings");
        }
        String name = embeddingModelName(config);
        if (name == null) {
            return new FrameworkRagService(projectPath, null, "disabled",
                    "the LLM provider has no embedding API - choose 'Built-in (local)' embeddings in LLM Settings");
        }
        String indexId = config.embeddingSource() + "-" + (EMB_LOCAL.equals(config.embeddingSource()) ? "" : config.provider() + "-") + name;
        EmbeddingModel em;
        try {
            em = getEmbeddingModel();
        } catch (Throwable t) {
            em = null;
            AgentActivityLog.log("Embedding model could not be created: " + rootCause(t));
        }
        if (em == null) {
            String reason = EMB_LOCAL.equals(config.embeddingSource()) && localEmbeddingError != null
                    ? "built-in embedding model could not start (" + localEmbeddingError + ")"
                    : "embedding model could not be created";
            return new FrameworkRagService(projectPath, null, "disabled", reason);
        }
        return new FrameworkRagService(projectPath, em, indexId);
    }

    /** Embedding model name for the config, or null when not available (Claude Code + 'same as provider'). */
    private static String embeddingModelName(LlmConfig c) {
        return switch (c.embeddingSource()) {
            case EMB_LOCAL -> "all-minilm-l6-v2";
            case EMB_OLLAMA -> env("OLLAMA_EMBEDDING_MODEL", "nomic-embed-text");
            default -> switch (c.provider()) {
                case GEMINI -> "gemini-embedding-001";
                case OPENAI -> "text-embedding-3-small";
                case OLLAMA -> env("OLLAMA_EMBEDDING_MODEL", "nomic-embed-text"); // chat models like qwen2.5-coder cannot embed
                default -> null; // CLAUDE_CODE: no embedding endpoint
            };
        };
    }

    private static String normalizeEmbeddingSource(String s) {
        String v = s == null ? "" : s.trim().toUpperCase();
        return switch (v) {
            case EMB_PROVIDER, EMB_OLLAMA -> v;
            default -> EMB_LOCAL;
        };
    }

    // ------------------------------------------------------------------ live model listing

    /**
     * Queries the provider for the models available right now.
     * Missing apiKey/baseUrl fall back to the saved configuration (or env vars).
     */
    public Map<String, Object> listAvailableModels(Map<?, ?> req) {
        LlmConfig current = getConfig();
        String provider = normalizeProvider(str(req == null ? null : req.get("provider"), current.provider()));
        String key = str(req == null ? null : req.get("apiKey"), "");
        if (key.isBlank()) key = provider.equals(current.provider()) ? current.apiKey() : keyFor(provider);
        String baseUrl = str(req == null ? null : req.get("baseUrl"), "");

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("provider", provider);
        result.put("defaultModel", defaultModel(provider));
        try {
            List<String> models = switch (provider) {
                case GEMINI -> listGeminiModels(key);
                case OPENAI -> listOpenAiModels(key, baseUrl.isBlank() ? DEFAULT_OPENAI_URL : baseUrl);
                case OLLAMA -> listOllamaModels(baseUrl.isBlank() ? DEFAULT_OLLAMA_URL : baseUrl);
                case CLAUDE_CODE -> {
                    if (isHttp(baseUrl) && !baseUrl.contains("11434")) {
                        yield listOpenAiModels(key, baseUrl);
                    }
                    result.put("cliVersion", claudeCliVersion()); // throws with a clear message if the CLI is missing
                    yield List.of("sonnet", "opus", "haiku");
                }
                default -> List.of();
            };
            result.put("models", models);
            result.put("source", CLAUDE_CODE.equals(provider) && !isHttp(baseUrl)
                    ? "Claude Code CLI " + result.get("cliVersion") + ", uses your Claude login, no API key"
                    : "live");
        } catch (Exception e) {
            result.put("models", List.of());
            result.put("error", e.getMessage());
        }
        return result;
    }

    /** Runs 'claude --version' to confirm the local Claude Code CLI is installed and reachable. */
    private static String claudeCliVersion() throws Exception {
        String cli = env("CLAUDE_CODE_CLI", "claude");
        boolean isWin = System.getProperty("os.name").toLowerCase().contains("win");
        ProcessBuilder pb = isWin
                ? new ProcessBuilder("cmd.exe", "/c", cli, "--version")
                : new ProcessBuilder(cli, "--version");
        pb.redirectErrorStream(true);
        Process p = pb.start();
        if (!p.waitFor(20, java.util.concurrent.TimeUnit.SECONDS)) {
            p.destroyForcibly();
            throw new IllegalStateException("'" + cli + " --version' did not respond within 20 s.");
        }
        String out = new String(p.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).trim();
        if (p.exitValue() != 0) {
            throw new IllegalStateException("Claude Code CLI not found or not working (" + out
                    + "). Install it, run 'claude' once to sign in, restart Eclipse, or set CLAUDE_CODE_CLI to its full path.");
        }
        return out.lines().findFirst().orElse(out);
    }

    private List<String> listGeminiModels(String apiKey) throws Exception {
        if (apiKey.isBlank()) throw new IllegalStateException("Gemini API key is required to list models.");
        JsonNode root = getJson(HttpRequest.newBuilder(URI.create(GEMINI_MODELS_URL))
                .header("x-goog-api-key", apiKey));
        List<String> out = new ArrayList<>();
        for (JsonNode m : root.path("models")) {
            boolean canChat = false;
            for (JsonNode method : m.path("supportedGenerationMethods")) {
                if ("generateContent".equals(method.asText())) canChat = true;
            }
            String name = m.path("name").asText("").replaceFirst("^models/", "");
            if (canChat && !name.isBlank() && !name.contains("embedding") && !name.contains("tts")
                    && !name.contains("image") && !name.contains("aqa")) {
                out.add(name);
            }
        }
        out.sort(null);
        return out;
    }

    private List<String> listOpenAiModels(String apiKey, String baseUrl) throws Exception {
        String url = stripSlash(baseUrl) + "/models";
        HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(url));
        if (!apiKey.isBlank()) rb.header("Authorization", "Bearer " + apiKey);
        JsonNode root = getJson(rb);
        List<String> out = new ArrayList<>();
        for (JsonNode m : root.path("data")) {
            String id = m.path("id").asText("");
            String l = id.toLowerCase();
            if (!id.isBlank() && !l.contains("embedding") && !l.contains("whisper") && !l.contains("tts")
                    && !l.contains("dall-e") && !l.contains("moderation") && !l.contains("transcribe")
                    && !l.contains("image") && !l.contains("realtime") && !l.contains("audio")) {
                out.add(id);
            }
        }
        out.sort(null);
        return out;
    }

    private List<String> listOllamaModels(String baseUrl) throws Exception {
        JsonNode root = getJson(HttpRequest.newBuilder(URI.create(stripSlash(baseUrl) + "/api/tags")));
        List<String> out = new ArrayList<>();
        for (JsonNode m : root.path("models")) {
            String name = m.path("name").asText("");
            if (!name.isBlank()) out.add(name);
        }
        out.sort(null);
        return out;
    }

    private JsonNode getJson(HttpRequest.Builder rb) throws Exception {
        HttpResponse<String> res = http.send(rb.timeout(Duration.ofSeconds(15)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() / 100 != 2) {
            String body = res.body() == null ? "" : res.body();
            throw new IllegalStateException("HTTP " + res.statusCode() + ": " + body.substring(0, Math.min(300, body.length())));
        }
        return json.readTree(res.body());
    }

    // ------------------------------------------------------------------ helpers

    private static void validate(LlmConfig c) {
        if ((GEMINI.equals(c.provider()) || OPENAI.equals(c.provider())) && c.apiKey().isBlank()) {
            throw new IllegalStateException(c.provider() + " needs an API key. Enter it in 'LLM Settings' or set "
                    + (GEMINI.equals(c.provider()) ? "GEMINI_API_KEY" : "OPENAI_API_KEY") + ".");
        }
        if (c.modelName().isBlank()) {
            throw new IllegalStateException("No model selected for provider " + c.provider() + ".");
        }
    }

    public static String defaultModel(String provider) {
        return switch (normalizeProvider(provider)) {
            case OPENAI -> "gpt-4o";
            case OLLAMA -> "qwen2.5-coder:7b";
            case CLAUDE_CODE -> "sonnet";
            default -> "gemini-3.5-flash-lite";
        };
    }

    private static String normalizeProvider(String p) {
        String v = p == null ? "" : p.trim().toUpperCase();
        return switch (v) {
            case OPENAI, OLLAMA, CLAUDE_CODE -> v;
            default -> GEMINI;
        };
    }

    private static String envKeyFor(String provider) {
        return switch (provider) {
            case GEMINI -> env("GEMINI_API_KEY", "");
            case OPENAI -> env("OPENAI_API_KEY", "");
            default -> "";
        };
    }

    private static String env(String name, String fallback) {
        String v = System.getenv(name);
        return v == null || v.isBlank() ? fallback : v.trim();
    }

    private static String str(Object o, String fallback) {
        return o == null ? fallback : o.toString().trim();
    }

    private static double parseDouble(String s, double fallback) {
        try {
            return Double.parseDouble(s);
        } catch (Exception e) {
            return fallback;
        }
    }

    private static boolean isHttp(String url) {
        return url != null && url.startsWith("http");
    }

    private static String stripSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
