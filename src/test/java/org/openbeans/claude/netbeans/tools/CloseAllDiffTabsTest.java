package org.openbeans.claude.netbeans.tools;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.openbeans.claude.netbeans.MCPResponseBuilder;
import org.openbeans.claude.netbeans.tools.params.CloseAllDiffTabsParams;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

public class CloseAllDiffTabsTest {

    ObjectMapper objectMapper = new ObjectMapper();
    MCPResponseBuilder responseBuilder = new MCPResponseBuilder(objectMapper);

    @Test
    public void testJSONResponse() throws JsonProcessingException {
        CloseAllDiffTabs tool = new CloseAllDiffTabs() {
            @Override
            int closeAllDiffTabs() {
                return 1;
            }

        };

        JsonNode n = responseBuilder.createToolResponse(tool.run(new CloseAllDiffTabsParams()));

        // Note the full JSON response is: { "result" : n, "jsonrpc" : "2.0","id" : <someID> }
        assertEquals("{\"content\":[{\"type\":\"text\",\"text\":\"CLOSED_1_DIFF_TABS\"}]}", objectMapper.writeValueAsString(n));
    }

    @Test
    public void closesNothingWithoutTrackedDiffs() {
        // given
        CloseAllDiffTabs tool = new CloseAllDiffTabs();

        // when
        int closed = tool.closeAllDiffTabs();

        // then
        assertTrue(DiffTabTracker.trackedTabNames().isEmpty());
        assertEquals(0, closed);
    }

    @Test
    public void tracksRegisteredTabNames() {
        // given
        DiffTabTracker.register("Diff: A.java vs B.java", result -> { });

        // when
        Set<String> tracked = DiffTabTracker.trackedTabNames();

        // then
        assertEquals(Set.of("Diff: A.java vs B.java"), tracked);
        DiffTabTracker.remove("Diff: A.java vs B.java");
        assertTrue(DiffTabTracker.trackedTabNames().isEmpty());
    }
}
