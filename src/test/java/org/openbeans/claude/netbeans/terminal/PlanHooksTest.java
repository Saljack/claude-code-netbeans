package org.openbeans.claude.netbeans.terminal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.File;
import java.util.List;
import org.junit.jupiter.api.Test;

class PlanHooksTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void findsPlanPathOfExitPlanMode() throws Exception {
        // given
        JsonNode payload = MAPPER.readTree("""
                {"hook_event_name":"PreToolUse","tool_name":"ExitPlanMode","permission_mode":"plan",
                 "tool_input":{"plan":"# Plan","planFilePath":"/home/u/.claude/plans/quiet-lark.md"}}
                """);

        // when
        File plan = PlanHooks.planFile(payload);

        // then
        assertEquals(new File("/home/u/.claude/plans/quiet-lark.md"), plan);
    }

    @Test
    void findsMarkdownWrittenInPlanMode() throws Exception {
        // given
        JsonNode payload = MAPPER.readTree("""
                {"hook_event_name":"PostToolUse","tool_name":"Write","permission_mode":"plan",
                 "tool_input":{"file_path":"/work/plans/p.md","content":"# P"}}
                """);

        // when
        File plan = PlanHooks.planFile(payload);

        // then
        assertEquals(new File("/work/plans/p.md"), plan);
    }

    @Test
    void ignoresMarkdownWrittenOutsidePlanMode() throws Exception {
        // given
        JsonNode payload = MAPPER.readTree("""
                {"hook_event_name":"PostToolUse","tool_name":"Edit","permission_mode":"default",
                 "tool_input":{"file_path":"/work/README.md"}}
                """);

        // when
        File plan = PlanHooks.planFile(payload);

        // then
        assertNull(plan);
    }

    @Test
    void ignoresNonMarkdownInPlanMode() throws Exception {
        // given
        JsonNode payload = MAPPER.readTree("""
                {"tool_name":"Write","permission_mode":"plan","tool_input":{"file_path":"/work/Main.java"}}
                """);

        // when
        File plan = PlanHooks.planFile(payload);

        // then
        assertNull(plan);
    }

    @Test
    void recognizesPlanApprovalRequest() throws Exception {
        // given
        JsonNode request = MAPPER.readTree("{\"hook_event_name\":\"PermissionRequest\",\"tool_name\":\"ExitPlanMode\"}");
        JsonNode other = MAPPER.readTree("{\"hook_event_name\":\"PermissionRequest\",\"tool_name\":\"Bash\"}");

        // when
        boolean plan = PlanHooks.isApprovalRequest(request);
        boolean bash = PlanHooks.isApprovalRequest(other);

        // then
        assertTrue(plan);
        assertFalse(bash);
    }

    @Test
    void buildsHttpHooksWithTokenFromEnvironment() throws Exception {
        // when
        JsonNode settings = MAPPER.readTree(PlanHooks.settingsJson(8991));

        // then
        JsonNode hooks = settings.path("hooks");
        JsonNode post = hooks.path("PostToolUse").get(0);
        JsonNode approval = hooks.path("PermissionRequest").get(0);
        JsonNode hook = post.path("hooks").get(0);
        assertEquals("Write|Edit|MultiEdit", post.path("matcher").asText());
        assertEquals("ExitPlanMode", hooks.path("PostToolUse").get(1).path("matcher").asText());
        assertEquals("ExitPlanMode", approval.path("matcher").asText());
        assertEquals(PlanHooks.APPROVAL_TIMEOUT_SECONDS, approval.path("hooks").get(0).path("timeout").asInt());
        assertFalse(hooks.path("Stop").get(0).has("matcher"));
        assertTrue(hooks.has("UserPromptSubmit"));
        assertFalse(hooks.has("PreToolUse"));
        assertEquals("http", hook.path("type").asText());
        assertEquals("http://127.0.0.1:8991/claude-hook", hook.path("url").asText());
        assertEquals("Bearer $CLAUDE_NETBEANS_HOOK_TOKEN", hook.path("headers").path("Authorization").asText());
        assertEquals("CLAUDE_NETBEANS_HOOK_TOKEN", hook.path("allowedEnvVars").get(0).asText());
    }

    @Test
    void addsHooksToCommandOnlyWhenServerRuns() {
        // when
        List<String> withServer = ClaudeProcessLauncher.claudeCommand("claude", 8991, "t", "--resume", "id");
        List<String> withoutServer = ClaudeProcessLauncher.claudeCommand("claude", -1, null, "--resume", "id");

        // then
        assertEquals(List.of("claude", "--resume", "id", "--settings"), withServer.subList(0, 4));
        assertEquals(PlanHooks.settingsJson(8991), withServer.get(4));
        assertEquals(List.of("claude", "--resume", "id"), withoutServer);
    }
}
