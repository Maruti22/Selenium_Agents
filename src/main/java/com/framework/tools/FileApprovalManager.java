package com.framework.tools;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Human-in-the-loop review of file writes.
 * The agent thread blocks until the user approves (optionally with their own edits) or rejects in the UI.
 */
public class FileApprovalManager {

    public record PendingChange(
            String id,
            String projectPath,
            String relativeFilePath,
            String existingContent,
            String proposedContent,
            boolean newFile
    ) {}

    /** User's decision. content = what will be saved (the proposal, or the user's edited version). */
    public record Decision(boolean approved, String content, boolean edited) {}

    private static final Map<String, PendingChange> pendingChanges = new ConcurrentHashMap<>();
    private static final Map<String, CompletableFuture<Decision>> decisionFutures = new ConcurrentHashMap<>();

    /** When true, new files are also shown for review before they are created (set from the UI). */
    private static volatile boolean reviewNewFiles = false;

    public static boolean isReviewNewFiles() {
        return reviewNewFiles;
    }

    public static void setReviewNewFiles(boolean value) {
        reviewNewFiles = value;
    }

    /** Blocks until the user decides in the UI (max 10 minutes, then rejected). */
    public static Decision requestApproval(
            String projectPath, String relativeFilePath, String existingContent, String proposedContent, boolean newFile) {

        String changeId = UUID.randomUUID().toString().substring(0, 8);
        PendingChange change = new PendingChange(
                changeId, projectPath, relativeFilePath, existingContent, proposedContent, newFile);

        CompletableFuture<Decision> future = new CompletableFuture<>();
        pendingChanges.put(changeId, change);
        decisionFutures.put(changeId, future);

        AgentActivityLog.log("Waiting for your review: " + relativeFilePath + (newFile ? " (new file)" : "") + " (ID " + changeId + ")");

        try {
            Decision d = future.get(10, TimeUnit.MINUTES);
            AgentActivityLog.log((d.approved() ? (d.edited() ? "Approved with your edits: " : "Approved: ") : "Rejected: ")
                    + relativeFilePath + " (ID " + changeId + ")");
            return d;
        } catch (Exception e) {
            AgentActivityLog.log("No decision within 10 min, change rejected: " + relativeFilePath + " (ID " + changeId + ")");
            return new Decision(false, null, false);
        } finally {
            pendingChanges.remove(changeId);
            decisionFutures.remove(changeId);
        }
    }

    public static List<PendingChange> getAllPending() {
        return new ArrayList<>(pendingChanges.values());
    }

    public static PendingChange getPending(String changeId) {
        return pendingChanges.get(changeId);
    }

    /**
     * @param editedContent the user's version from the editor, or null to save the proposal unchanged
     */
    public static boolean resolve(String changeId, boolean approved, String editedContent) {
        CompletableFuture<Decision> future = decisionFutures.get(changeId);
        PendingChange change = pendingChanges.get(changeId);
        System.out.println("[HITL] Decision received for " + changeId + ": " + (approved ? "APPROVE" : "REJECT")
                + (future == null ? " (no longer pending)" : ""));
        if (future == null || change == null) {
            return false;
        }
        if (!approved) {
            future.complete(new Decision(false, null, false));
            return true;
        }
        boolean edited = editedContent != null && !editedContent.strip().equals(change.proposedContent().strip());
        future.complete(new Decision(true, edited ? editedContent : change.proposedContent(), edited));
        return true;
    }

    /** Back-compat: approve/reject without edits. */
    public static boolean resolve(String changeId, boolean approved) {
        return resolve(changeId, approved, null);
    }
}
