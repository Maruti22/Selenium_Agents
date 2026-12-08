package com.framework.tools;

import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.SystemMessage;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Live state of the 6-stage generation pipeline for the "Agent Execution Stages" panel.
 *
 * The stage is detected from the system instructions of each LLM call (every agent has its own), so it works
 * the same for Gemini, OpenAI, Ollama and Claude Code without touching LangChain4j internals.
 * A stage turns "running" on its first LLM call; earlier stages are then "done".
 */
public final class PipelineStatus {

    public static final List<String> STAGES = List.of(
            "Manual Test Case Writer",
            "Playwright Locator Finder (XML)",
            "Selenium Page Object Generator",
            "TestNG Case Generator",
            "Self-Healing Compile Loop",
            "Extent Report & RAG Indexing");

    /** Text unique to each agent's @SystemMessage (see com.framework.interfaces). */
    private static final String[] MARKERS = {
            "ISTQB",
            "Senior Selenium Test Automation Architect",
            "Senior Java Selenium WebDriver Automation Engineer",
            "Lead SDET specializing in Java, Selenium WebDriver, and TestNG",
            "Senior Java Build & Test Automation Engineer",
            "Test Reporting Architect"};

    private static final String PENDING = "pending", RUNNING = "running", DONE = "done", FAILED = "failed";

    private static final String[] state = new String[STAGES.size()];
    private static final long[] startedAt = new long[STAGES.size()];
    private static final long[] endedAt = new long[STAGES.size()];
    private static final int[] llmCalls = new int[STAGES.size()];
    private static boolean running;
    private static int current;            // 1-based, 0 = not started
    private static long runStartedAt;
    private static long runEndedAt;
    private static String error;

    static {
        reset();
    }

    private PipelineStatus() {
    }

    private static void reset() {
        for (int i = 0; i < state.length; i++) {
            state[i] = PENDING;
            startedAt[i] = 0;
            endedAt[i] = 0;
            llmCalls[i] = 0;
        }
        current = 0;
        error = null;
    }

    public static synchronized boolean isRunning() {
        return running;
    }

    /** Called when a pipeline run begins. Throws if one is already running. */
    public static synchronized void start() {
        if (running) {
            throw new IllegalStateException("A pipeline is already running. Wait for it to finish before starting another one.");
        }
        reset();
        running = true;
        runStartedAt = System.currentTimeMillis();
        runEndedAt = 0;
    }

    /** Hooked into every LLM request (LlmProviderFactory activity listener). */
    public static void onLlmRequest(List<ChatMessage> messages) {
        if (!isRunning() || messages == null) {
            return;
        }
        StringBuilder system = new StringBuilder();
        for (ChatMessage m : messages) {
            if (m instanceof SystemMessage s) system.append(s.text()).append('\n');
        }
        for (int i = 0; i < MARKERS.length; i++) {
            if (system.indexOf(MARKERS[i]) >= 0) {
                enter(i + 1);
                synchronized (PipelineStatus.class) {
                    llmCalls[i]++;
                }
                return;
            }
        }
    }

    /** Marks stage n (1-based) as running and every earlier unfinished stage as done. */
    public static synchronized void enter(int n) {
        if (!running || n < 1 || n > STAGES.size() || n == current) {
            return;
        }
        long now = System.currentTimeMillis();
        for (int i = 0; i < n - 1; i++) {
            if (!DONE.equals(state[i]) && !FAILED.equals(state[i])) {
                if (startedAt[i] == 0) startedAt[i] = now;
                state[i] = DONE;
                endedAt[i] = now;
            }
        }
        state[n - 1] = RUNNING;
        if (startedAt[n - 1] == 0) startedAt[n - 1] = now;
        current = n;
        AgentActivityLog.log("Stage " + n + "/" + STAGES.size() + " started: " + STAGES.get(n - 1));
    }

    /** Ends the run: on success every stage is done; on failure the current stage turns red. */
    public static synchronized void finish(boolean success, String errorMessage) {
        if (!running) return;
        long now = System.currentTimeMillis();
        if (success) {
            for (int i = 0; i < state.length; i++) {
                if (!DONE.equals(state[i])) {
                    if (startedAt[i] == 0) startedAt[i] = now;
                    state[i] = DONE;
                    endedAt[i] = now;
                }
            }
        } else {
            int idx = Math.max(current, 1) - 1;
            state[idx] = FAILED;
            if (startedAt[idx] == 0) startedAt[idx] = now;
            endedAt[idx] = now;
            error = errorMessage;
        }
        running = false;
        runEndedAt = now;
    }

    public static synchronized Map<String, Object> snapshot() {
        long now = System.currentTimeMillis();
        List<Map<String, Object>> stages = new ArrayList<>();
        for (int i = 0; i < state.length; i++) {
            Map<String, Object> s = new LinkedHashMap<>();
            s.put("n", i + 1);
            s.put("name", STAGES.get(i));
            s.put("state", state[i]);
            long end = endedAt[i] != 0 ? endedAt[i] : (RUNNING.equals(state[i]) ? now : 0);
            s.put("seconds", startedAt[i] == 0 ? 0 : Math.max(0, (end - startedAt[i]) / 1000));
            s.put("llmCalls", llmCalls[i]);
            stages.add(s);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("running", running);
        m.put("current", current);
        m.put("stages", stages);
        m.put("elapsedSeconds", runStartedAt == 0 ? 0 : ((runEndedAt != 0 ? runEndedAt : now) - runStartedAt) / 1000);
        m.put("error", error == null ? "" : error);
        return m;
    }
}
