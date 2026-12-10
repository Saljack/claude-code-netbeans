package org.openbeans.claude.netbeans.terminal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.File;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;

class PlanApprovalsTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final File PLAN = new File("/home/u/.claude/plans/p.md");

    @Test
    void approvesWithAutoModeAndOriginalInput() throws Exception {
        // given
        JsonNode input = MAPPER.readTree("{\"plan\":\"# P\",\"planFilePath\":\"/home/u/.claude/plans/p.md\"}");
        CompletableFuture<String> answer = PlanApprovals.request("s-auto", PLAN, input);

        // when
        boolean answered = PlanApprovals.answer("s-auto", PlanApprovals.Choice.AUTO);

        // then
        assertTrue(answered);
        JsonNode decision = MAPPER.readTree(answer.join()).path("hookSpecificOutput").path("decision");
        assertEquals("allow", decision.path("behavior").asText());
        assertEquals(input, decision.path("updatedInput"));
        assertEquals("auto", decision.path("updatedPermissions").get(0).path("mode").asText());
        assertEquals("setMode", decision.path("updatedPermissions").get(0).path("type").asText());
    }

    @Test
    void approvesManualEditsWithDefaultMode() throws Exception {
        // given
        CompletableFuture<String> answer = PlanApprovals.request("s-manual", PLAN, MAPPER.createObjectNode());

        // when
        PlanApprovals.answer("s-manual", PlanApprovals.Choice.MANUAL);

        // then
        JsonNode decision = MAPPER.readTree(answer.join()).path("hookSpecificOutput").path("decision");
        assertEquals("default", decision.path("updatedPermissions").get(0).path("mode").asText());
    }

    @Test
    void keepsPlanningByDenyingWithInterrupt() throws Exception {
        // given
        CompletableFuture<String> answer = PlanApprovals.request("s-keep", PLAN, MAPPER.createObjectNode());

        // when
        PlanApprovals.answer("s-keep", PlanApprovals.Choice.KEEP_PLANNING);

        // then
        JsonNode output = MAPPER.readTree(answer.join()).path("hookSpecificOutput");
        assertEquals("PermissionRequest", output.path("hookEventName").asText());
        assertEquals("deny", output.path("decision").path("behavior").asText());
        assertTrue(output.path("decision").path("interrupt").asBoolean());
    }

    @Test
    void newRequestReleasesPreviousWithoutDecision() {
        // given
        CompletableFuture<String> first = PlanApprovals.request("s-again", PLAN, MAPPER.createObjectNode());

        // when
        CompletableFuture<String> second = PlanApprovals.request("s-again", PLAN, MAPPER.createObjectNode());

        // then
        assertEquals("{}", first.join());
        assertFalse(second.isDone());
        PlanApprovals.answer("s-again", PlanApprovals.Choice.MANUAL);
    }

    @Test
    void answerWithoutPendingRequestDoesNothing() {
        // when
        boolean answered = PlanApprovals.answer("s-none", PlanApprovals.Choice.AUTO);

        // then
        assertFalse(answered);
    }
}
