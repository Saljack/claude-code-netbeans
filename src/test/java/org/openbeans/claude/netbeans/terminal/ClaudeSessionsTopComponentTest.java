package org.openbeans.claude.netbeans.terminal;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.openbeans.claude.netbeans.terminal.ClaudeSessionsTopComponent.SessionNode;
import org.openide.windows.TopComponent.SubComponent;

class ClaudeSessionsTopComponentTest {

    @Test
    void listsSessionsNewestFirst() {
        // given
        List<SessionNode> sessions = List.of(session("fix build", 10), session("add docs", 30), session("tidy tests", 20));

        // when
        SubComponent[] subComponents = ClaudeSessionsTopComponent.subComponents(
                sessions, ClaudeSessions.SessionInfo::title, node -> { });

        // then
        assertEquals(List.of("add docs", "tidy tests", "fix build"),
                Arrays.stream(subComponents).map(SubComponent::getDisplayName).toList());
    }

    @Test
    void limitsNumberOfSessions() {
        // given
        List<SessionNode> sessions = IntStream.range(0, 40).mapToObj(i -> session("session " + i, i)).toList();

        // when
        SubComponent[] subComponents = ClaudeSessionsTopComponent.subComponents(
                sessions, ClaudeSessions.SessionInfo::title, node -> { });

        // then
        assertEquals(ClaudeSessionsTopComponent.MAX_SWITCHER_SESSIONS, subComponents.length);
        assertEquals("session 39", subComponents[0].getDisplayName());
    }

    @Test
    void opensPickedSession() {
        // given
        SessionNode older = session("fix build", 10);
        SessionNode newer = session("add docs", 30);
        List<SessionNode> opened = new ArrayList<>();
        SubComponent[] subComponents = ClaudeSessionsTopComponent.subComponents(
                List.of(older, newer), ClaudeSessions.SessionInfo::title, opened::add);

        // when
        subComponents[1].activate();

        // then
        assertEquals(List.of(older), opened);
    }

    private static SessionNode session(String title, long lastModified) {
        return new SessionNode(new File("/repo/demo-app"),
                new ClaudeSessions.SessionInfo("id-" + title, title, lastModified, Path.of("/sessions", title + ".jsonl")));
    }
}
