package org.openbeans.claude.netbeans.terminal;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.File;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import javax.swing.SwingUtilities;
import org.openide.filesystems.FileObject;
import org.openide.filesystems.FileUtil;

/**
 * Claude Code hooks that show the CLI's plans in the IDE: the plan opens in
 * the Markdown preview while Claude writes it, and the approval question is
 * answered from buttons under it. Claude tabs are launched with these hooks
 * via {@code --settings}.
 */
public final class PlanHooks {

    /** Path of the hook endpoint on the MCP server. */
    public static final String PATH = "/claude-hook";

    /** Environment variable carrying the auth token into the hook headers. */
    static final String ENV_TOKEN = "CLAUDE_NETBEANS_HOOK_TOKEN";

    /** How long the CLI waits for an answer from the IDE. */
    public static final int APPROVAL_TIMEOUT_SECONDS = 24 * 60 * 60;

    static final String NO_DECISION = "{}";

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Set<String> FILE_TOOLS = Set.of("Write", "Edit", "MultiEdit");
    private static final String EXIT_PLAN = "ExitPlanMode";
    private static final int TIMEOUT_SECONDS = 5;

    private PlanHooks() {
    }

    /** Settings JSON for {@code claude --settings}. */
    static String settingsJson(int port) {
        ObjectNode root = MAPPER.createObjectNode();
        ObjectNode hooks = root.putObject("hooks");
        ArrayNode post = hooks.putArray("PostToolUse");
        post.add(group("Write|Edit|MultiEdit", port, TIMEOUT_SECONDS));
        post.add(group(EXIT_PLAN, port, TIMEOUT_SECONDS));
        hooks.putArray("PermissionRequest").add(group(EXIT_PLAN, port, APPROVAL_TIMEOUT_SECONDS));
        hooks.putArray("UserPromptSubmit").add(group(null, port, TIMEOUT_SECONDS));
        hooks.putArray("Stop").add(group(null, port, TIMEOUT_SECONDS));
        return root.toString();
    }

    private static ObjectNode group(String matcher, int port, int timeout) {
        ObjectNode group = MAPPER.createObjectNode();
        if (matcher != null) {
            group.put("matcher", matcher);
        }
        ObjectNode hook = group.putArray("hooks").addObject();
        hook.put("type", "http");
        hook.put("url", "http://127.0.0.1:" + port + PATH);
        hook.put("timeout", timeout);
        hook.putObject("headers").put("Authorization", "Bearer $" + ENV_TOKEN);
        ArrayNode env = hook.putArray("allowedEnvVars");
        env.add(ENV_TOKEN);
        return group;
    }

    /** Plan file a hook payload is about, or null. */
    static File planFile(JsonNode payload) {
        String tool = payload.path("tool_name").asText("");
        JsonNode input = payload.path("tool_input");
        if (EXIT_PLAN.equals(tool)) {
            String path = input.path("planFilePath").asText("");
            if (path.isEmpty()) {
                path = payload.path("tool_response").path("filePath").asText("");
            }
            return path.isEmpty() ? null : new File(path);
        }
        // Plan mode lets Claude write only its plan file.
        if (FILE_TOOLS.contains(tool) && "plan".equals(payload.path("permission_mode").asText(""))) {
            String path = input.path("file_path").asText("");
            if (!path.isEmpty() && MarkdownPreview.isMarkdown(new File(path))) {
                return new File(path);
            }
        }
        return null;
    }

    /** Whether the payload asks for approval of a plan. */
    static boolean isApprovalRequest(JsonNode payload) {
        return "PermissionRequest".equals(payload.path("hook_event_name").asText(""))
                && EXIT_PLAN.equals(payload.path("tool_name").asText(""));
    }

    /**
     * Called by the hook endpoint with the hook's JSON input; completes with
     * the hook's JSON output. An approval request completes only once it is
     * answered in the IDE or the session moves on.
     */
    public static CompletableFuture<String> handle(String body) {
        JsonNode payload;
        try {
            payload = MAPPER.readTree(body);
        } catch (Exception ex) {
            return CompletableFuture.completedFuture(NO_DECISION);
        }
        if (payload == null || !payload.isObject()) {
            return CompletableFuture.completedFuture(NO_DECISION);
        }
        String sessionId = payload.path("session_id").asText("");
        boolean approval = isApprovalRequest(payload);
        if (!approval && !sessionId.isEmpty()) {
            // Any later hook of the session means the question was answered in the terminal.
            PlanApprovals.release(sessionId);
        }
        File plan = planFile(payload);
        if (plan == null || !plan.isFile() || !ClaudeTerminalSettings.isPlanPreviewEnabled()) {
            return CompletableFuture.completedFuture(NO_DECISION);
        }
        if (EXIT_PLAN.equals(payload.path("tool_name").asText("")) && !approval) {
            // The plan was approved, in the IDE or in the terminal.
            SwingUtilities.invokeLater(() -> PlanApprovalBar.close(plan));
            return CompletableFuture.completedFuture(NO_DECISION);
        }
        FileObject fo = FileUtil.toFileObject(FileUtil.normalizeFile(plan));
        if (fo != null) {
            fo.refresh();
        }
        CompletableFuture<String> answer = approval && !sessionId.isEmpty()
                ? PlanApprovals.request(sessionId, plan, payload.path("tool_input"))
                : CompletableFuture.completedFuture(NO_DECISION);
        SwingUtilities.invokeLater(() -> {
            if (!MarkdownPreview.isOpen(plan)) {
                MarkdownPreview.open(plan, false);
            }
            if (approval && !answer.isDone()) {
                PlanApprovalBar.show(plan, sessionId);
            }
        });
        return answer;
    }

    /** Hook output approving the plan and switching to {@code mode}. */
    static String allow(JsonNode toolInput, String mode) {
        ObjectNode decision = MAPPER.createObjectNode();
        decision.put("behavior", "allow");
        // The CLI ignores an allow for ExitPlanMode without updatedInput.
        decision.set("updatedInput", toolInput.isObject() ? toolInput.deepCopy() : MAPPER.createObjectNode());
        ObjectNode setMode = decision.putArray("updatedPermissions").addObject();
        setMode.put("type", "setMode");
        setMode.put("mode", mode);
        setMode.put("destination", "session");
        return output(decision);
    }

    /** Hook output rejecting the plan and stopping Claude, still in plan mode. */
    static String keepPlanning() {
        ObjectNode decision = MAPPER.createObjectNode();
        decision.put("behavior", "deny");
        decision.put("message", "The user wants to keep planning.");
        decision.put("interrupt", true);
        return output(decision);
    }

    private static String output(ObjectNode decision) {
        ObjectNode root = MAPPER.createObjectNode();
        ObjectNode specific = root.putObject("hookSpecificOutput");
        specific.put("hookEventName", "PermissionRequest");
        specific.set("decision", decision);
        return root.toString();
    }
}
