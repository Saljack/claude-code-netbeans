package org.openbeans.claude.netbeans.terminal;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.File;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import javax.swing.SwingUtilities;

/**
 * Plan approvals the CLI is waiting for, one per session. The hook request
 * stays open until the IDE answers it or the session moves on.
 */
final class PlanApprovals {

    enum Choice {
        AUTO("auto"),
        MANUAL("default"),
        KEEP_PLANNING(null);

        final String mode;

        Choice(String mode) {
            this.mode = mode;
        }
    }

    private record Pending(File plan, JsonNode toolInput, CompletableFuture<String> answer) {
    }

    private static final Map<String, Pending> PENDING = new ConcurrentHashMap<>();

    private PlanApprovals() {
    }

    static CompletableFuture<String> request(String sessionId, File plan, JsonNode toolInput) {
        CompletableFuture<String> answer = new CompletableFuture<>();
        Pending previous = PENDING.put(sessionId, new Pending(plan, toolInput, answer));
        if (previous != null) {
            previous.answer().complete(PlanHooks.NO_DECISION);
        }
        return answer;
    }

    static boolean isPending(String sessionId) {
        return PENDING.containsKey(sessionId);
    }

    /** Answers the session's approval question. Returns false if none is pending. */
    static boolean answer(String sessionId, Choice choice) {
        Pending pending = PENDING.remove(sessionId);
        if (pending == null) {
            return false;
        }
        pending.answer().complete(choice.mode != null
                ? PlanHooks.allow(pending.toolInput(), choice.mode)
                : PlanHooks.keepPlanning());
        return true;
    }

    /** Drops the session's pending question without an answer; the CLI keeps its own. */
    static void release(String sessionId) {
        Pending pending = PENDING.remove(sessionId);
        if (pending != null) {
            pending.answer().complete(PlanHooks.NO_DECISION);
            SwingUtilities.invokeLater(() -> PlanApprovalBar.hide(pending.plan()));
        }
    }
}
