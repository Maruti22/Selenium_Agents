package com.framework.tools;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Live, in-memory feed of what the agents are doing (LLM calls, tool calls, approvals).
 * The UI polls GET /api/activity?after=<seq> so a long-running pipeline never looks "stuck".
 */
public final class AgentActivityLog {

    private static final int MAX_ENTRIES = 500;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss");
    private static final Deque<Map<String, Object>> ENTRIES = new ArrayDeque<>();
    private static long seq = 0;

    private AgentActivityLog() {
    }

    public static synchronized void log(String message) {
        seq++;
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("seq", seq);
        e.put("time", LocalTime.now().format(TIME));
        e.put("message", message);
        ENTRIES.addLast(e);
        while (ENTRIES.size() > MAX_ENTRIES) {
            ENTRIES.removeFirst();
        }
        System.out.println("[ACTIVITY] " + message);
    }

    public static synchronized List<Map<String, Object>> since(long afterSeq) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> e : ENTRIES) {
            if ((long) e.get("seq") > afterSeq) {
                out.add(e);
            }
        }
        return out;
    }

    public static synchronized long lastSeq() {
        return seq;
    }
}
