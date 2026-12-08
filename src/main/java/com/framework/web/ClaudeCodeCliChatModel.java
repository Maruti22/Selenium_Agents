package com.framework.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.listener.ChatModelListener;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.request.json.JsonObjectSchema;
import dev.langchain4j.model.chat.request.json.JsonSchemaElement;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.output.FinishReason;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * ChatModel backed by the locally installed Claude Code CLI ("claude -p").
 * Uses your Claude Code login (Pro/Max subscription), so no Anthropic API key is needed.
 *
 * The CLI has no native function-calling API, so this class adds a small JSON protocol:
 *  - the framework's tools (writeFile, readFile, fetchLivePageDom, compileProject, ...) are
 *    described in the prompt,
 *  - Claude answers with {"tool_calls":[...]} or {"final":"..."},
 *  - tool calls are turned into LangChain4j ToolExecutionRequests, so the framework runs them
 *    (approval popups, Playwright, Maven) exactly as it does for Gemini / OpenAI / Ollama.
 * Claude Code's own built-in tools are disabled so it cannot edit files behind the framework's back.
 *
 * Environment variables (optional):
 *   CLAUDE_CODE_CLI              path to the CLI if 'claude' is not on the PATH of the Java process
 *   CLAUDE_CODE_TIMEOUT_MINUTES  per call, default 10
 *   CLAUDE_CODE_EXTRA_ARGS       extra CLI flags, space separated
 */
public class ClaudeCodeCliChatModel implements ChatModel {

    private static final ObjectMapper JSON = new ObjectMapper();

    /**
     * Claude Code built-in tools that must not run: the framework's own tools are used instead.
     * Tool names change between CLI versions; names the installed CLI does not know are removed
     * automatically the first time it rejects them (see runCli).
     */
    private static final Set<String> BLOCKED_BUILTIN_TOOLS = java.util.concurrent.ConcurrentHashMap.newKeySet();
    static {
        BLOCKED_BUILTIN_TOOLS.addAll(List.of(
                "Bash", "PowerShell", "Edit", "Write", "NotebookEdit", "Read", "Glob", "Grep",
                "WebFetch", "WebSearch", "Task", "TodoWrite"));
    }
    /** Read-only tools Claude may use on the project folder when "read access" is enabled (option B). */
    private static final Set<String> READ_ONLY_TOOLS = java.util.concurrent.ConcurrentHashMap.newKeySet();
    static {
        READ_ONLY_TOOLS.addAll(List.of("Read", "Glob", "Grep"));
    }
    private static final java.util.regex.Pattern UNKNOWN_TOOL_RULE =
            java.util.regex.Pattern.compile("(?:allow|deny) rule \"([^\"]+)\" matches no known tool");

    private static final int MAX_TOOL_RESULT_CHARS = 60_000;

    private final String cliCommand;
    private final String modelName;
    private final String workingDir;
    private final long timeoutMinutes;
    private final List<ChatModelListener> listeners;
    private final boolean projectReadAccess;

    public ClaudeCodeCliChatModel(String cliCommand, String modelName, String workingDir) {
        this(cliCommand, modelName, workingDir, List.of(), false);
    }

    public ClaudeCodeCliChatModel(String cliCommand, String modelName, String workingDir, List<ChatModelListener> listeners) {
        this(cliCommand, modelName, workingDir, listeners, false);
    }

    /**
     * @param projectReadAccess true = Claude may use its own Read/Glob/Grep tools on the project folder
     *                          (read-only, inside one CLI call) to gather context; writes still go through the framework.
     */
    public ClaudeCodeCliChatModel(String cliCommand, String modelName, String workingDir, List<ChatModelListener> listeners,
                                  boolean projectReadAccess) {
        this.projectReadAccess = projectReadAccess;
        String envCli = System.getenv("CLAUDE_CODE_CLI");
        this.cliCommand = envCli != null && !envCli.isBlank() ? envCli.trim()
                : (cliCommand == null || cliCommand.isBlank()) ? "claude" : cliCommand.trim();
        this.modelName = (modelName == null || modelName.isBlank()) ? "sonnet" : modelName.trim();
        this.workingDir = (workingDir == null || workingDir.isBlank())
                ? System.getProperty("user.dir")
                : workingDir.trim();
        this.timeoutMinutes = parseLong(System.getenv("CLAUDE_CODE_TIMEOUT_MINUTES"), 10);
        this.listeners = listeners == null ? List.of() : List.copyOf(listeners);
    }

    /** LangChain4j calls these around every request, so the live activity feed works for Claude Code too. */
    @Override
    public List<ChatModelListener> listeners() {
        return listeners;
    }

    @Override
    public ChatResponse doChat(ChatRequest chatRequest) {
        List<ToolSpecification> tools = chatRequest.toolSpecifications() == null
                ? List.of() : chatRequest.toolSpecifications();

        String prompt = buildPrompt(chatRequest.messages(), tools, projectReadAccess);
        String output = runCli(prompt);

        if (tools.isEmpty()) {
            // Plain chat (no tools): accept {"final": "..."} if Claude used it, otherwise raw text
            AiMessage plain = parseProtocol(output, tools);
            return ChatResponse.builder().aiMessage(plain != null ? plain : AiMessage.from(output)).build();
        }

        AiMessage ai = parseProtocol(output, tools);
        if (ai == null) {
            // One corrective retry when the reply did not follow the JSON protocol
            String retryPrompt = prompt
                    + "\n\n### YOUR PREVIOUS REPLY (REJECTED: not valid protocol JSON)\n" + truncate(output, 4000)
                    + "\n\nReply again with ONLY the JSON object described in RESPONSE PROTOCOL.";
            output = runCli(retryPrompt);
            ai = parseProtocol(output, tools);
        }
        if (ai == null) {
            ai = AiMessage.from(output);
        }

        return ChatResponse.builder()
                .aiMessage(ai)
                .finishReason(ai.hasToolExecutionRequests() ? FinishReason.TOOL_EXECUTION : FinishReason.STOP)
                .build();
    }

    // ------------------------------------------------------------------ prompt

    private static String buildPrompt(List<ChatMessage> messages, List<ToolSpecification> tools, boolean readAccess) {
        StringBuilder system = new StringBuilder();
        StringBuilder conversation = new StringBuilder();

        for (ChatMessage m : messages) {
            if (m instanceof SystemMessage s) {
                system.append(s.text()).append("\n\n");
            } else if (m instanceof UserMessage u) {
                conversation.append("### USER\n").append(u.hasSingleText() ? u.singleText() : u.toString()).append("\n\n");
            } else if (m instanceof AiMessage a) {
                if (a.hasToolExecutionRequests()) {
                    conversation.append("### ASSISTANT (tool call)\n").append(toolCallsJson(a.toolExecutionRequests())).append("\n\n");
                } else {
                    conversation.append("### ASSISTANT\n").append(a.text() == null ? "" : a.text()).append("\n\n");
                }
            } else if (m instanceof ToolExecutionResultMessage r) {
                conversation.append("### TOOL RESULT: ").append(r.toolName()).append(" (call id ").append(r.id()).append(")\n")
                        .append(truncate(r.text(), MAX_TOOL_RESULT_CHARS)).append("\n\n");
            } else {
                conversation.append("### MESSAGE\n").append(m).append("\n\n");
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("You are the language model behind a Java + LangChain4j test-automation agent framework.\n");
        if (readAccess) {
            sb.append("Your working directory is the test project. You MAY use your own Read, Glob and Grep tools to look at ")
              .append("existing files (repository.xml, Page Objects, TestNG tests, manual test cases) before answering, so you ")
              .append("reuse existing locators and methods instead of duplicating them. Read only what you need. ")
              .append("You can NOT write, edit or run anything yourself: to create or change a file, request the framework's ")
              .append("writeFile tool through the protocol below (the user reviews every change).\n\n");
        } else {
            sb.append("You are called through the Claude Code CLI with all of your own built-in tools disabled. ")
              .append("Do not try to read, write or run anything yourself; use only the framework tools listed below.\n\n");
        }

        if (!system.isEmpty()) {
            sb.append("## INSTRUCTIONS\n").append(system);
        }

        if (!tools.isEmpty()) {
            sb.append("## AVAILABLE TOOLS\n");
            for (ToolSpecification t : tools) {
                sb.append("- ").append(t.name()).append(": ").append(t.description() == null ? "" : t.description()).append("\n");
                sb.append(describeParameters(t.parameters()));
            }
            sb.append("""

                    ## RESPONSE PROTOCOL
                    Reply with ONE JSON object and nothing else (no prose, no markdown code fences).
                    To call tools:
                    {"tool_calls":[{"name":"<tool name>","arguments":{"<parameter>":"<value>"}}]}
                    - You may put several independent calls in one reply; results come back in the next turn.
                    - Argument values must be valid JSON (escape quotes, backslashes and newlines).
                    - When writing a file, always pass its COMPLETE content. Never pass empty content.
                    - Use only the tool names listed above.
                    When the task is finished:
                    {"final":"<your complete final answer>"}

                    """);
        } else {
            sb.append("\n## RESPONSE\nReply with your answer as plain text.\n\n");
        }

        sb.append("## CONVERSATION SO FAR\n").append(conversation)
          .append("### YOUR NEXT REPLY\n");
        return sb.toString();
    }

    private static String describeParameters(JsonObjectSchema schema) {
        if (schema == null || schema.properties() == null || schema.properties().isEmpty()) {
            return "    (no parameters)\n";
        }
        Set<String> required = new HashSet<>(schema.required() == null ? List.of() : schema.required());
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, JsonSchemaElement> e : schema.properties().entrySet()) {
            sb.append("    * ").append(e.getKey())
              .append(" (").append(typeName(e.getValue())).append(required.contains(e.getKey()) ? ", required" : "").append(")");
            String d = description(e.getValue());
            if (!d.isBlank()) sb.append(": ").append(d);
            sb.append("\n");
        }
        return sb.toString();
    }

    private static String typeName(JsonSchemaElement el) {
        return el.getClass().getSimpleName().replace("Json", "").replace("Schema", "").toLowerCase();
    }

    private static String description(JsonSchemaElement el) {
        try {
            Object d = el.getClass().getMethod("description").invoke(el);
            return d == null ? "" : d.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String toolCallsJson(List<ToolExecutionRequest> requests) {
        ObjectNode root = JSON.createObjectNode();
        ArrayNode calls = root.putArray("tool_calls");
        for (ToolExecutionRequest r : requests) {
            ObjectNode c = calls.addObject();
            c.put("name", r.name());
            try {
                c.set("arguments", JSON.readTree(r.arguments() == null ? "{}" : r.arguments()));
            } catch (Exception e) {
                c.put("arguments", r.arguments());
            }
        }
        return root.toString();
    }

    // ------------------------------------------------------------------ response parsing

    /** Returns null when the output is not valid protocol JSON (caller retries once). */
    private static AiMessage parseProtocol(String output, List<ToolSpecification> tools) {
        String json = extractJsonObject(output);
        if (json == null) {
            return null;
        }
        try {
            JsonNode root = JSON.readTree(json);

            JsonNode calls = root.get("tool_calls");
            if (calls != null && calls.isArray() && !calls.isEmpty()) {
                Set<String> known = new HashSet<>();
                tools.forEach(t -> known.add(t.name()));

                List<ToolExecutionRequest> requests = new ArrayList<>();
                for (JsonNode call : calls) {
                    String name = call.path("name").asText("");
                    if (!known.contains(name)) {
                        return null; // unknown tool -> retry
                    }
                    JsonNode args = call.get("arguments");
                    String argsJson = args == null || args.isNull() ? "{}"
                            : args.isTextual() ? args.asText() : args.toString();
                    requests.add(ToolExecutionRequest.builder()
                            .id("cc-" + UUID.randomUUID().toString().substring(0, 8))
                            .name(name)
                            .arguments(argsJson)
                            .build());
                }
                return AiMessage.from(requests);
            }

            JsonNode fin = root.get("final");
            if (fin != null) {
                return AiMessage.from(fin.isTextual() ? fin.asText() : fin.toString());
            }
        } catch (Exception ignored) {
            // fall through
        }
        return null;
    }

    private static String extractJsonObject(String text) {
        if (text == null) {
            return null;
        }
        String t = text.trim()
                .replaceAll("^```[a-zA-Z]*\\s*", "")
                .replaceAll("\\s*```\\s*$", "");
        int start = t.indexOf('{');
        int end = t.lastIndexOf('}');
        return start >= 0 && end > start ? t.substring(start, end + 1) : null;
    }

    // ------------------------------------------------------------------ CLI process

    private String runCli(String prompt) {
        return runCli(prompt, true);
    }

    private String runCli(String prompt, boolean allowToolListRepair) {
        Path out = null;
        Path err = null;
        try {
            out = Files.createTempFile("claude-cli-out-", ".txt");
            err = Files.createTempFile("claude-cli-err-", ".txt");

            List<String> cmd = new ArrayList<>();
            boolean isWin = System.getProperty("os.name").toLowerCase().contains("win");
            if (isWin) {
                cmd.add("cmd.exe");
                cmd.add("/c");
            }
            cmd.add(cliCommand);
            cmd.add("-p");
            cmd.add("--model");
            cmd.add(modelName);
            cmd.add("--output-format");
            cmd.add("text");
            String extra = System.getenv("CLAUDE_CODE_EXTRA_ARGS");
            if (extra != null && !extra.isBlank()) {
                cmd.addAll(List.of(extra.trim().split("\\s+")));
            }
            java.util.TreeSet<String> blocked = new java.util.TreeSet<>(BLOCKED_BUILTIN_TOOLS);
            if (projectReadAccess) {
                blocked.removeAll(READ_ONLY_TOOLS);
                cmd.add("--allowedTools");      // read-only tools, pre-approved (no prompts in -p mode)
                cmd.addAll(new java.util.TreeSet<>(READ_ONLY_TOOLS));
            }
            cmd.add("--disallowedTools");      // variadic: keep it last
            cmd.addAll(blocked);

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(Paths.get(workingDir).toFile());
            pb.redirectOutput(out.toFile());
            pb.redirectError(err.toFile());

            Process process = pb.start();
            try (OutputStream os = process.getOutputStream()) {
                os.write(prompt.getBytes(StandardCharsets.UTF_8));   // prompt goes through stdin (no length limit)
            }

            if (!process.waitFor(timeoutMinutes, TimeUnit.MINUTES)) {
                process.destroyForcibly();
                throw new RuntimeException("Claude Code CLI timed out after " + timeoutMinutes + " minutes.");
            }

            String stdout = Files.readString(out, StandardCharsets.UTF_8).trim();
            if (process.exitValue() != 0) {
                String stderr = Files.readString(err, StandardCharsets.UTF_8).trim();

                // Self-repair: drop deny rules this CLI version does not recognise, then retry once
                java.util.regex.Matcher m = UNKNOWN_TOOL_RULE.matcher(stderr + "\n" + stdout);
                List<String> unknown = new ArrayList<>();
                while (m.find()) unknown.add(m.group(1));
                if (allowToolListRepair && !unknown.isEmpty()) {
                    BLOCKED_BUILTIN_TOOLS.removeAll(unknown);
                    READ_ONLY_TOOLS.removeAll(unknown);
                    System.out.println("[CLAUDE CODE] Removed unknown tool names from deny list: " + unknown);
                    return runCli(prompt, false);
                }

                throw new RuntimeException("Claude Code CLI exited with code " + process.exitValue() + ": "
                        + truncate(stderr.isBlank() ? stdout : stderr, 1500)
                        + hint(stderr + stdout));
            }
            return stdout;

        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException("Failed to invoke Claude Code CLI '" + cliCommand + "': " + e.getMessage()
                    + hint(String.valueOf(e.getMessage())), e);
        } finally {
            deleteQuietly(out);
            deleteQuietly(err);
        }
    }

    private static String hint(String text) {
        String t = text == null ? "" : text.toLowerCase();
        if (t.contains("is not recognized") || t.contains("command not found") || t.contains("cannot find the file")) {
            return " | Hint: make sure 'claude' runs in a terminal, restart Eclipse so it sees the updated PATH, "
                    + "or set CLAUDE_CODE_CLI to the full path of claude.cmd / claude.exe.";
        }
        if (t.contains("not logged in") || t.contains("/login") || t.contains("please log in")
                || t.contains("authentication") || t.contains("invalid api key") || t.contains("oauth")) {
            return " | Hint: run 'claude' once in a terminal and sign in with your Claude account.";
        }
        if (t.contains("usage limit") || t.contains("rate limit") || t.contains("limit reached")) {
            return " | Hint: your Claude plan's usage limit may have been reached; try again later or switch provider.";
        }
        return "";
    }

    private static void deleteQuietly(Path p) {
        if (p != null) {
            try {
                Files.deleteIfExists(p);
            } catch (Exception ignored) {
                // temp file, ignore
            }
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "\n... [TRUNCATED " + (s.length() - max) + " chars]";
    }

    private static long parseLong(String s, long fallback) {
        try {
            return s == null || s.isBlank() ? fallback : Long.parseLong(s.trim());
        } catch (Exception e) {
            return fallback;
        }
    }
}
